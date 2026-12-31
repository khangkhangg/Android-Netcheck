package org.netcheck.app.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.DateUtils
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavController
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.netcheck.app.core.Graph
import org.netcheck.app.core.Theme
import org.netcheck.app.hotspot.Hotspot
import org.netcheck.app.ui.AppIcon
import org.netcheck.app.ui.AppLock
import org.netcheck.app.ui.Btn
import org.netcheck.app.ui.Icons
import org.netcheck.app.ui.Line
import org.netcheck.app.ui.NetButton
import org.netcheck.app.ui.Route
import org.netcheck.app.ui.SearchField
import org.netcheck.app.ui.Section
import org.netcheck.app.ui.SwitchLine
import org.netcheck.app.ui.TopBar
import org.netcheck.app.ui.theme.Net

private enum class Ask { DAYS, THEME, CLEAR, LOCK }

private val DayChoices = listOf(1 to "1 day", 7 to "7 days", 30 to "30 days")
private val ThemeChoices = listOf(Theme.SYSTEM to "Same as the phone", Theme.DARK to "Dark", Theme.LIGHT to "Light")

@Composable
fun SettingsScreen(nav: NavController, onMenu: () -> Unit) {
    val context = LocalContext.current
    val links = LocalUriHandler.current
    val activity = LocalActivity.current as ComponentActivity
    val scope = activity.lifecycleScope
    val prefs by Graph.settings.state.collectAsStateWithLifecycle()
    val sources by Graph.lists.sources.collectAsStateWithLifecycle()
    val locked by Graph.engine.locked.collectAsStateWithLifecycle()
    val running by Graph.engine.running.collectAsStateWithLifecycle()
    val hotspot by Hotspot.address.collectAsStateWithLifecycle()
    val portTaken by Hotspot.portTaken.collectAsStateWithLifecycle()
    LifecycleResumeEffect(Unit) {
        Graph.engine.checkLock()
        onPauseOrDispose {}
    }
    var ask by rememberSaveable { mutableStateOf<Ask?>(null) }
    var choosingApps by rememberSaveable { mutableStateOf(false) }
    if (choosingApps) {
        WatchedApps(prefs.watchOnly) { choosingApps = false }
        return
    }

    when (ask) {
        Ask.DAYS -> ChoiceDialog("Keep records for", DayChoices, prefs.keepDays, { ask = null }) { days ->
            Graph.settings.update { it.copy(keepDays = days) }
        }
        Ask.THEME -> ChoiceDialog("Theme", ThemeChoices, prefs.theme, { ask = null }) { theme ->
            Graph.settings.update { it.copy(theme = theme) }
        }
        Ask.CLEAR -> AlertDialog(
            onDismissRequest = { ask = null },
            confirmButton = {
                NetButton("Clear", kind = Btn.DANGER) {
                    ask = null
                    scope.launch {
                        Graph.store.clearHistory()
                        Graph.calls.clearHistory()
                    }
                }
            },
            dismissButton = { NetButton("Cancel") { ask = null } },
            title = { Text("Clear history?", style = Net.title) },
            text = { Text("This deletes the connection records, call records and alerts on this phone. You cannot undo it. Your rules stay. Watched apps start learning again.", style = Net.body) },
        )
        Ask.LOCK -> VpnLockDialog { ask = null }
        null -> Unit
    }

    Column(Modifier.fillMaxSize().background(Net.c.bg).navigationBarsPadding()) {
        TopBar("Settings", true, { nav.popBackStack() })
        LazyColumn {
            item {
                Section("Recording")
                SwitchLine("Start when the phone starts", prefs.startOnBoot) { on ->
                    Graph.settings.update { it.copy(startOnBoot = on) }
                }
                MoreLine("Keep records for", if (prefs.keepDays == 1) "1 day" else "${prefs.keepDays} days") { ask = Ask.DAYS }
                MoreLine(
                    "Watch only chosen apps",
                    when (prefs.watchOnly.size) {
                        0 -> "Off, all apps are watched"
                        1 -> "On, 1 app is watched"
                        else -> "On, ${prefs.watchOnly.size} apps are watched"
                    },
                ) { choosingApps = true }
            }
            item {
                Section("Network")
                MoreLine("VPN lock", if (locked) "On" else "Off, blocked apps can connect while Netcheck is stopped") { ask = Ask.LOCK }
                MoreLine("VPN", prefs.vpn.ifEmpty { if (prefs.tailscale) "Tailscale" else "Off" }) { nav.navigate(Route.VPN) }
                MoreLine("Hotspot", hotspotState(prefs.hotspot, running, portTaken, hotspot)) { nav.navigate(Route.HOTSPOT) }
            }
            item {
                Section("Security")
                SwitchLine(
                    "App lock", prefs.appLock,
                    if (prefs.appLock) "Opens with your fingerprint, face or PIN" else "Off, Netcheck opens right away",
                ) { on ->
                    if (AppLock.available(context)) AppLock.change(activity, on)
                    else if (!on) Graph.settings.update { it.copy(appLock = false) }
                    else Toast.makeText(context, "Set a screen lock in Android's settings first.", Toast.LENGTH_LONG).show()
                }
                WebViewLine()
            }
            item {
                Section("Backup")
                BackupLines()
            }
            item {
                Section("Save or share")
                Line(
                    "Save connection list", sub = "CSV, opens in Excel",
                    onClick = {
                        scope.launch {
                            try {
                                share(context, Graph.store.exportCsv(context), "text/csv")
                            } catch (_: IOException) {
                                Toast.makeText(context, "The list could not be saved. The storage may be full.", Toast.LENGTH_LONG).show()
                            }
                        }
                    },
                    left = { Icon(Icons.Save, null, tint = Net.c.accent) },
                    right = { Icon(Icons.Chevron, null, tint = Net.c.mute) },
                )
                RawTraffic()
            }
            item {
                Section("Notify me about")
                SwitchLine("High risks and new access", prefs.notifyHighRisk) { on -> Graph.settings.update { it.copy(notifyHighRisk = on) } }
                SwitchLine("New countries", prefs.notifyCountries) { on -> Graph.settings.update { it.copy(notifyCountries = on) } }
                SwitchLine("Newly installed apps", prefs.notifyNewApps) { on -> Graph.settings.update { it.copy(notifyNewApps = on) } }
            }
            item {
                Section("Lists and look")
                val updated = sources.maxOfOrNull { it.updated } ?: 0L
                MoreLine(
                    "Public lists",
                    if (updated == 0L) "Not downloaded yet" else "Last update: " + DateUtils.getRelativeDateTimeString(
                        context, updated, DateUtils.DAY_IN_MILLIS, DateUtils.WEEK_IN_MILLIS, 0,
                    ),
                ) { nav.navigate(Route.LISTS) }
                MoreLine("Theme", ThemeChoices.first { it.first == prefs.theme }.second) { ask = Ask.THEME }
            }
            item {
                Section("History")
                Line(
                    "Clear history", sub = "Deletes connections, calls and alerts",
                    onClick = { ask = Ask.CLEAR },
                    left = { Icon(Icons.Trash, null, tint = Net.c.accent) },
                )
            }
            item {
                Section("About")
                val version = remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
                Line("Netcheck $version", sub = "Free and open source under the GPLv3 license")
                fun openLink(url: String) {
                    try {
                        links.openUri(url)
                    } catch (_: IllegalArgumentException) {
                        Toast.makeText(context, "No browser is installed.", Toast.LENGTH_LONG).show()
                    }
                }
                Line("Developer", sub = "Khang")
                Line("Website", sub = "www.vietnamcos.com", onClick = { openLink("https://www.vietnamcos.com") })
                Line("Based on NetGuard", sub = "By Marcel Bokhorst, under the GPLv3 license")
                Line("Uses open source code from Tailscale", sub = "By Tailscale Inc and contributors, under the BSD-3-Clause license")
                Line("Uses OpenVPN 3", sub = "By OpenVPN Inc and contributors, under the MPL 2.0 license")
                Line("Uses open source code from AmneziaWG", sub = "WireGuard connections, under the MIT license")
                Line("IP geolocation by DB-IP", sub = "https://db-ip.com", divider = false, onClick = { openLink("https://db-ip.com") })
            }
        }
    }
}

