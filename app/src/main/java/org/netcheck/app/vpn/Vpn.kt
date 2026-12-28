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
import org.netcheck.app.tailscale.Link
import org.netcheck.app.tailscale.Native

enum class VpnState { CONNECTING, CONNECTED, NO_ANSWER, FAILED }

/** The user's own WireGuard setups, one of which can run while Netcheck runs. */
object Vpn {
    /** Null while no setup runs. */
    val state = MutableStateFlow<VpnState?>(null)
    val link = MutableStateFlow<Link?>(null)
    val names = MutableStateFlow(emptyList<String>())

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val oneAtATime = Dispatchers.IO.limitedParallelism(1)
    private val lock = Mutex()
    private var running: WgConfig? = null // guarded by lock
    private var watcher: Job? = null // guarded by lock

    fun refresh(context: Context) {
        names.value = folder(context).list().orEmpty().filter { it.endsWith(END) }.map { it.removeSuffix(END) }.sorted()
    }

    /** Null when the file is gone or damaged. */
    fun load(context: Context, name: String): WgConfig? = try {
        WgConfig.parse(file(context, name).readText())
    } catch (e: IOException) {
        Log.e(TAG, "VPN setup is missing", e)
        null
    } catch (_: BadSetup) {
        null
    }

    /** Returns the name it got. Throws [BadSetup]. */
    fun add(context: Context, name: String, text: String): String {
        val config = WgConfig.parse(text)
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
            WgConfig.parse(text)
            // The free number of a second setup can make a name longer than usual.
            if (name.isEmpty() || name.length > 60 || safeName(name) != name.take(40).trim(' ', '.') || '/' in name) throw BadSetup("Bad name")
        }
        setups.forEach { (name, text) -> file(context, name).writeText(text) }
        refresh(context)
    }

    fun delete(context: Context, name: String) {
        file(context, name).delete()
        refresh(context)
    }

    fun start(config: WgConfig?) = inOrder {
        if (config != null && config === running) return@inOrder
        close()
        state.value = VpnState.CONNECTING
        try {
            requireNotNull(config) { "no setup" }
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
    fun network() = inOrder { running?.let { Native.tunnelUpdate(it.endpoints(::resolve)) } }

    private fun inOrder(work: suspend () -> Unit) {
        scope.launch(oneAtATime) { lock.withLock { work() } }
    }

    private suspend fun close() {
        link.value = null
        watcher?.cancelAndJoin()
        watcher = null
        if (running != null) Native.tunnelStop()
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

    private fun file(context: Context, name: String) = File(folder(context), name + END)

    private const val END = ".conf"
    private const val TAG = "Netcheck"
    private const val IDLE_MS = 170_000L
    private const val FRESH_MS = 210_000L
}
