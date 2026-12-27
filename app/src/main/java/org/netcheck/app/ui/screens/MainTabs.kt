package org.netcheck.app.ui.screens

import android.app.Activity
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SecondaryScrollableTabRow
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import kotlinx.coroutines.launch
import org.netcheck.app.core.Graph
import org.netcheck.app.ui.Btn
import org.netcheck.app.ui.Icons
import org.netcheck.app.ui.NetButton
import org.netcheck.app.ui.Route
import org.netcheck.app.ui.TopBar
import org.netcheck.app.ui.theme.Net

internal val tabRoutes = listOf(Route.STATUS, Route.CONNECTIONS, Route.APPS, Route.COUNTRIES)
private val tabNames = listOf("Status", "Connections", "Apps", "Countries")

/** [onTab] reports the visible tab, which a swipe changes without a new route. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainTabs(nav: NavController, onMenu: () -> Unit, first: Int, onTab: (Int) -> Unit) {
    val context = LocalContext.current
    val pager = rememberPagerState(initialPage = first) { tabRoutes.size }
    val scope = rememberCoroutineScope()
    val running by Graph.engine.running.collectAsStateWithLifecycle()
    val start = rememberVpnStart()
    LaunchedEffect(pager.currentPage) { onTab(pager.currentPage) }

    Column(Modifier.fillMaxSize()) {
        TopBar("Netcheck", back = false, onNav = onMenu) {
            if (running) NetButton("Stop", kind = Btn.PRIMARY, icon = Icons.Stop) { Graph.engine.stop(context) }
            else NetButton("Start", kind = Btn.PRIMARY, icon = Icons.Play, onClick = start)
        }
        val large = largeText()
        val tabs = @Composable {
            tabNames.forEachIndexed { i, name ->
                val selected = pager.currentPage == i
                Tab(selected, onClick = { scope.launch { pager.animateScrollToPage(i) } }) {
                    Text(
                        name,
                        Modifier.padding(horizontal = if (large) 16.dp else 0.dp, vertical = 14.dp),
                        color = if (selected) Net.c.accent else Net.c.mute, style = Net.label, maxLines = 1,
                    )
                }
            }
        }
        if (large) SecondaryScrollableTabRow(pager.currentPage, containerColor = Net.c.bar, edgePadding = 0.dp, tabs = tabs)
        else SecondaryTabRow(pager.currentPage, containerColor = Net.c.bar, tabs = tabs)
        HorizontalPager(pager, Modifier.weight(1f)) { page ->
            when (page) {
                0 -> StatusScreen(nav, start)
                1 -> ConnectionsScreen(nav)
                2 -> AppsScreen(nav)
                else -> CountriesScreen()
            }
        }
    }
}

/** Explains the VPN once, then lets Android ask for permission, then starts the engine. */
@Composable
private fun rememberVpnStart(): () -> Unit {
    val context = LocalContext.current
    var explain by rememberSaveable { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == Activity.RESULT_OK) Graph.engine.start(context)
        else Toast.makeText(context, "Netcheck cannot start without the VPN permission", Toast.LENGTH_LONG).show()
    }
    val start = {
        val question = Graph.engine.prepare(context)
        if (question == null) Graph.engine.start(context) else permission.launch(question)
    }
    if (explain) AlertDialog(
        onDismissRequest = { explain = false },
        title = { Text("Before you start", color = Net.c.text, style = Net.title) },
        text = {
            Text(
                "Netcheck runs as a local VPN on this phone. It sends nothing about you to a server. " +
                    "Any other VPN app turns off while Netcheck runs. You can add your own VPN under Settings.",
                Modifier.verticalScroll(rememberScrollState()), color = Net.c.text, style = Net.body,
            )
        },
        confirmButton = {
            NetButton("Continue", kind = Btn.PRIMARY) {
                explain = false
                Graph.settings.update { it.copy(onboarded = true) }
                start()
            }
        },
        dismissButton = { NetButton("Cancel") { explain = false } },
    )
    return { if (Graph.settings.state.value.onboarded) start() else { explain = true } }
}

/** True when side by side items no longer fit. */
@Composable
internal fun largeText() = LocalDensity.current.fontScale > 1.15f

/** Two buttons side by side, or stacked for large text. */
@Composable
internal fun ButtonPair(first: @Composable (Modifier) -> Unit, second: @Composable (Modifier) -> Unit) {
    if (largeText()) Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
        first(Modifier.fillMaxWidth())
        second(Modifier.fillMaxWidth())
    } else Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
        first(Modifier.weight(1f))
        second(Modifier.weight(1f))
    }
}
