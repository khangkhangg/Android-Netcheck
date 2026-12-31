package org.netcheck.app.vpn

import java.util.Base64
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/** One web request. [ip] is for servers that have a certificate name but no DNS name. */
class Call(
    val method: String, val url: String, val token: String? = null, val json: JSONObject? = null,
    val form: Map<String, String>? = null, val apiKey: String? = null, val ip: String? = null,
)

class Answer(val code: Int, val text: String) {
    val json: JSONObject by lazy { JSONObject(text) }
}

/** A city, and the servers in it that work. */
class City(val country: String, val name: String, val servers: List<JSONObject>)

/** A new WireGuard key pair in Base64. */
class Keys(val private: String, val public: String) {
    constructor(both: ByteArray) : this(base64(both.copyOf(32)), base64(both.copyOfRange(32, 64)))
}

private fun base64(bytes: ByteArray) = Base64.getEncoder().encodeToString(bytes)

/** A VPN company. The user gets its setup file from [site], or signs in when it is a [SignInService]. */
open class Service(
    val id: String, val title: String, val site: String, val steps: List<String>, val note: String? = null,
)

/**
 * A session is what the company gave Netcheck at sign-in. It holds keys but never the password.
 * All functions throw [BadSetup] with a text for the user, or an IOException.
 */
abstract class SignInService(
    id: String, title: String, site: String, val userLabel: String?, val secretLabel: String?,
    val experimental: Boolean = false, steps: List<String> = emptyList(), note: String? = null,
) : Service(id, title, site, steps, note) {
    abstract fun signIn(user: String, secret: String, keys: () -> Keys, web: (Call) -> Answer): JSONObject
    abstract fun cities(web: (Call) -> Answer): List<City>
    /** The text of a WireGuard setup for one of the servers in [City.servers]. */
    abstract fun setup(session: JSONObject, server: JSONObject, keys: () -> Keys, web: (Call) -> Answer): String
    /** Removes this phone from the account. False when the company did not confirm it. */
    open fun signOut(session: JSONObject, web: (Call) -> Answer): Boolean = true
}

val SERVICES: List<Service> = listOf(
    AirVpn, AzireVpn, Pia, Ivpn, Mullvad,
    Service(
        "surfshark", "Surfshark", "https://my.surfshark.com/", listOf(
            "Sign in on Surfshark's website, then open VPN, Manual setup, Desktop or mobile, WireGuard.",
            "Tap I don't have a key pair, enter a name and tap Generate a new key pair. Do this first, or the file has no key.",
            "Open Locations and download the file of a server.",
            "Come back here and choose the file.",
        ),
        "If the file has no private key, Netcheck asks you for it.",
    ),
    Service(
        "proton", "Proton VPN", "https://account.protonvpn.com/login", listOf(
            "Sign in on Proton's website, then open Downloads, WireGuard configuration.",
            "Enter a name, choose Android and a server, then tap Create and Download.",
            "Come back here and choose the file.",
        ),
    ),
    Service(
        "nordvpn", "NordVPN", "https://my.nordaccount.com/", listOf(
            "Sign in on Nord's website and open NordVPN, then Set up NordVPN manually.",
            "Choose a server and tap Get setup configuration.",
            "Select WireGuard and download the file.",
            "Come back here and choose the file.",
        ),
    ),
    Service(
        "windscribe", "Windscribe", "https://windscribe.com/myaccount", listOf(
            "Sign in on Windscribe's website and open its WireGuard config generator.",
            "Choose a location and download the file.",
            "Come back here and choose the file.",
        ),
        "The config generator needs a paid Windscribe account.",
    ),
)

