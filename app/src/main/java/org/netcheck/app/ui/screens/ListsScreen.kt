package org.netcheck.app.ui.screens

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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavController
import java.text.NumberFormat
import kotlinx.coroutines.launch
import org.netcheck.app.core.Graph
import org.netcheck.app.core.ListSource
import org.netcheck.app.ui.Btn
import org.netcheck.app.ui.NetButton
import org.netcheck.app.ui.Section
import org.netcheck.app.ui.SwitchLine
import org.netcheck.app.ui.TopBar
import org.netcheck.app.ui.theme.Net

@Composable
fun ListsScreen(nav: NavController, onMenu: () -> Unit) {
    val scope = (LocalActivity.current as ComponentActivity).lifecycleScope
    val sources by Graph.lists.sources.collectAsStateWithLifecycle()
    val updating by Graph.lists.updating.collectAsStateWithLifecycle()
    val prefs by Graph.settings.state.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().background(Net.c.bg).navigationBarsPadding()) {
        TopBar("Public lists", true, { nav.popBackStack() })
        LazyColumn {
            item {
                Column(Modifier.fillMaxWidth().padding(16.dp), Arrangement.spacedBy(16.dp)) {
                    Text(
                        "Lists update by themselves every day, and nothing about this phone is sent.",
                        color = Net.c.mute, style = Net.small,
                    )
                    if (updating) LinearProgressIndicator(Modifier.fillMaxWidth(), Net.c.accent, Net.c.tile)
                    NetButton(if (updating) "Updating" else "Update now", kind = Btn.PRIMARY, enabled = !updating) {
                        scope.launch { Graph.lists.updateNow() }
                    }
                }
                HorizontalDivider(color = Net.c.line)
                SwitchLine("Update on Wi-Fi only", prefs.updateOnWifiOnly) { on ->
                    Graph.settings.update { it.copy(updateOnWifiOnly = on) }
                }
                Section("Sources")
            }
            items(sources, key = { it.id }) { SourceLine(it) }
        }
    }
}

@Composable
private fun SourceLine(source: ListSource) {
    Column(Modifier.fillMaxWidth().padding(16.dp, 12.dp)) {
        Text(source.name, color = Net.c.text, style = Net.body)
        Text(source.purpose, color = Net.c.mute, style = Net.small)
        Text(
            if (source.updated == 0L) "Not downloaded yet"
            else "${NumberFormat.getInstance().format(source.entries)} entries. Last update: " + DateUtils.getRelativeDateTimeString(
                LocalContext.current, source.updated, DateUtils.DAY_IN_MILLIS, DateUtils.WEEK_IN_MILLIS, 0,
            ),
            color = Net.c.mute, style = Net.small,
        )
        Text("License ${source.license}", color = Net.c.mute, style = Net.small)
        source.error?.let { Text("The last update failed. $it", color = Net.c.watch, style = Net.small) }
    }
    HorizontalDivider(color = Net.c.line)
}
