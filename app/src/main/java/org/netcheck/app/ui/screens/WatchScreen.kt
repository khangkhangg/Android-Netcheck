package org.netcheck.app.ui.screens

import android.net.Uri
import android.text.format.DateUtils
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavController
import kotlinx.coroutines.launch
import org.netcheck.app.core.AppInfo
import org.netcheck.app.core.Graph
import org.netcheck.app.core.WatchItem
import org.netcheck.app.core.WatchItem.Kind
import org.netcheck.app.core.WatchItem.State
import org.netcheck.app.core.Watched
import org.netcheck.app.ui.AppIcon
import org.netcheck.app.ui.Btn
import org.netcheck.app.ui.Chips
import org.netcheck.app.ui.Empty
import org.netcheck.app.ui.Icons
import org.netcheck.app.ui.Line
import org.netcheck.app.ui.NetButton
import org.netcheck.app.ui.Route
import org.netcheck.app.ui.Section
import org.netcheck.app.ui.SwitchLine
import org.netcheck.app.ui.TopBar
import org.netcheck.app.ui.theme.Net

private val Months = listOf<Pair<Int?, String>>(1 to "1 month", 2 to "2 months", 6 to "6 months")

@Composable
fun WatchScreen(nav: NavController) {
    val watched by Graph.store.watched.collectAsStateWithLifecycle(null)
    val prefs by Graph.settings.state.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().background(Net.c.bg).navigationBarsPadding()) {
        TopBar("Watch list", true, { nav.popBackStack() })
        LazyColumn {
            item {
                SwitchLine("Watch new apps", prefs.watchNewApps, "Every new app, for 1 month") { on ->
                    Graph.settings.update { it.copy(watchNewApps = on) }
                }
                Note(
                    "Netcheck learns what an app does in its first week online. Then it checks everything new and tells you. " +
                        "A quiet app can still be harmful.",
                )
            }
            items(watched.orEmpty(), key = { it.pkg }) { app ->
                Line(
                    app.name, sub = watchState(app),
                    meta = app.unusual.size.takeIf { it > 0 }?.let { "$it unusual" },
                    metaColor = if (app.unusual.any { it.state == State.RISKY }) Net.c.high else Net.c.watch,
                    onClick = { nav.navigate("${Route.WATCH}/${Uri.encode(app.pkg)}") },
                    left = { AppIcon(app.pkg, app.name) },
                    right = { Icon(Icons.Chevron, null, tint = Net.c.mute) },
                )
            }
            if (watched?.isEmpty() == true) item {
                Empty("No apps watched yet", "New apps appear here. To watch an app you already have, open it under Apps.")
            }
        }
    }
}

/** One line about how far the watch is, also shown in the details of an app. */
@Composable
internal fun watchState(app: Watched): String {
    val context = LocalContext.current
    val now = System.currentTimeMillis()
    fun date(time: Long) = DateUtils.formatDateTime(context, time, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH)
    return when {
        app.until < now -> "Time is over. Keep watching or trust it"
        app.learnedAt == null -> "Waiting for its first connection"
        app.learnedAt > now -> "Learning what is normal until ${date(app.learnedAt)}"
        else -> "Watching until ${date(app.until)}"
    }
}

@Composable
fun WatchedScreen(nav: NavController, pkg: String) {
    val apps by Graph.store.apps.collectAsStateWithLifecycle(null)
    val watched by Graph.store.watched.collectAsStateWithLifecycle(null)
    Column(Modifier.fillMaxSize().background(Net.c.bg).navigationBarsPadding()) {
        TopBar("Watch list", true, { nav.popBackStack() })
        val app = (apps ?: return@Column).find { it.pkg == pkg }
        val list = watched ?: return@Column
        if (app == null) Empty("App not found", "It is no longer installed on this phone.")
        else Profile(nav, app, list.find { it.pkg == pkg })
    }
}

@Composable
private fun Profile(nav: NavController, app: AppInfo, watched: Watched?) {
    val activity = LocalActivity.current as ComponentActivity
    val context = LocalContext.current
    fun watch(months: Int?) = activity.lifecycleScope.launch { Graph.store.watch(app.pkg, months) }
    val over = watched != null && watched.until < System.currentTimeMillis()
    LazyColumn {
        item {
            Line(
                app.name, sub = watched?.let { watchState(it) } ?: "Not watched", left = { AppIcon(app.pkg, app.name) },
                onClick = { nav.navigate("${Route.APP}/${Uri.encode(app.pkg)}") }, right = { Icon(Icons.Chevron, null, tint = Net.c.mute) },
            )
            Section(if (watched == null) "Watch it for" else if (over) "Keep watching for" else "Watch time")
            Chips(Months, watched?.months.takeIf { !over }) { watch(it) }
            if (watched != null) Column(Modifier.padding(16.dp, 8.dp), Arrangement.spacedBy(8.dp)) {
                NetButton("I trust this app", Modifier.fillMaxWidth()) { watch(null) }
                if (!app.system) NetButton("Uninstall app", Modifier.fillMaxWidth(), Btn.DANGER_OUTLINE, Icons.Trash) {
                    Graph.scanner.uninstall(activity, app.pkg)
                }
            }
        }
        if (watched == null) return@LazyColumn
        val unusual = watched.unusual
        item {
            Section("Unusual", if (unusual.isEmpty()) null else "All of this is normal") {
                activity.lifecycleScope.launch { Graph.store.markNormal(app.pkg) }
            }
            if (unusual.isEmpty()) Note(if (watched.learnedAt == null || watched.learnedAt > System.currentTimeMillis()) "Nothing yet. Netcheck is still learning." else "Nothing so far.")
        }
        items(unusual, key = { "${it.kind}/${it.value}" }) { ItemLine(it, true) }
        if (watched.items.any { it.state == State.NORMAL }) item {
            Section("What is normal for it")
            val days = watched.days.filter { it.connections > 0 }
            if (days.isNotEmpty()) Line(
                "Data on a usual day",
                sub = "${bytes(context, days.sumOf { it.sent } / days.size)} sent, ${bytes(context, days.sumOf { it.received } / days.size)} received",
            )
        }
        val normal = watched.items.filter { it.state == State.NORMAL && it.kind != Kind.DATA }.sortedBy { it.kind != Kind.VERSION }
        items(normal, key = { "${it.kind}/${it.value}" }) { ItemLine(it, false) }
    }
}

@Composable
private fun ItemLine(item: WatchItem, unusual: Boolean) = Line(
    if (item.kind == Kind.DATA) item.note else item.value,
    sub = if (unusual && item.kind != Kind.DATA) item.note.ifEmpty { null } else if (item.kind == Kind.SERVER) item.note.substringBefore(",") else null,
    left = {
        val icon = when (item.kind) {
            Kind.SERVER -> Icons.Globe
            Kind.DATA -> Icons.Alert
            Kind.ACCESS -> Icons.Shield
            Kind.SOURCE, Kind.VERSION -> Icons.Grid
        }
        Icon(icon, null, tint = if (!unusual) Net.c.mute else if (item.state == State.RISKY) Net.c.high else Net.c.watch)
    },
    right = { Text(time(LocalContext.current, item.time), color = Net.c.mute, style = Net.small) },
)

@Composable
private fun Note(text: String) = Text(text, Modifier.padding(16.dp, 8.dp), Net.c.mute, style = Net.small)