private object AirVpn : SignInService(
    "airvpn", "AirVPN", "https://airvpn.org/apisettings/", null, "API key",
    steps = listOf("Turn on API access on AirVPN's website and create a key there."),
) {
    override fun signIn(user: String, secret: String, keys: () -> Keys, web: (Call) -> Answer): JSONObject {
        val answer = ok(web(Call("GET", "$AIR/userinfo/?format=json", apiKey = secret)))
        if (answer.json.has("error") || answer.json.optString("result") == "No user") throw BadSetup(WRONG)
        return JSONObject().put("key", secret)
    }

    override fun cities(web: (Call) -> Answer) = group(
        ok(web(Call("GET", "$AIR/status/?format=json"))).json.getJSONArray("servers").objects()
            .filter { it.optString("health") == "ok" }.sortedBy { it.optInt("currentload") },
    ) { it.getString("country_name") to it.getString("location") }

    override fun setup(session: JSONObject, server: JSONObject, keys: () -> Keys, web: (Call) -> Answer): String {
        val name = server.getString("public_name")
        val answer = ok(web(Call(
            "GET", "$AIR/generator/?protocols=wireguard_1_udp_1637&servers=$name&system=linux&iplayer_exit=both",
            apiKey = session.getString("key"),
        )), AGAIN)
        if ("[Interface]" in answer.text) return answer.text
        val problem = answer.json.optString("result")
        val ended = answer.json.has("error") || problem == "No user"
        throw BadSetup(if (ended) AGAIN else "AirVPN gave no setup for $name. $problem".trim())
    }
}

private object AzireVpn : SignInService(
    "azirevpn", "AzireVPN", "https://www.azirevpn.com/", "Username", "Password",
) {
    override fun signIn(user: String, secret: String, keys: () -> Keys, web: (Call) -> Answer): JSONObject {
        val body = JSONObject().put("device_name", DEVICE).put("username", user).put("password", secret)
        val token = ok(web(Call("POST", "$AZIRE/tokens", json = body))).json.getJSONObject("data").getString("key")
        val session = JSONObject().put("token", token)
        try {
            val pair = keys()
            val ip = ok(web(Call("POST", "$AZIRE/ips", token, JSONObject().put("key", pair.public)))).json
                .getJSONObject("data")
            return session.put("private", pair.private).put("dns", ip.getJSONArray("dns"))
                .put("addresses", JSONArray(listOf(ip.getString("ipv4_address"), ip.getString("ipv6_address"))))
        } catch (e: Exception) {
            signOut(session, web)
            throw e
        }
    }

    override fun cities(web: (Call) -> Answer) = group(
        ok(web(Call("GET", "$AZIRE/locations"))).json.getJSONArray("locations").objects(),
    ) { it.getString("country") to it.getString("city") }

    override fun setup(session: JSONObject, server: JSONObject, keys: () -> Keys, web: (Call) -> Answer) =
        conf(session, server.getString("pubkey"), server.getString("pool"), 51820)

    override fun signOut(session: JSONObject, web: (Call) -> Answer) = web(
        Call("DELETE", "$AZIRE/tokens", session.getString("token"), JSONObject().put("purge_resources", true)),
    ).code in 200..299
}

private object Pia : SignInService(
    "pia", "Private Internet Access", "https://www.privateinternetaccess.com/", "Username", "Password",
    note = "Private Internet Access forgets a connection that you do not use, and a sign-in after 24 hours. " +
        "If the server stops answering, choose the city again here.",
) {
    override fun signIn(user: String, secret: String, keys: () -> Keys, web: (Call) -> Answer): JSONObject {
        val form = mapOf("username" to user, "password" to secret)
        val token = ok(web(Call("POST", "https://www.privateinternetaccess.com/api/client/v2/token", form = form)))
            .json.optString("token")
        if (token.isEmpty()) throw BadSetup(WRONG)
        return JSONObject().put("token", token)
    }

    // A signature follows the JSON in this file, and JSONObject stops before it.
    override fun cities(web: (Call) -> Answer) = ok(web(Call("GET", "https://serverlist.piaservers.net/vpninfo/servers/v6")))
        .json.getJSONArray("regions").objects().filter { !it.optBoolean("offline") }.mapNotNull { region ->
            val servers = region.getJSONObject("servers").optJSONArray("wg")?.objects().orEmpty()
            if (servers.isEmpty()) null else City(country(region.getString("country")), region.getString("name"), servers)
        }.sortedWith(ORDER)

    override fun setup(session: JSONObject, server: JSONObject, keys: () -> Keys, web: (Call) -> Answer): String {
        val pair = keys()
        val url = "https://${server.getString("cn")}:1337/addKey?pt=${encode(session.getString("token"))}" +
            "&pubkey=${encode(pair.public)}"
        val answer = ok(web(Call("GET", url, ip = server.getString("ip"))), AGAIN).json
        if (answer.optString("status") != "OK") throw BadSetup(AGAIN)
        val own = JSONObject().put("private", pair.private).put("addresses", JSONArray(listOf(answer.getString("peer_ip"))))
            .put("dns", answer.getJSONArray("dns_servers"))
        return conf(own, answer.getString("server_key"), server.getString("ip"), answer.getInt("server_port"))
    }
}

