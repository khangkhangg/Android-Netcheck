package org.netcheck.app.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.telephony.TelephonyManager
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavController
import java.net.InetAddress
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.netcheck.app.core.Clues
import org.netcheck.app.core.Conn
import org.netcheck.app.core.ConnStatus
import org.netcheck.app.core.Graph
import org.netcheck.app.core.Rule
import org.netcheck.app.core.RuleKind
import org.netcheck.app.data.isLocal
import org.netcheck.app.data.matchServer
import org.netcheck.app.lists.TRACKERS
import org.netcheck.app.ui.Btn
import org.netcheck.app.ui.Empty
import org.netcheck.app.ui.Icons
import org.netcheck.app.ui.NetButton
import org.netcheck.app.ui.Section
import org.netcheck.app.ui.TopBar
import org.netcheck.app.ui.theme.Net

@Composable
fun ConnectionScreen(nav: NavController, id: Long) {
    // An empty list means that the record is gone, and null means that it is loading.
    val found by remember(id) { Graph.store.connection(id).map { listOfNotNull(it) } }.collectAsStateWithLifecycle(null)
    Column(Modifier.fillMaxSize()) {
        TopBar("Connection details", back = true, onNav = { nav.navigateUp() })
        val list = found ?: return@Column
        if (list.isEmpty()) Empty("Connection not found", "Its record was deleted from this phone.")
        else Details(nav, list.first())
    }
}

