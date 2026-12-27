package org.netcheck.app.tailscale

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.net.NetworkInterface
import java.net.SocketException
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
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.netcheck.app.core.Graph

/** Where the C engine sends Tailscale traffic. [secret] keeps other apps out, so it must not be logged. */
data class Link(val port: Int, val user: String, val secret: String) {
    override fun toString() = "Link($port)"
}

data class Device(val name: String, val ip: String, val online: Boolean)

/** [loginUrl] lets its owner add this phone to a network, so it must not be logged. */
data class TailscaleStatus(
    val state: String = "", val loginUrl: String = "", val self: Device? = null,
    val peers: List<Device> = emptyList(), val error: String? = null,
) {
    override fun toString() = "TailscaleStatus($state)"
}

/** Runs the Tailscale node while the VPN runs and the user has it on. */
object Tailscale {
    /** Null while Tailscale is off. */
    val status = MutableStateFlow<TailscaleStatus?>(null)
    val link = MutableStateFlow<Link?>(null)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val oneAtATime = Dispatchers.IO.limitedParallelism(1)
    private val lock = Mutex()
    private var watcher: Job? = null // set while the node runs, guarded by lock
    @Volatile private var defaultName = ""

    fun start(context: Context) {
        // Android leaves this folder out of backups and of transfers to a new phone.
        val folder = folder(context)
        inOrder {
            if (watcher != null) return@inOrder
            status.value = TailscaleStatus()
            try {
                Native.network(interfaces(), defaultName)
                val result = JSONObject(String(Native.start(folder.path, "netcheck-" + Build.MODEL)))
                result.optString("error").ifEmpty { null }?.let { throw IllegalStateException(it) }
                link.value = Link(result.getInt("port"), result.getString("user"), result.getString("secret"))
                watcher = scope.launch { watch() }
            } catch (e: Exception) {
                Log.e(TAG, "Tailscale did not start", e)
                status.value = TailscaleStatus(error = "Tailscale could not start. Turn it off and on again.")
            } catch (e: UnsatisfiedLinkError) {
                Log.e(TAG, "Tailscale is missing", e)
                status.value = TailscaleStatus(error = "This copy of Netcheck has no Tailscale for this phone.")
            }
        }
    }

    fun stop() {
        inOrder { close() }
    }

    private fun inOrder(work: suspend () -> Unit) {
        scope.launch(oneAtATime) { lock.withLock { work() } }
    }

    private suspend fun close() {
        link.value = null
        watcher?.let {
            Native.stop()
            it.cancelAndJoin()
        }
        watcher = null
        status.value = null
    }

    /** Asks for a new sign-in address when the last one is used up. */
    fun login() {
        inOrder { if (watcher != null) Native.login() }
    }

    /** Removes this phone's key. [onDone] gets false when Tailscale's server did not hear about it. */
    fun signOut(context: Context, onDone: (Boolean) -> Unit) {
        val folder = folder(context)
        inOrder {
            val told = watcher != null && Native.logout()
            close()
            folder.deleteRecursively()
            withContext(Dispatchers.Main) { onDone(told) }
        }
    }

    /** Called when the phone changes its network. */
    fun network(name: String?) {
        defaultName = name.orEmpty()
        inOrder { if (watcher != null) Native.network(interfaces(), defaultName) }
    }

    private suspend fun watch() {
        while (true) {
            val json = JSONObject(String(Native.next() ?: return))
            val self = json.optJSONObject("self")?.let(::device)
            val peers = json.optJSONArray("peers") ?: JSONArray()
            val state = json.optString("state")
            status.value = TailscaleStatus(
                state, json.optString("url"), self,
                List(peers.length()) { device(peers.getJSONObject(it)) },
            )
            val tailnet = json.optString("suffix")
            if (state == "Running" && tailnet != Graph.settings.state.value.tailnet)
                Graph.settings.update { it.copy(tailnet = tailnet) }
            delay(500) // large networks change often
        }
    }

    private fun device(json: JSONObject) = Device(json.getString("name"), json.getString("ip"), json.getBoolean("online"))

    private fun folder(context: Context) = File(context.noBackupFilesDir, "tailscale")

    private fun interfaces(): String {
        val all = try {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        } catch (e: SocketException) {
            Log.w(TAG, "No network list", e)
            emptyList()
        }
        // Other devices cannot reach Netcheck's own VPN address.
        return JSONArray(all.filterNot { it.name.startsWith("tun") }.mapNotNull(::describe)).toString()
    }

    private fun describe(i: NetworkInterface): JSONObject? = try {
        // The bits of Go's net.Flags
        val flags = (if (i.isUp) 1 or 32 else 0) or (if (i.isLoopback) 4 else 2) or
            (if (i.isPointToPoint) 8 else 0) or (if (i.supportsMulticast()) 16 else 0)
        JSONObject().put("Name", i.name).put("Index", i.index).put("MTU", i.mtu).put("Flags", flags)
            .put("Addrs", JSONArray(i.interfaceAddresses.map {
                "${it.address.hostAddress!!.substringBefore('%')}/${it.networkPrefixLength}"
            }))
    } catch (_: SocketException) {
        null // it went away while being read
    }

    private const val TAG = "Netcheck"
}

/** 100.64.0.0/10 and fd7a:115c:a1e0::/48, as the C engine writes them. */
internal fun isTailscaleAddress(ip: String): Boolean {
    if (':' in ip) return ip.startsWith("fd7a:115c:a1e0:")
    val parts = ip.split('.')
    return parts[0] == "100" && parts.getOrNull(1)?.toIntOrNull() in 64..127
}

/** [question] is "?" and the name of a DNS question, or something else for other packets. */
internal fun isTailscaleName(question: String?, tailnet: String): Boolean =
    tailnet.isNotEmpty() && question != null && question.startsWith("?") && question.endsWith(".$tailnet", true)