private object Ivpn : SignInService(
    "ivpn", "IVPN", "https://www.ivpn.net/account/", "Account ID", null, experimental = true,
) {
    override fun signIn(user: String, secret: String, keys: () -> Keys, web: (Call) -> Answer): JSONObject {
        val pair = keys()
        val body = JSONObject().put("username", user).put("wg_public_key", pair.public).put("app_name", "Netcheck")
            .put("force", false)
        val answer = web(Call("POST", "$IVPN/v5/session/new", json = body))
        if (answer.code >= 500) throw BadSetup("IVPN has a problem now. Try again later.")
        when (answer.json.optInt("status")) {
            200 -> Unit
            401 -> throw BadSetup(WRONG)
            602 -> throw BadSetup("Your IVPN account is used on too many devices. Sign out on one of them first.")
            702, 11005 -> throw BadSetup("Your IVPN account has no active plan.")
            70011, 70012 -> throw BadSetup("Your account uses 2-factor sign-in, which Netcheck does not support. $USE_FILE")
            70001, 70002 -> throw BadSetup("IVPN wants to check that you are a person, which Netcheck cannot show. $USE_FILE")
            else -> throw BadSetup("IVPN refused the sign-in. ${answer.json.optString("message")}".trim())
        }
        val session = JSONObject().put("token", answer.json.getString("token"))
        val ip = answer.json.optJSONObject("wireguard")?.optString("ip_address").orEmpty()
        if (ip.isEmpty()) {
            signOut(session, web)
            throw BadSetup("IVPN did not accept the new key. Try again.")
        }
        return session.put("private", pair.private).put("addresses", JSONArray(listOf(ip)))
    }

    override fun cities(web: (Call) -> Answer) = group(
        ok(web(Call("GET", "$IVPN/v5/servers.json"))).json.getJSONArray("wireguard").objects().flatMap { place ->
            place.getJSONArray("hosts").objects().onEach {
                it.put("country", place.getString("country")).put("city", place.getString("city"))
            }
        }.sortedBy { it.optDouble("load", 100.0) },
    ) { it.getString("country") to it.getString("city") }

    override fun setup(session: JSONObject, server: JSONObject, keys: () -> Keys, web: (Call) -> Answer): String {
        val own = JSONObject(session.toString())
            .put("dns", JSONArray(listOf(server.getString("local_ip").substringBefore('/'))))
        return conf(own, server.getString("public_key"), server.getString("host"), 2049)
    }

    override fun signOut(session: JSONObject, web: (Call) -> Answer) = web(Call(
        "POST", "$IVPN/v4/session/delete", json = JSONObject().put("session_token", session.getString("token")),
    )).code == 200
}

