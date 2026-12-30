package org.netcheck.app.ui.screens

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavController
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.launch
import org.netcheck.app.core.Graph
import org.netcheck.app.core.Prefs
import org.netcheck.app.core.RuleKind
import org.netcheck.app.core.answerKey
import org.netcheck.app.data.LEARN_MS
import org.netcheck.app.data.engineLearns
import org.netcheck.app.ui.AppIcon
import org.netcheck.app.ui.Chips
import org.netcheck.app.ui.Empty
import org.netcheck.app.ui.Section
import org.netcheck.app.ui.SwitchLine
import org.netcheck.app.ui.TopBar
import org.netcheck.app.ui.theme.Net

internal fun engineState(prefs: Prefs) = when {
    !prefs.smartEngine -> "Off"
    prefs.engineSince == 0L -> "Starts when Netcheck is watching"
    engineLearns(prefs.engineSince, System.currentTimeMillis()) ->
        "Only records until ${DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(prefs.engineSince + LEARN_MS))}"
    else -> "Asks about suspicious servers"
}

@Composable
fun EngineScreen(nav: NavController) {
    val scope = (LocalActivity.current as ComponentActivity).lifecycleScope
    val prefs by Graph.settings.state.collectAsStateWithLifecycle()
    val guesses by Graph.store.guesses.collectAsStateWithLifecycle(null)
    val rules by Graph.store.rules.collectAsStateWithLifecycle(emptyList())
    val answers = rules.filter { it.kind == RuleKind.ALLOW }.associate { it.value to it.enabled }
    Column(Modifier.fillMaxSize().background(Net.c.bg).navigationBarsPadding()) {
        TopBar("Smart engine", true, { nav.popBackStack() })
        LazyColumn {
            item {
                SwitchLine("Smart engine", prefs.smartEngine, engineState(prefs)) { on ->
                    Graph.settings.update { it.copy(smartEngine = on) }
                }
                Text(
                    "Servers on the ad and threat lists are blocked at once. The engine looks for bad servers that " +
                        "are on no list. It adds up warning signs, then asks you, at most 3 times a day. It never " +
                        "blocks on its own, and your answer always counts.",
                    Modifier.padding(16.dp, 8.dp), Net.c.mute, style = Net.small,
                )
                Section("Suspicious servers")
            }
            if (guesses?.isEmpty() == true) item {
                Empty("No suspicious servers", "Servers appear here when an app shows several warning signs.")
            }
            items(guesses.orEmpty(), key = { "${it.pkg} ${it.server}" }) { guess ->
                Row(Modifier.padding(16.dp, 8.dp), Arrangement.spacedBy(12.dp)) {
                    AppIcon(guess.pkg, guess.app)
                    // Not a Line, because that cuts the text after 2 lines.
                    Column {
                        Text(guess.server, color = Net.c.text, style = Net.body)
                        Text("${guess.app}, ${guess.points} of 100 points", color = Net.c.mute, style = Net.small)
                        Text(guess.why, color = Net.c.mute, style = Net.small)
                    }
                }
                Chips(listOf(true to "Allow", false to "Block"), answers[answerKey(guess.pkg, guess.server)]) { allow ->
                    scope.launch { Graph.store.setAnswer(guess.pkg, guess.server, allow) }
                }
                HorizontalDivider(Modifier.padding(top = 4.dp), color = Net.c.line)
            }
        }
    }
}
