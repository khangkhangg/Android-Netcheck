// One OpenVPN client for Netcheck, on the official OpenVPN 3 library.
// Its network interface is one end of a socket pair. The Go relay reads the other end.
#include <jni.h>
#include <sys/socket.h>
#include <unistd.h>

#include <condition_variable>
#include <deque>
#include <memory>
#include <mutex>
#include <string>
#include <thread>

#include <json/json.h>

#define OPENVPN_CORE_API_VISIBILITY_HIDDEN
#include <client/ovpncli.cpp>

namespace {

using namespace openvpn;

std::string bytes(JNIEnv *env, jbyteArray a) {
    std::string s(env->GetArrayLength(a), '\0');
    env->GetByteArrayRegion(a, 0, s.size(), reinterpret_cast<jbyte *>(&s[0]));
    return s;
}

class Client : public ClientAPI::OpenVPNClient {
  public:
    ~Client() override {
        finish();
        for (auto &e : queue)
            if (e.isMember("fd")) close(e["fd"].asInt());
    }

    // Returns the problem, or an empty text after the connection started.
    std::string begin(const std::string &content, const std::string &user, const std::string &password,
                      const std::string &keyPassword) {
        ClientAPI::Config config;
        config.content = content;
        config.guiVersion = "Netcheck";
        config.privateKeyPassword = keyPassword;
        config.tunPersist = true;
        config.enableNonPreferredDCAlgorithms = true; // AES-CBC, which older routers use
        config.compressionMode = "no";
        const ClientAPI::EvalConfig eval = eval_config(config);
        if (eval.error) return eval.message;
        if (!eval.autologin) {
            ClientAPI::ProvideCreds creds;
            creds.username = user;
            creds.password = password;
            const ClientAPI::Status status = provide_creds(creds);
            if (status.error) return status.message;
        }
        thread = std::thread([this] {
            const ClientAPI::Status status = connect();
            Json::Value e;
            e["event"] = "END";
            if (status.error) e["info"] = status.status + " " + status.message;
            push(std::move(e));
        });
        return "";
    }

    void finish() {
        if (!thread.joinable()) return;
        stop();
        thread.join();
        std::lock_guard<std::mutex> hold(lock);
        ended = true;
        ready.notify_all();
    }

    // Waits for an event. False after the end.
    bool next(std::string &out) {
        std::unique_lock<std::mutex> hold(lock);
        ready.wait(hold, [this] { return ended || !queue.empty(); });
        if (queue.empty()) return false;
        Json::StreamWriterBuilder writer;
        writer["indentation"] = "";
        out = Json::writeString(writer, queue.front());
        queue.pop_front();
        return true;
    }

  private:
    void push(Json::Value e) {
        std::lock_guard<std::mutex> hold(lock);
        queue.push_back(std::move(e));
        ready.notify_all();
    }

    void event(const ClientAPI::Event &ev) override {
        Json::Value e;
        e["event"] = ev.name;
        e["info"] = ev.info;
        e["fatal"] = ev.fatal;
        push(std::move(e));
    }
    void acc_event(const ClientAPI::AppCustomControlMessageEvent &) override {}
    void log(const ClientAPI::LogInfo &) override {} // it can hold private data
    void external_pki_cert_request(ClientAPI::ExternalPKICertRequest &r) override { r.error = true; }
    void external_pki_sign_request(ClientAPI::ExternalPKISignRequest &r) override { r.error = true; }
    bool pause_on_connection_timeout() override { return false; }
    // Android keeps Netcheck's own traffic out of the VPN.
    bool socket_protect(openvpn_io::detail::socket_type, std::string, bool) override { return true; }

