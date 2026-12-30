package org.netcheck.app.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.NavController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.netcheck.app.core.AppInfo
import org.netcheck.app.core.Conn
import org.netcheck.app.core.ConnFilter
import org.netcheck.app.core.ConnStatus
import org.netcheck.app.core.Graph
import org.netcheck.app.core.HIGH_SCORE
import org.netcheck.app.core.Risk
import org.netcheck.app.core.RiskReason
import org.netcheck.app.ui.AppIcon
import org.netcheck.app.ui.Btn
import org.netcheck.app.ui.Empty
import org.netcheck.app.ui.Icons
import org.netcheck.app.ui.Line
import org.netcheck.app.ui.NetButton
import org.netcheck.app.ui.RiskTag
import org.netcheck.app.ui.Route
import org.netcheck.app.ui.Section
import org.netcheck.app.ui.SwitchLine
import org.netcheck.app.ui.TopBar
import org.netcheck.app.ui.theme.Net

private const val CONNECTION_LIMIT = 500
private const val SHORT_LIST = 10

@Composable
fun AppScreen(nav: NavController, pkg: String) {
    val apps by Graph.store.apps.collectAsStateWithLifecycle(null)
    Column(Modifier.fillMaxSize()) {
        TopBar("App details", back = true, onNav = { nav.navigateUp() })
        val list = apps ?: return@Column
        val app = list.find { it.pkg == pkg }
        if (app == null) Empty("App not found", "It is no longer installed on this phone.")
        else Details(nav, app)
    }
}

private class Server(val name: String, val country: String, val bytes: Long, val latestId: Long, val reached: Boolean)

@Composable
private fun Details(nav: NavController, app: AppInfo) {
    val context = LocalContext.current
    val prefs by Graph.settings.state.collectAsStateWithLifecycle()
    val scope = LocalLifecycleOwner.current.lifecycleScope
    val rules by Graph.store.rules.collectAsStateWithLifecycle(emptyList())
    val conns by remember(app.pkg) { Graph.store.connections("", ConnFilter.ALL, app.pkg, CONNECTION_LIMIT) }
        .collectAsStateWithLifecycle(emptyList())
    val servers = remember(conns) { conns.toServers() }
    val watched by Graph.store.watched.collectAsStateWithLifecycle(emptyList())
    var allServers by rememberSaveable { mutableStateOf(false) }
    var showPermissions by rememberSaveable { mutableStateOf(false) }
    val owner = LocalLifecycleOwner.current
    // Read again on return, because the user may have changed them in Android settings.
    val permissions by produceState<Permissions?>(null, app.pkg) {
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) { value = withContext(Dispatchers.IO) { loadPermissions(context, app.pkg) } }
    }

    LazyColumn(Modifier.fillMaxSize()) {
        item { Header(app) }
        item { Actions(app) }
        if (app.reasons.isNotEmpty()) {
            item { Section("Why it is flagged") }
            items(app.reasons) { Reason(it) }
        }
        item {
            Section("Data used, last ${counted(prefs.keepDays, "day", "days")}")
            DataLine("Total", app.sent + app.received)
            DataLine("Sent", app.sent)
            DataLine("Received", app.received)
        }
        item {
            Section("Internet access")
            SwitchLine("Wi-Fi", app.onWifi, left = { Icon(Icons.Wifi, null, tint = Net.c.mute) }) {
                scope.launch { Graph.store.setAppNetwork(app.pkg, it, app.onMobile) }
            }
            SwitchLine("Mobile data", app.onMobile, left = { Icon(Icons.Mobile, null, tint = Net.c.mute) }) {
                scope.launch { Graph.store.setAppNetwork(app.pkg, app.onWifi, it) }
            }
        }
        if (app.installed && app.uid >= 0) item {
            SwitchLine("Trust this app", app.kept, "Shows its ads and skips warnings. Known malware servers stay blocked.") {
                scope.launch { Graph.store.setTrusted(app.pkg, it) }
            }
            MoreLine("Watch list", watched.find { it.pkg == app.pkg }?.let { watchState(it) } ?: "Not watched") {
                nav.navigate("${Route.WATCH}/${Uri.encode(app.pkg)}")
            }
        }
        permissions?.let { p ->
            item { Section("Permissions", "Change") { openAppSettings(context, app.pkg) } }
            if (p.special.isEmpty() && p.private.isEmpty()) item {
                Text(
                    "This app does not ask for private data.",
                    Modifier.padding(16.dp, 8.dp), Net.c.mute, style = Net.small,
                )
            }
            items(p.special) { AccessLine(it, Net.c.high) }
            items(p.private) { AccessLine(it, Net.c.text) }
            if (p.other.isNotEmpty()) item {
                val sub = if (showPermissions) p.other.joinToString("\n") else "Allowed without asking, such as internet access"
                Column(Modifier.clickable(role = Role.Button) { showPermissions = !showPermissions }.fillMaxWidth().padding(16.dp, 12.dp)) {
                    Text(if (showPermissions) "Hide other permissions" else "Show ${counted(p.other.size, "other permission", "other permissions")}", color = Net.c.accent, style = Net.body)
                    Text(sub, color = Net.c.mute, style = Net.small)
                }
            }
        }
        item {
            Section(
                "Servers, ${counted(app.connections, "connection", "connections")}",
                if (servers.size <= SHORT_LIST) null else if (allServers) "Show fewer" else "Show all ${servers.size}",
            ) { allServers = !allServers }
            if (conns.size == CONNECTION_LIMIT) Text(
                "Sizes are from the latest $CONNECTION_LIMIT connections.",
                Modifier.padding(horizontal = 16.dp), Net.c.mute, style = Net.small,
            )
        }
        items(if (allServers) servers else servers.take(SHORT_LIST), key = { "server/${it.name}" }) { server ->
            val blocked = rules.blocksServer(server.name)
            Line(
                server.name, sub = countryLabel(server.country) + if (server.reached) "" else ". Blocked, nothing was sent",
                onClick = { nav.navigate("${Route.CONNECTION}/${server.latestId}") },
                right = {
                    Column(horizontalAlignment = Alignment.End) {
                        Text(bytes(context, server.bytes), color = Net.c.text, style = Net.small)
                        val label = if (blocked) "Unblock server" else "Block server"
                        Text(
                            label,
                            Modifier.clickable(role = Role.Button) { scope.launch { setServerBlocked(rules, server.name, !blocked) } }
                                .semantics { contentDescription = "$label ${server.name}" }
                                .heightIn(min = 48.dp).wrapContentHeight(),
                            if (blocked) Net.c.high else Net.c.accent, style = Net.tiny,
                        )
                    }
                },
            )
        }
    }
}

