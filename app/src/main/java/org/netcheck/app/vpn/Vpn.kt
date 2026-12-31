package org.netcheck.app.vpn

import android.content.Context
import android.util.Log
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.UnknownHostException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import org.netcheck.app.core.Graph
import org.netcheck.app.tailscale.Link
import org.netcheck.app.tailscale.Native

enum class VpnState { CONNECTING, CONNECTED, NO_ANSWER, FAILED }

/** The user's own WireGuard and OpenVPN setups, one of which can run while Netcheck runs. */
object Vpn {
    /** Null while no setup runs. */
    val state = MutableStateFlow<VpnState?>(null)
    val link = MutableStateFlow<Link?>(null)
    val names = MutableStateFlow(emptyList<String>())

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val oneAtATime = Dispatchers.IO.limitedParallelism(1)
    private val lock = Mutex()
    /** Why the state is FAILED, for the user. Set before the state. */
    @Volatile var problem: String? = null
        private set
    private var running: Setup? = null // guarded by lock
    private var watcher: Job? = null // guarded by lock

    fun refresh(context: Context) {
        names.value = folder(context).list().orEmpty().filter { it.endsWith(END) }.map { it.removeSuffix(END) }.sorted()
    }

    /** Null when the file is gone or damaged. */
    fun load(context: Context, name: String): Setup? = try {
        Setup.parse(file(context, name).readText(), pushed(context, name))
    } catch (e: IOException) {
        Log.e(TAG, "VPN setup is missing", e)
        null
    } catch (_: BadSetup) {
        null
    }

    /** Returns the name it got. Throws [BadSetup]. */
    fun add(context: Context, name: String, text: String): String {
        val config = Setup.parse(text)
        val base = safeName(name).ifEmpty { config.server.replace(':', '-') }
        val free = generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base $it" }
            .first { !file(context, it).exists() }
        file(context, free).writeText(text)
        refresh(context)
        return free
    }

    private fun safeName(name: String) = name.filter { it.isLetterOrDigit() || it in " -_." }.trim(' ', '.').take(40)

    /** Every setup by name, with its keys. */
    fun backup(context: Context): Map<String, String> =
        folder(context).listFiles().orEmpty().filter { it.name.endsWith(END) }.associate { it.name.removeSuffix(END) to it.readText() }

    /** Checks all [setups] before it writes one. Throws [BadSetup]. */
    fun restore(context: Context, setups: Map<String, String>) {
        setups.forEach { (name, text) ->
            Setup.parse(text)
            // The free number of a second setup can make a name longer than usual.
            if (name.isEmpty() || name.length > 60 || safeName(name) != name.take(40).trim(' ', '.') || '/' in name) throw BadSetup("Bad name")
        }
        setups.forEach { (name, text) -> file(context, name).writeText(text) }
        refresh(context)
    }

    fun delete(context: Context, name: String) {
        file(context, name).delete()
        pushed(context, name).delete()
        refresh(context)
    }

    /** Saves other sign-in details for the OpenVPN setup [name], and connects again if it runs. */
    fun changeLogin(context: Context, name: String, user: String, password: String, key: String) {
        val file = file(context, name)
        val text = OvpnConfig.withLogin(file.readText(), user, password, key)
        val login = OvpnConfig.parse(text).login
        file.writeText(text)
        if (Graph.settings.state.value.vpn == name) inOrder {
            val config = running as? OvpnConfig ?: return@inOrder
            config.login = login
            close()
            open(config)
        }
    }

    fun start(config: Setup?) = inOrder {
        if (config != null && config === running) return@inOrder
        close()
        open(config)
    }

    private suspend fun open(config: Setup?) {
        problem = null
        state.value = VpnState.CONNECTING
        try {
            requireNotNull(config) { "no setup" }
            if (config is OvpnConfig) return openOvpn(config)
            config as WgConfig
            val json = JSONObject().put("addresses", JSONArray(config.addresses.map { it.hostAddress }))
                .put("mtu", config.mtu).put("settings", config.settings(::resolve))
            val result = JSONObject(String(Native.tunnelStart(json.toString())))
            result.optString("error").ifEmpty { null }?.let { throw IllegalStateException(it) }
            running = config
            link.value = Link(result.getInt("port"), result.getString("user"), result.getString("secret"))
            watcher = scope.launch { watch(config) }
        } catch (e: Exception) {
            Log.e(TAG, "The VPN did not start: ${e.javaClass.simpleName}") // the message can hold a key
            state.value = VpnState.FAILED
        } catch (_: UnsatisfiedLinkError) {
            state.value = VpnState.FAILED
        }
    }

    fun stop() = inOrder { close() }

