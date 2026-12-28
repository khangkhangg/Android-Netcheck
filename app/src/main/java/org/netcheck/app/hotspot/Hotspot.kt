package org.netcheck.app.hotspot

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import androidx.core.content.ContextCompat
import java.io.IOException
import java.net.Inet4Address
import java.net.InterfaceAddress
import java.net.NetworkInterface
import java.net.SocketException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.netcheck.app.core.Graph
import org.netcheck.app.tailscale.Link
import org.netcheck.app.vpn.Vpn

/** Checks the traffic of devices on the phone's hotspot, which Android keeps away from every VPN app. */
object Hotspot {
    /** What the other devices need in their Wi-Fi settings. Null while the proxy is not running. */
    val address = MutableStateFlow<String?>(null)
    val portTaken = MutableStateFlow(false)

    @Volatile private var proxy: Proxy? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val interfaces = MutableStateFlow(emptyList<String>())

    private data class Wanted(val on: Boolean, val vpn: String, val link: Link?, val interfaces: List<String>)

    fun start(context: Context) {
        // Android sends the last state at once. Other apps cannot send this message.
        ContextCompat.registerReceiver(context, object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                interfaces.value = intent.getStringArrayListExtra("tetherArray").orEmpty()
            }
        }, IntentFilter("android.net.conn.TETHER_STATE_CHANGED"), ContextCompat.RECEIVER_EXPORTED)
        scope.launch {
            val prefs = Graph.settings.state.map { it.hotspot to it.vpn }.distinctUntilChanged()
            combine(Graph.engine.running, prefs, Vpn.link, interfaces) { running, (on, vpn), link, names ->
                Wanted(on && running, vpn, link, names)
            }.distinctUntilChanged().collectLatest { if (it.on && it.interfaces.isNotEmpty()) run(context, it) }
        }
    }

    fun recheck() {
        scope.launch { proxy?.recheck() }
    }

    private suspend fun run(context: Context, wanted: Wanted) {
        val tunnel = if (wanted.vpn.isEmpty()) null else Tunnel(Vpn.load(context, wanted.vpn), wanted.link)
        var current: InterfaceAddress? = null
        try {
            while (true) {
                val found = networkOf(wanted.interfaces)
                if (found != current || found != null && proxy == null) {
                    stop()
                    current = found
                    if (found != null) open(found, tunnel)
                }
                proxy?.sweep()
                delay(3_000)
            }
        } finally {
            stop()
        }
    }

    private fun open(network: InterfaceAddress, tunnel: Tunnel?) = try {
        proxy = Proxy(network, tunnel).also { it.start() }
        address.value = network.address.hostAddress
        portTaken.value = false
    } catch (e: IOException) {
        Log.w("Netcheck", "Hotspot proxy did not start", e)
        proxy = null
        portTaken.value = true
    }

    private fun stop() {
        proxy?.close()
        proxy = null
        address.value = null
        portTaken.value = false
    }

    // shortcut: one shared network, add more when people share over Wi-Fi and USB together.
    private fun networkOf(names: List<String>): InterfaceAddress? = try {
        names.firstNotNullOfOrNull { name ->
            NetworkInterface.getByName(name)?.interfaceAddresses?.find { it.address is Inet4Address }
        }
    } catch (_: SocketException) {
        null
    }
}
