package org.netcheck.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.netcheck.app.core.Graph
import org.netcheck.app.data.HOTSPOT_PKG
import org.netcheck.app.hotspot.Hotspot
import org.netcheck.app.hotspot.PROXY_PORT
import org.netcheck.app.ui.Line
import org.netcheck.app.ui.Route
import org.netcheck.app.ui.Section
import org.netcheck.app.ui.SwitchLine
import org.netcheck.app.ui.TopBar
import org.netcheck.app.ui.theme.Net
import org.netcheck.app.vpn.Vpn

@Composable
fun HotspotScreen(nav: NavController) {
    val prefs by Graph.settings.state.collectAsStateWithLifecycle()
    val running by Graph.engine.running.collectAsStateWithLifecycle()
    val address by Hotspot.address.collectAsStateWithLifecycle()
    val portTaken by Hotspot.portTaken.collectAsStateWithLifecycle()
    val apps by Graph.store.apps.collectAsStateWithLifecycle(emptyList())
    val context = LocalContext.current
    val wholeInternet by produceState(true, prefs.vpn) {
        value = withContext(Dispatchers.IO) { Vpn.load(context, prefs.vpn)?.wholeInternet != false }
    }
    Column(Modifier.fillMaxSize().background(Net.c.bg).navigationBarsPadding()) {
        TopBar("Hotspot", true, { nav.popBackStack() })
        LazyColumn {
            item {
                SwitchLine("Proxy for hotspot users", prefs.hotspot, hotspotState(prefs.hotspot, running, portTaken, address)) { on ->
                    Graph.settings.update { it.copy(hotspot = on) }
                }
                Note(
                    "Blocks ads and dangerous servers on devices that use this phone's hotspot. " +
                        when {
                            prefs.vpn.isEmpty() -> "To change their location too, turn on a WireGuard VPN."
                            wholeInternet -> "Their traffic goes through your VPN ${prefs.vpn}."
                            else -> "Your VPN ${prefs.vpn} does not carry all internet traffic, so their location stays the same."
                        },
                )
            }
            address?.let { server ->
                item {
                    Section("Enter this on each device")
                    Line("Server", right = { Text(server, color = Net.c.text, style = Net.body) })
                    Line("Port", right = { Text("$PROXY_PORT", color = Net.c.text, style = Net.body) })
                    Note(
                        "1. Connect the device to this phone's hotspot.\n" +
                            "2. Open the settings of that Wi-Fi network and find Proxy.\n" +
                            "3. Choose Manual, then enter the server and port.\n\n" +
                            "The server can change when the hotspot restarts. Remove the proxy when the device leaves the hotspot.",
                    )
                }
            }
            apps.find { it.pkg == HOTSPOT_PKG }?.let { devices ->
                item {
                    MoreLine(devices.name, counted(devices.connections, "connection", "connections")) {
                        nav.navigate("${Route.APP}/$HOTSPOT_PKG")
                    }
                }
            }
            item {
                Section("Good to know")
                Note(
                    "Some apps, games and calls ignore the proxy. They go around Netcheck and the VPN, so they show your normal location.\n\n" +
                        "Netcheck lists the servers that these devices contact. Tell the people who use your hotspot.",
                )
            }
        }
    }
}

internal fun hotspotState(on: Boolean, running: Boolean, portTaken: Boolean, address: String?): String = when {
    !on -> "Off"
    !running -> "Start Netcheck on the Status screen first"
    portTaken -> "Another app uses port $PROXY_PORT"
    address == null -> "Waiting for the phone's hotspot"
    else -> "Ready at $address, port $PROXY_PORT"
}

@Composable
private fun Note(text: String) = Text(text, Modifier.padding(16.dp, 8.dp), Net.c.mute, style = Net.small)