    bool tun_builder_new() override {
        tun = Json::Value(Json::objectValue);
        for (const char *key : {"addresses", "routes", "excluded", "dns"}) tun[key] = Json::Value(Json::arrayValue);
        tun["mtu"] = 1500;
        return true;
    }
    bool tun_builder_set_layer(int layer) override { return layer == 3; }
    bool tun_builder_set_remote_address(const std::string &address, bool) override {
        tun["server"] = address;
        return true;
    }
    bool tun_builder_add_address(const std::string &address, int prefix, const std::string &, bool, bool) override {
        tun["addresses"].append(address + "/" + std::to_string(prefix));
        return true;
    }
    bool tun_builder_reroute_gw(bool ipv4, bool ipv6, unsigned int) override {
        if (ipv4) tun["routes"].append("0.0.0.0/0");
        if (ipv6) tun["routes"].append("::/0");
        return true;
    }
    bool tun_builder_add_route(const std::string &address, int prefix, int, bool) override {
        tun["routes"].append(address + "/" + std::to_string(prefix));
        return true;
    }
    bool tun_builder_exclude_route(const std::string &address, int prefix, int, bool) override {
        tun["excluded"].append(address + "/" + std::to_string(prefix));
        return true;
    }
    bool tun_builder_set_dns_options(const DnsOptions &dns) override {
        for (const auto &server : dns.servers)
            for (const auto &address : server.second.addresses) tun["dns"].append(address.address);
        return true;
    }
    bool tun_builder_set_mtu(int mtu) override {
        tun["mtu"] = mtu;
        return true;
    }
    bool tun_builder_set_session_name(const std::string &) override { return true; }
    bool tun_builder_set_allow_family(int, bool) override { return true; }
    bool tun_builder_set_allow_local_dns(bool) override { return true; }
    bool tun_builder_add_proxy_bypass(const std::string &) override { return true; }
    bool tun_builder_set_proxy_auto_config_url(const std::string &) override { return true; }
    bool tun_builder_set_proxy_http(const std::string &, int) override { return true; }
    bool tun_builder_set_proxy_https(const std::string &, int) override { return true; }
    bool tun_builder_add_wins_server(const std::string &) override { return true; }

    int tun_builder_establish() override {
        int ends[2];
        // Keeps the packets apart, and tells one end when the other one closes.
        if (socketpair(AF_UNIX, SOCK_SEQPACKET | SOCK_CLOEXEC | SOCK_NONBLOCK, 0, ends) != 0) return -1;
        Json::Value e = tun;
        e["event"] = "TUN";
        e["fd"] = ends[1];
        push(std::move(e));
        return ends[0];
    }

    std::mutex lock;
    std::condition_variable ready;
    std::deque<Json::Value> queue; // guarded by lock
    bool ended = false;            // guarded by lock
    std::thread thread;
    Json::Value tun;
};

std::mutex mu;
std::shared_ptr<Client> current; // guarded by mu

std::shared_ptr<Client> get() {
    std::lock_guard<std::mutex> hold(mu);
    return current;
}

jbyteArray result(JNIEnv *env, const std::string &s) {
    jbyteArray out = env->NewByteArray(s.size());
    if (out != nullptr) env->SetByteArrayRegion(out, 0, s.size(), reinterpret_cast<const jbyte *>(s.data()));
    return out;
}

} // namespace

extern "C" {

JNIEXPORT jbyteArray JNICALL Java_org_netcheck_app_vpn_OvpnNative_start(
    JNIEnv *env, jobject, jbyteArray config, jbyteArray user, jbyteArray password, jbyteArray keyPassword) {
    auto client = std::make_shared<Client>();
    std::string problem;
    try {
        problem = client->begin(bytes(env, config), bytes(env, user), bytes(env, password), bytes(env, keyPassword));
    } catch (const std::exception &e) {
        problem = e.what();
    }
    if (problem.empty()) {
        std::lock_guard<std::mutex> hold(mu);
        current = client;
    }
    return result(env, problem);
}

JNIEXPORT jbyteArray JNICALL Java_org_netcheck_app_vpn_OvpnNative_next(JNIEnv *env, jobject) {
    std::string out;
    const auto client = get();
    return client && client->next(out) ? result(env, out) : nullptr;
}

JNIEXPORT void JNICALL Java_org_netcheck_app_vpn_OvpnNative_stop(JNIEnv *, jobject) {
    std::shared_ptr<Client> client;
    {
        std::lock_guard<std::mutex> hold(mu);
        client.swap(current);
    }
    if (client) client->finish();
}

JNIEXPORT void JNICALL Java_org_netcheck_app_vpn_OvpnNative_reconnect(JNIEnv *, jobject) {
    if (const auto client = get()) client->reconnect(1);
}
}