private object Mullvad : SignInService(
    "mullvad", "Mullvad", "https://mullvad.net/account", "Account number", null, experimental = true,
    note = "Netcheck uses 1 of the 5 devices of your account.",
) {
    override fun signIn(user: String, secret: String, keys: () -> Keys, web: (Call) -> Answer): JSONObject {
        val number = user.filter { it.isDigit() }
        val access = web(Call("POST", "$MULLVAD/auth/v1/token", json = JSONObject().put("account_number", number)))
        if (access.code == 400 || "INVALID_ACCOUNT" in access.text) throw BadSetup(WRONG)
        val token = ok(access).json.getString("access_token")
        val pair = keys()
        val body = JSONObject().put("pubkey", pair.public).put("hijack_dns", false)
        val answer = web(Call("POST", "$MULLVAD/accounts/v1/devices", token, body))
        if ("MAX_DEVICES_REACHED" in answer.text) {
            throw BadSetup("Your Mullvad account already has 5 devices. Remove one on Mullvad's website first.")
        }
        val device = ok(answer).json
        return JSONObject().put("token", token).put("device", device.getString("id")).put("private", pair.private)
            .put("addresses", JSONArray(listOf(device.getString("ipv4_address"), device.getString("ipv6_address"))))
            .put("dns", JSONArray(listOf("10.64.0.1")))
    }

    override fun cities(web: (Call) -> Answer): List<City> {
        val all = ok(web(Call("GET", "$MULLVAD/app/v1/relays"))).json
        val places = all.getJSONObject("locations")
        return group(all.getJSONObject("wireguard").getJSONArray("relays").objects().filter { it.optBoolean("active") }) {
            val place = places.getJSONObject(it.getString("location"))
            place.getString("country") to place.getString("city")
        }
    }

    override fun setup(session: JSONObject, server: JSONObject, keys: () -> Keys, web: (Call) -> Answer) =
        conf(session, server.getString("public_key"), server.getString("ipv4_addr_in"), 51820)

    // The token lasts a day, and Netcheck does not save the account number that a new one needs.
    override fun signOut(session: JSONObject, web: (Call) -> Answer) = web(
        Call("DELETE", "$MULLVAD/accounts/v1/devices/${session.getString("device")}", session.getString("token")),
    ).code in listOf(204, 404)
}

private const val AIR = "https://airvpn.org/api"
private const val AZIRE = "https://api.azirevpn.com/v3"
private const val IVPN = "https://api.ivpn.net"
private const val MULLVAD = "https://api.mullvad.net"
private const val DEVICE = "Netcheck"
private const val WRONG = "These sign-in details are not right."
private const val AGAIN = "Your sign-in has ended. Sign out here, then sign in again."
private const val USE_FILE = "Download a WireGuard file from the website and add it on the VPN page."

private val ORDER = compareBy<City>({ it.country }, { it.name })

private fun ok(answer: Answer, denied: String = WRONG): Answer = when (answer.code) {
    in 200..299 -> answer
    401, 403 -> throw BadSetup(denied)
    429 -> throw BadSetup("Too many tries. Wait a few minutes.")
    else -> throw BadSetup("The VPN company answered with error ${answer.code}. Try again later.")
}

private fun group(servers: List<JSONObject>, place: (JSONObject) -> Pair<String, String>) = servers.groupBy(place)
    .map { (where, all) -> City(where.first, where.second, all) }.sortedWith(ORDER)

private fun conf(own: JSONObject, publicKey: String, host: String, port: Int): String {
    val addresses = own.getJSONArray("addresses").strings()
    val networks = if (addresses.any { ':' in it }) "0.0.0.0/0, ::/0" else "0.0.0.0/0"
    return """
        [Interface]
        PrivateKey = ${own.getString("private")}
        Address = ${addresses.joinToString()}
        DNS = ${own.getJSONArray("dns").strings().joinToString()}

        [Peer]
        PublicKey = $publicKey
        AllowedIPs = $networks
        Endpoint = $host:$port
        PersistentKeepalive = 25
    """.trimIndent()
}

private fun country(code: String) = Locale("", code).getDisplayCountry(Locale.ENGLISH)
private fun encode(text: String) = java.net.URLEncoder.encode(text, "UTF-8")
private fun JSONArray.objects() = List(length()) { getJSONObject(it) }
private fun JSONArray.strings() = List(length()) { getString(it) }
