package org.netcheck.app.ui.screens

import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavController
import kotlinx.coroutines.launch
import org.netcheck.app.core.AppInfo
import org.netcheck.app.core.Graph
import org.netcheck.app.core.Risk
import org.netcheck.app.ui.AppIcon
import org.netcheck.app.ui.Chips
import org.netcheck.app.ui.Empty
import org.netcheck.app.ui.Icons
import org.netcheck.app.ui.Line
import org.netcheck.app.ui.Route
import org.netcheck.app.ui.SearchField
import org.netcheck.app.ui.theme.Net

private enum class AppSort(val label: String, val order: Comparator<AppInfo>) {
    RISK("Riskiest first", compareByDescending<AppInfo> { it.score }.thenBy { it.name.lowercase() }),
    DATA("Most data", compareByDescending<AppInfo> { it.sent + it.received }.thenBy { it.name.lowercase() }),
    NAME("Name", compareBy<AppInfo> { it.name.lowercase() }),
}

@Composable
fun AppsScreen(nav: NavController) {
    var query by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf(AppSort.RISK) }
    val apps by Graph.store.apps.collectAsStateWithLifecycle(null)
    val prefs by Graph.settings.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val list = remember(apps, query, sort) {
        apps?.filter { it.name.contains(query.trim(), true) || it.pkg.contains(query.trim(), true) }?.sortedWith(sort.order)
    }

    Column(Modifier.fillMaxSize()) {
        SearchField(query, "Search apps") { query = it }
        Chips(AppSort.entries.map { it to it.label }, sort) { sort = it }
        if (list == null) return@Column
        if (list.isEmpty()) {
            if (query.isBlank()) Empty("No apps yet", "Installed apps appear here.")
            else Empty("No matches", "No app matches this search.")
        }
        Text(
            "Data use of the last ${counted(prefs.keepDays, "day", "days")}. Tap Wi-Fi or mobile data to turn it off for one app.",
            Modifier.padding(16.dp, 4.dp), Net.c.mute, style = Net.small,
        )
        LazyColumn(Modifier.weight(1f)) {
            items(list, key = { it.pkg }) { app ->
                val sub = if (app.connections == 0) "No connections"
                else "${bytes(context, app.sent + app.received)} used. " +
                    app.countries.joinToString { countryLabel(it) }.ifEmpty { "Unknown" }
                AppNetworkLine(app, sub, nav)
            }
        }
    }
}

internal val AppInfo.onWifi get() = wifi && !blocked
internal val AppInfo.onMobile get() = mobile && !blocked

@Composable
private fun AppNetworkLine(app: AppInfo, sub: String, nav: NavController) {
    val scope = LocalLifecycleOwner.current.lifecycleScope
    fun set(wifi: Boolean, mobile: Boolean) {
        scope.launch { Graph.store.setAppNetwork(app.pkg, wifi, mobile) }
    }
    Line(
        app.name, sub = sub, risk = app.risk, metaColor = Net.c.high,
        meta = when {
            app.onWifi && app.onMobile -> null
            app.onWifi -> "Wi-Fi only"
            app.onMobile -> "Mobile data only"
            else -> "No internet"
        },
        onClick = { nav.navigate("${Route.APP}/${Uri.encode(app.pkg)}") },
        left = { AppIcon(app.pkg, app.name, app.risk == Risk.HIGH) },
        right = {
            Row {
                NetworkToggle("Wi-Fi for ${app.name}", app.onWifi, Icons.Wifi, Icons.WifiOff) { set(it, app.onMobile) }
                NetworkToggle("Mobile data for ${app.name}", app.onMobile, Icons.Mobile, Icons.MobileOff) { set(app.onWifi, it) }
            }
        },
    )
}

@Composable
private fun NetworkToggle(label: String, on: Boolean, icon: ImageVector, offIcon: ImageVector, onChange: (Boolean) -> Unit) {
    IconToggleButton(on, onChange, Modifier.size(48.dp)) {
        Icon(if (on) icon else offIcon, label, tint = if (on) Net.c.accent else Net.c.high)
    }
}
