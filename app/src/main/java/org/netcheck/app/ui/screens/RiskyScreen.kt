package org.netcheck.app.ui.screens

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavController
import kotlinx.coroutines.launch
import org.netcheck.app.core.AppInfo
import org.netcheck.app.core.Graph
import org.netcheck.app.core.Risk
import org.netcheck.app.ui.AppIcon
import org.netcheck.app.ui.BlockButton
import org.netcheck.app.ui.Btn
import org.netcheck.app.ui.Empty
import org.netcheck.app.ui.Icons
import org.netcheck.app.ui.Line
import org.netcheck.app.ui.NetButton
import org.netcheck.app.ui.Section
import org.netcheck.app.ui.TopBar
import org.netcheck.app.ui.theme.Net

@Composable
fun RiskyScreen(nav: NavController, onMenu: () -> Unit) {
    val apps by Graph.store.apps.collectAsStateWithLifecycle(null)
    val scope = (LocalActivity.current as ComponentActivity).lifecycleScope
    var showKept by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(Net.c.bg).navigationBarsPadding()) {
        TopBar("High risk apps", true, { nav.popBackStack() })
        apps?.let { all ->
            val (system, own) = all.filter { it.risk == Risk.HIGH && !it.kept }.partition { it.system }
            val kept = all.filter { it.kept }
            val count = system.size + own.size
            LazyColumn {
                item {
                    if (count == 0) Empty("No high risk apps", "Apps appear here when Netcheck finds a serious warning.")
                    else Column(Modifier.padding(16.dp), Arrangement.spacedBy(4.dp)) {
                        Text(if (count == 1) "1 app needs a decision" else "$count apps need a decision", color = Net.c.text, style = Net.title)
                        Text("Android asks you to confirm before it removes an app.", color = Net.c.mute, style = Net.small)
                    }
                }
                items(own, key = { it.pkg }) { RiskyApp(it) }
                if (system.isNotEmpty()) item { Section("Built into the phone") }
                items(system, key = { it.pkg }) { RiskyApp(it) }
                if (kept.isNotEmpty()) item {
                    Line(
                        "Kept apps",
                        Modifier.clickable { showKept = !showKept }
                            .semantics { stateDescription = if (showKept) "Expanded" else "Collapsed" },
                        sub = if (kept.size == 1) "1 app" else "${kept.size} apps",
                        right = { Icon(Icons.Chevron, null, Modifier.rotate(if (showKept) 90f else 0f), Net.c.mute) },
                    )
                }
                if (showKept) items(kept, key = { it.pkg }) { app ->
                    Line(app.name, left = { AppIcon(app.pkg, app.name) }, right = {
                        NetButton("Undo", describe = "Stop keeping ${app.name}") { scope.launch { Graph.store.setKept(app.pkg, false) } }
                    })
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RiskyApp(app: AppInfo) {
    val activity = LocalActivity.current as ComponentActivity
    HorizontalDivider(color = Net.c.line)
    Column(Modifier.fillMaxWidth().padding(16.dp), Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            AppIcon(app.pkg, app.name, flagged = true)
            Column(Modifier.weight(1f)) {
                Text(app.name, color = Net.c.text, style = Net.body)
                Text("Risk score ${app.score} of 100", color = Net.c.mute, style = Net.small)
                if (app.system) Text("Cannot be removed", color = Net.c.mute, style = Net.small)
            }
        }
        // No line limit: spyware details contain a safety warning that must be readable in full.
        app.reasons.forEach {
            Column {
                Text(it.title, color = Net.c.high, style = Net.small)
                Text(it.detail, color = Net.c.mute, style = Net.small)
            }
        }
        FlowRow(
            Modifier.padding(top = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val remove = if (app.system) "Turn off" else "Uninstall"
            NetButton(remove, kind = if (app.system) Btn.OUTLINE else Btn.DANGER, describe = "$remove ${app.name}") {
                Graph.scanner.uninstall(activity, app.pkg)
            }
            BlockButton(app.name, app.blocked) { activity.lifecycleScope.launch { Graph.store.setAppBlocked(app.pkg, it) } }
            NetButton("Keep", describe = "Keep ${app.name}") { activity.lifecycleScope.launch { Graph.store.setKept(app.pkg, true) } }
        }
    }
}