@Composable
private fun Details(nav: NavController, conn: Conn) {
    val context = LocalContext.current
    val scope = LocalLifecycleOwner.current.lifecycleScope
    val rules by Graph.store.rules.collectAsStateWithLifecycle(emptyList())
    val sources by Graph.lists.sources.collectAsStateWithLifecycle()
    val clues by produceState(Clues(), conn.id) { value = Graph.store.clues(conn) }
    val operators = remember {
        context.getSystemService(TelephonyManager::class.java)
            ?.let { listOfNotNull(it.networkOperatorName, it.simOperatorName) }.orEmpty()
    }
    var reverseName by remember(conn.id) { mutableStateOf<String?>(null) }
    val server = conn.server
    val blocked = rules.blocksServer(server)
    val protocol = protocolName(conn)
    val transport = transportName(conn)
    val fields = buildList {
        add("App" to (whyUnknown(conn) ?: conn.appName))
        likelyApp(conn, clues)?.let { add("Likely" to it) }
        add("Usual use" to portMeaning(conn))
        add("Country" to countryLabel(conn.country))
        add("Network owner" to (conn.owner ?: "Unknown"))
        networkNote(conn.owner, conn.host, operators)?.let { add("About this network" to it) }
        add("Server address" to conn.daddr.ifEmpty { "None, the app did not get it" })
        val names = (listOfNotNull(conn.host) + clues.names).distinct()
        if (names.size > 1 || conn.uid == -1) {
            add("Names seen for this address" to names.joinToString("\n").ifEmpty { "None" })
        }
        if (conn.uid == -1 && clues.apps.isNotEmpty()) add("Apps seen at this address" to clues.apps.joinToString("\n"))
        reverseName?.let { add("Name from DNS server" to it) }
        add("Port and protocol" to when {
            transport == "ICMP" -> transport
            protocol == transport -> "${conn.dport}, $transport"
            else -> "${conn.dport}, $protocol over $transport"
        })
        add("Known tracker" to when {
            conn.tracker != null -> "Yes, ${conn.tracker}"
            sources.none { it.id == TRACKERS && it.updated > 0 } -> "Unknown"
            else -> "No"
        })
        val lists = conn.host?.let(Graph.lists::listsWith).orEmpty()
        if (lists.isNotEmpty()) add("On these lists" to lists.joinToString("\n"))
        if (conn.status == ConnStatus.BLOCKED) add("Blocked" to (conn.blockReason ?: "Yes"))
        add("Started" to DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.MEDIUM).format(Date(conn.time)))
        val end = conn.endTime
        add("Length" to when {
            conn.status == ConnStatus.BLOCKED -> "Never opened"
            conn.status == ConnStatus.OPEN -> "Still open"
            end != null -> duration(context, end - conn.time)
            else -> "Unknown"
        })
        add("Sent / received" to "${bytes(context, conn.sent)} / ${bytes(context, conn.received)}")
    }
    val (security, color) = when (conn.encrypted) {
        true -> "Encrypted" to Net.c.ok
        false -> "Not encrypted, readable by others" to Net.c.high
        null -> "Encryption unknown" to Net.c.mute
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Column(Modifier.padding(16.dp)) {
            Text(server, color = Net.c.text, style = Net.title)
            Row(Modifier.padding(top = 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                if (conn.encrypted != null) Icon(if (conn.encrypted) Icons.Locked else Icons.Unlocked, null, Modifier.size(20.dp), color)
                Text(security, color = color, style = Net.small)
            }
        }
        HorizontalDivider(color = Net.c.line)
        if (conn.status == ConnStatus.BLOCKED) Unblock(nav, conn, rules)
        fields.forEach { (label, value) ->
            Row(
                Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(horizontal = 16.dp, vertical = 10.dp),
                Arrangement.spacedBy(16.dp),
            ) {
                Text(label, color = Net.c.mute, style = Net.small)
                Text(value, Modifier.weight(1f), Net.c.text, style = Net.small, textAlign = TextAlign.End)
            }
            HorizontalDivider(color = Net.c.line)
        }
        conn.preview?.let {
            Section("What was sent")
            Text(
                it,
                Modifier.fillMaxWidth().padding(start = 16.dp, top = 8.dp, end = 16.dp)
                    .background(Net.c.tile, RoundedCornerShape(8.dp)).padding(12.dp),
                Net.c.text, style = Net.small.copy(fontFamily = FontFamily.Monospace),
            )
        }
        if (reverseName == null && conn.daddr.isNotEmpty() && !isLocal(conn.daddr)) {
            Column(Modifier.padding(start = 16.dp, top = 16.dp, end = 16.dp), Arrangement.spacedBy(8.dp)) {
                Text(
                    "Your DNS server may know a name for this address. Asking sends the address to that server.",
                    color = Net.c.mute, style = Net.small,
                )
                NetButton("Ask DNS server", Modifier.fillMaxWidth()) {
                    reverseName = "Looking up"
                    scope.launch { reverseName = lookUpName(conn.daddr) ?: "No confirmed name" }
                }
            }
        }
        Box(Modifier.padding(16.dp)) {
            ButtonPair(
                {
                    NetButton(if (blocked) "Unblock this server" else "Block this server", it, Btn.DANGER) {
                        scope.launch { setServerBlocked(rules, server, !blocked) }
                    }
                },
                {
                    NetButton("Copy details", it) {
                        val text = (listOf("Server" to server, "Encryption" to security) + fields + listOfNotNull(conn.preview?.let { p -> "What was sent" to p }))
                            .joinToString("\n") { (label, value) -> "$label: $value" }
                        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Connection details", text))
                        Toast.makeText(context, "Details copied", Toast.LENGTH_SHORT).show()
                    }
                },
            )
        }
    }
}

/** Sends the address to the phone's DNS server. Null also when the name does not lead back to the address. */
private suspend fun lookUpName(ip: String): String? = withContext(Dispatchers.IO) {
    val address = InetAddress.getByName(ip)
    address.canonicalHostName.takeIf { it != address.hostAddress }
}

/** The rule for a parent domain also blocks the server, so unblocking has to find that one. */
private fun List<Rule>.ruleFor(server: String): Rule? {
    val own = filter { it.kind == RuleKind.SERVER }
    val blocking = matchServer(server, own.filter { it.enabled }.map { it.value }.toSet())
    return own.find { it.value == (blocking ?: server) }
}

internal fun List<Rule>.blocksServer(server: String) = ruleFor(server)?.enabled == true

internal suspend fun setServerBlocked(rules: List<Rule>, server: String, blocked: Boolean) {
    val rule = rules.ruleFor(server)
    if (rule != null) Graph.store.setRuleEnabled(rule.id, blocked)
    else if (blocked) Graph.store.addRule(RuleKind.SERVER, server, server)
}