@Composable
private fun DataLine(title: String, size: Long) = Line(
    title,
    right = { Text(bytes(LocalContext.current, size), color = Net.c.text, style = Net.body) },
)

@Composable
private fun Header(app: AppInfo) {
    Row(Modifier.fillMaxWidth().padding(16.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        AppIcon(app.pkg, app.name, app.risk == Risk.HIGH)
        Column(Modifier.weight(1f)) {
            Text(app.name, color = Net.c.text, style = Net.title)
            Text(app.pkg, color = Net.c.mute, style = Net.small)
            if (app.score > 0) Text("Risk score ${app.score} of 100. High risk starts at $HIGH_SCORE.", color = Net.c.text, style = Net.small)
        }
        RiskTag(app.risk)
    }
}

@Composable
private fun Actions(app: AppInfo) {
    val activity = LocalActivity.current
    val scope = LocalLifecycleOwner.current.lifecycleScope
    var reporting by rememberSaveable { mutableStateOf(false) }
    if (reporting) AppReportDialog(app) { reporting = false }
    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp), Arrangement.spacedBy(8.dp)) {
        ButtonPair(
            {
                NetButton(if (app.blocked) "Unblock this app" else "Block this app", it, Btn.DANGER) {
                    scope.launch { Graph.store.setAppBlocked(app.pkg, !app.blocked) }
                }
            },
            {
                NetButton(if (app.blockTrackers) "Allow its ads" else "Block its ads", it) {
                    scope.launch { Graph.store.setBlockTrackers(app.pkg, !app.blockTrackers) }
                }
            },
        )
        // Android cannot uninstall system apps, so their button opens the settings page.
        if (app.uid >= 0) NetButton(
            if (app.system) "Turn off in settings" else "Uninstall app", Modifier.fillMaxWidth(), Btn.DANGER_OUTLINE,
            if (app.system) null else Icons.Trash,
        ) { activity?.let { Graph.scanner.uninstall(it, app.pkg) } }
        // Traffic without a known app has a negative uid.
        if (!app.system && app.installed && app.uid >= 0) {
            NetButton("Report this app", Modifier.fillMaxWidth()) { reporting = true }
            DebugApp(app)
        }
    }
}

/** Not a [Line], because that cuts the text after 2 lines. */
@Composable
private fun Reason(reason: RiskReason) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        val icon = when (reason.kind) {
            RiskReason.Kind.COUNTRY -> Icons.Globe
            RiskReason.Kind.UNENCRYPTED -> Icons.Unlocked
            RiskReason.Kind.TRACKER, RiskReason.Kind.ADWARE, RiskReason.Kind.SCREEN_READER -> Icons.Eye
            RiskReason.Kind.PERMISSION, RiskReason.Kind.DEVICE_ADMIN -> Icons.Shield
            else -> Icons.Alert
        }
        Icon(icon, null, tint = Net.c.high)
        Column(Modifier.weight(1f)) {
            Text(reason.title, color = Net.c.text, style = Net.body)
            Text(reason.detail, color = Net.c.mute, style = Net.small)
        }
    }
    HorizontalDivider(color = Net.c.line)
}

private fun List<Conn>.toServers() = groupBy { it.server }.map { (name, conns) ->
    val latest = conns.maxBy { it.time }
    val size = conns.sumOf { it.sent + it.received }
    Server(name, latest.country, size, latest.id, size > 0 || conns.any { it.status != ConnStatus.BLOCKED })
}.sortedByDescending { it.bytes }

private fun openAppSettings(context: Context, pkg: String) =
    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", pkg, null)))

@Composable
private fun AccessLine(access: Access, color: Color) = Line(
    access.name, sub = access.parts,
    right = { Text(if (access.allowed) "Allowed" else "Not allowed", color = if (access.allowed) color else Net.c.mute, style = Net.small) },
)
