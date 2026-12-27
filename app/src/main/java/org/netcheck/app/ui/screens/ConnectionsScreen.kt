package org.netcheck.app.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import org.netcheck.app.core.Conn
import org.netcheck.app.core.ConnFilter
import org.netcheck.app.core.ConnStatus
import org.netcheck.app.core.Graph
import org.netcheck.app.ui.AppIcon
import org.netcheck.app.ui.Chips
import org.netcheck.app.ui.Empty
import org.netcheck.app.ui.Line
import org.netcheck.app.ui.Route
import org.netcheck.app.ui.SearchField
import org.netcheck.app.ui.theme.Net

private val filters = listOf(
    ConnFilter.ALL to "All", ConnFilter.UNENCRYPTED to "Unencrypted", ConnFilter.BLOCKED to "Blocked", ConnFilter.NOT_FREE to "Not free",
)

@Composable
fun ConnectionsScreen(nav: NavController) {
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(ConnFilter.ALL) }
    val found by remember(query, filter) { Graph.store.connections(query, filter) }.collectAsStateWithLifecycle(null)

    Column(Modifier.fillMaxSize()) {
        SearchField(query, "Search app, server or country") { query = it }
        Chips(filters, filter) { filter = it }
        val list = found ?: return@Column
        if (list.isEmpty()) {
            if (query.isEmpty() && filter == ConnFilter.ALL) Empty("No connections yet", "Connections appear here while Netcheck runs.")
            else Empty("No matches", "No connection matches this search and filter.")
        }
        LazyColumn(Modifier.weight(1f)) {
            items(list, key = { it.id }) { ConnLine(it) { nav.navigate("${Route.CONNECTION}/${it.id}") } }
        }
    }
}

@Composable
private fun ConnLine(conn: Conn, onClick: () -> Unit) {
    val context = LocalContext.current
    val name = protocolName(conn)
    Line(
        conn.appName, sub = if (name == "ICMP") name else "$name, port ${conn.dport}", meta = conn.server, onClick = onClick,
        left = { AppIcon(conn.pkg, conn.appName, conn.encrypted == false) },
        right = {
            Column(horizontalAlignment = Alignment.End) {
                val (status, color) = when {
                    conn.status == ConnStatus.BLOCKED -> "Blocked" to Net.c.high
                    conn.encrypted == false -> "Unencrypted" to Net.c.high
                    conn.status == ConnStatus.OPEN -> "Open" to Net.c.ok
                    else -> "Closed" to Net.c.mute
                }
                Text(status, color = color, style = Net.label)
                Text(time(context, conn.time), color = Net.c.mute, style = Net.small)
                val code = if (conn.country == UNKNOWN_COUNTRY) "Unknown" else conn.country
                Text("$code  ${bytes(context, conn.sent + conn.received)}", color = Net.c.text, style = Net.small)
            }
        },
    )
}

internal const val UNKNOWN_COUNTRY = "??"

internal fun countryLabel(code: String) = if (code == UNKNOWN_COUNTRY) "Unknown" else Graph.lists.countryName(code)

internal val Conn.server get() = host ?: daddr

internal fun transportName(conn: Conn) = when (conn.protocol) {
    6 -> "TCP"
    17 -> "UDP"
    1, 58 -> "ICMP"
    else -> "Protocol ${conn.protocol}"
}

/** Best name from the port and from what the engine saw. */
internal fun protocolName(conn: Conn): String {
    val transport = transportName(conn)
    return when {
        conn.dport == 53 && (transport == "UDP" || transport == "TCP") -> "DNS"
        transport == "UDP" && conn.dport == 443 -> "QUIC"
        transport != "TCP" -> transport
        conn.dport == 443 && conn.encrypted != false -> "HTTPS"
        conn.encrypted == true -> "TLS"
        conn.dport == 80 -> "HTTP"
        else -> transport
    }
}