    /** Called when the phone changes its network. */
    fun network(moved: Boolean) = inOrder {
        when (val config = running) {
            is WgConfig -> Native.tunnelUpdate(config.endpoints(::resolve))
            is OvpnConfig -> if (moved) OvpnNative.reconnect()
        }
    }

    private fun openOvpn(config: OvpnConfig) {
        running = config
        fun login(key: String) = config.login.optString(key).toByteArray()
        val error = String(OvpnNative.start(config.content.toByteArray(), login("user"), login("password"), login("key")))
        if (error.isNotEmpty()) return fail(ovpnProblem("", error))
        watcher = scope.launch { follow(config) }
    }

    private fun fail(why: String) {
        problem = why
        link.value = null
        state.value = VpnState.FAILED
    }

    /** Waits in native code, so only [OvpnNative.stop] ends it. */
    private fun follow(config: OvpnConfig) {
        var last = ""
        while (true) {
            val event = JSONObject(String(OvpnNative.next() ?: return))
            when (val name = event.getString("event")) {
                "TUN" -> {
                    val addresses = event.getJSONArray("addresses")
                    val own = JSONArray(List(addresses.length()) { addresses.getString(it).substringBefore('/') })
                    val json = JSONObject().put("addresses", own).put("mtu", event.getInt("mtu"))
                    Native.pipeStop()
                    val result = JSONObject(String(Native.pipeStart(event.getInt("fd"), json.toString())))
                    config.update(event)
                    link.value = if (result.optString("error").isNotEmpty()) null
                    else Link(result.getInt("port"), result.getString("user"), result.getString("secret"))
                }
                "CONNECTED" -> state.value = VpnState.CONNECTED
                "RECONNECTING" -> state.value = VpnState.NO_ANSWER
                "END" -> return fail(ovpnProblem(last, event.optString("info")))
                else -> if (event.optBoolean("fatal")) last = name
            }
        }
    }

    private fun inOrder(work: suspend () -> Unit) {
        scope.launch(oneAtATime) { lock.withLock { work() } }
    }

    private suspend fun close() {
        link.value = null
        if (running is OvpnConfig) OvpnNative.stop()
        watcher?.cancelAndJoin()
        watcher = null
        when (running) {
            is WgConfig -> Native.tunnelStop()
            is OvpnConfig -> Native.pipeStop()
        }
        running = null
        state.value = null
    }

    private suspend fun watch(config: WgConfig) {
        var asked = System.currentTimeMillis()
        while (true) {
            val now = System.currentTimeMillis()
            val last = Native.tunnelAnswered() * 1000
            val fresh = now - last < FRESH_MS
            state.value = when {
                fresh -> VpnState.CONNECTED
                last == 0L && now - asked < 15_000 && state.value != VpnState.NO_ANSWER -> VpnState.CONNECTING
                else -> VpnState.NO_ANSWER
            }
            // A home server can get a new address, and an idle server gives no sign of life.
            if (now - asked > 30_000 && now - last > IDLE_MS) {
                Native.tunnelUpdate(config.endpoints(::resolve))
                asked = now
            }
            delay(if (fresh) 10_000 else 1_000)
        }
    }

    /** Netcheck's own traffic stays out of the VPN, so this works before it connects. */
    internal fun resolve(host: String): String? = try {
        InetAddress.getAllByName(host).let { all -> all.firstOrNull { it is Inet4Address } ?: all.first() }.hostAddress
    } catch (_: UnknownHostException) {
        null
    }

    /** Android leaves this folder out of backups, because the files hold keys. */
    private fun folder(context: Context) = File(context.noBackupFilesDir, "vpn").apply { mkdirs() }

    private fun pushed(context: Context, name: String) = File(folder(context), "$name.pushed")

    private fun file(context: Context, name: String) = File(folder(context), name + END)

    private const val END = ".conf"
    private const val TAG = "Netcheck"
    private const val IDLE_MS = 170_000L
    private const val FRESH_MS = 210_000L
}

/** [event] is the last error of the OpenVPN library, and [detail] its English text. */
internal fun ovpnProblem(event: String, detail: String): String = when {
    event == "AUTH_FAILED" -> "The username or password is wrong"
    event == "DYNAMIC_CHALLENGE" || event == "NEED_CREDS" -> "The server asks for a code, which Netcheck does not support"
    "CERT" in event || "UNKNOWN_CA" in event -> "The certificate in the setup or of the server is not valid"
    event.startsWith("TLS_") || event.startsWith("SSL_") -> "The server uses old or other encryption ($event)"
    else -> "This setup does not work" + detail.trim().ifEmpty { event }.let { if (it.isEmpty()) "" else ": ${it.take(120)}" }
}