@Composable
internal fun MoreLine(title: String, sub: String, onClick: () -> Unit) {
    Line(title, sub = sub, onClick = onClick, right = { Icon(Icons.Chevron, null, tint = Net.c.mute) })
}

@Composable
private fun RawTraffic() {
    val context = LocalContext.current
    val scope = (LocalActivity.current as ComponentActivity).lifecycleScope
    val running by Graph.engine.running.collectAsStateWithLifecycle()
    val recording by Graph.engine.recordingPcap.collectAsStateWithLifecycle()
    fun toggle() {
        if (!recording) return Graph.engine.startPcap(context)
        scope.launch {
            val file = withContext(Dispatchers.IO) { Graph.engine.stopPcap(context) }
            if (file != null) share(context, file, "application/vnd.tcpdump.pcap")
            else Toast.makeText(context, "No traffic was recorded.", Toast.LENGTH_LONG).show()
        }
    }
    val ready = running || recording
    Line(
        if (recording) "Stop and share raw traffic" else "Record raw traffic",
        sub = when {
            recording -> "Recording now"
            running -> "PCAP, opens in Wireshark"
            else -> "Start watching on the Status screen first"
        },
        onClick = if (ready) ::toggle else null,
        left = { Icon(if (recording) Icons.Stop else Icons.Save, null, tint = if (ready) Net.c.accent else Net.c.mute) },
    )
}

private fun share(context: Context, file: Uri, type: String) {
    val send = Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, file)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(send, null))
}

@Composable
private fun <T> ChoiceDialog(title: String, options: List<Pair<T, String>>, selected: T, onClose: () -> Unit, onPick: (T) -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = { NetButton("Cancel", onClick = onClose) },
        title = { Text(title, style = Net.title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                options.forEach { (value, label) ->
                    Line(
                        label,
                        Modifier.selectable(value == selected, role = Role.RadioButton) { onPick(value); onClose() },
                        divider = false,
                        right = { RadioButton(value == selected, null) },
                    )
                }
            }
        },
    )
}

@Composable
private fun WatchedApps(chosen: Set<String>, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val apps by Graph.store.apps.collectAsStateWithLifecycle(emptyList())
    var query by rememberSaveable { mutableStateOf("") }
    Column(Modifier.fillMaxSize().background(Net.c.bg).navigationBarsPadding().imePadding()) {
        TopBar("Watch only chosen apps", true, onBack)
        SearchField(query, "Search apps") { query = it }
        LazyColumn {
            item {
                Text("When no app is chosen, Netcheck watches all of them.", Modifier.padding(16.dp, 8.dp), Net.c.mute, style = Net.small)
            }
            items(apps.filter { it.name.contains(query.trim(), true) }, key = { it.pkg }) { app ->
                SwitchLine(app.name, app.pkg in chosen, left = { AppIcon(app.pkg, app.name) }) { on ->
                    Graph.settings.update { it.copy(watchOnly = if (on) it.watchOnly + app.pkg else it.watchOnly - app.pkg) }
                }
            }
        }
    }
}
