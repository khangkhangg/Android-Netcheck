package org.netcheck.app.ui.screens

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavController
import kotlinx.coroutines.launch
import org.netcheck.app.core.AdBlocking
import org.netcheck.app.core.AppInfo
import org.netcheck.app.core.Graph
import org.netcheck.app.lists.TRACKERS
import org.netcheck.app.ui.AppIcon
import org.netcheck.app.ui.Chips
import org.netcheck.app.ui.Empty
import org.netcheck.app.ui.SearchField
import org.netcheck.app.ui.Section
import org.netcheck.app.ui.SwitchLine
import org.netcheck.app.ui.TopBar
import org.netcheck.app.ui.theme.Net

private val Modes = listOf(AdBlocking.OFF to "Off", AdBlocking.ALL to "All apps", AdBlocking.CHOSEN to "Chosen apps")

@Composable
fun AdsScreen(nav: NavController) {
    val scope = (LocalActivity.current as ComponentActivity).lifecycleScope
    val own = LocalContext.current.packageName
    val prefs by Graph.settings.state.collectAsStateWithLifecycle()
    val apps by Graph.store.apps.collectAsStateWithLifecycle(null)
    val sources by Graph.lists.sources.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    val mode = prefs.adBlocking
    // Set once, so that no row moves under the finger. Exceptions come first when all apps are blocked.
    val places = remember(apps != null) {
        apps.orEmpty().sortedWith(compareBy({ it.blockTrackers == (mode == AdBlocking.ALL) }, { it.name.lowercase() }))
            .withIndex().associate { (place, app) -> app.pkg to place }
    }
    val rows = remember(apps, query, places) {
        apps?.filter { it.installed && it.pkg != own && it.name.contains(query.trim(), true) }
            ?.sortedBy { places[it.pkg] ?: Int.MAX_VALUE }
    }

    Column(Modifier.fillMaxSize()) {
        TopBar("Block ads", true, { nav.popBackStack() })
        LazyColumn(Modifier.weight(1f)) {
            item {
                Chips(Modes, mode) { new -> Graph.settings.update { it.copy(adBlocking = new) } }
                Text(
                    "Websites can show an empty box where an ad was. Ads from the same server as the content, such as in YouTube, still show. If an app or website stops working, allow ads for that app.",
                    Modifier.padding(16.dp, 8.dp), Net.c.mute, style = Net.small,
                )
                if (sources.none { it.id == TRACKERS && it.entries > 0 }) Text(
                    "Ads are blocked as soon as the ad list has downloaded.",
                    Modifier.padding(16.dp, 8.dp), Net.c.watch, style = Net.small,
                )
                if (!prefs.blockingOn) Text(
                    "Blocking is off, so ads are not blocked now.",
                    Modifier.padding(16.dp, 8.dp), Net.c.high, style = Net.small,
                )
            }
            if (mode == AdBlocking.OFF || rows == null) return@LazyColumn
            item {
                Section(if (mode == AdBlocking.ALL) "Turn off an app to allow its ads" else "Turn on an app to block its ads")
                SearchField(query, "Search apps") { query = it }
                if (rows.isEmpty()) Empty("No matches", "No app matches this search.")
            }
            items(rows, key = { it.pkg }) { app ->
                SwitchLine(app.name, app.blockTrackers, left = { AppIcon(app.pkg, app.name) }) { on ->
                    scope.launch { Graph.store.setBlockTrackers(app.pkg, on) }
                }
            }
        }
    }
}

/** [apps] is null while it loads. */
internal fun adState(mode: AdBlocking, apps: List<AppInfo>?): String {
    val installed = apps?.filter { it.installed }
    return when (mode) {
        AdBlocking.OFF -> "Off"
        AdBlocking.ALL -> when (val allowed = installed?.count { !it.blockTrackers } ?: 0) {
            0 -> "All apps"
            else -> "All apps except $allowed"
        }
        AdBlocking.CHOSEN -> when (val chosen = installed?.count { it.blockTrackers }) {
            null -> "Chosen apps"
            0 -> "No apps chosen"
            else -> counted(chosen, "app", "apps")
        }
    }
}
