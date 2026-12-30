package org.netcheck.app.ui.screens

import android.net.InetAddresses
import android.util.Patterns
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavController
import java.text.Collator
import java.util.Locale
import kotlinx.coroutines.launch
import org.netcheck.app.core.Graph
import org.netcheck.app.core.Rule
import org.netcheck.app.core.RuleKind
import org.netcheck.app.ui.AppIcon
import org.netcheck.app.ui.Btn
import org.netcheck.app.ui.Chips
import org.netcheck.app.ui.IconAction
import org.netcheck.app.ui.Icons
import org.netcheck.app.ui.Line
import org.netcheck.app.ui.NetButton
import org.netcheck.app.ui.Route
import org.netcheck.app.ui.SearchField
import org.netcheck.app.ui.Section
import org.netcheck.app.ui.SwitchLine
import org.netcheck.app.ui.Tile
import org.netcheck.app.ui.TopBar
import org.netcheck.app.ui.theme.Net

@Composable
fun BlockingScreen(nav: NavController, onMenu: () -> Unit) {
    val scope = (LocalActivity.current as ComponentActivity).lifecycleScope
    val prefs by Graph.settings.state.collectAsStateWithLifecycle()
    val running by Graph.engine.running.collectAsStateWithLifecycle()
    val totals by Graph.store.totals.collectAsStateWithLifecycle(null)
    val apps by Graph.store.apps.collectAsStateWithLifecycle(null)
    val allRules by Graph.store.rules.collectAsStateWithLifecycle(emptyList())
    val rules = allRules.filter { it.kind == RuleKind.APP || it.kind == RuleKind.COUNTRY || it.kind == RuleKind.SERVER }
    val answers = allRules.filter { it.kind == RuleKind.ALLOW }
    var adding by rememberSaveable { mutableStateOf(false) }
    if (adding) {
        AddRule(rules, { adding = false }) { kind, value, label ->
            adding = false
            scope.launch { Graph.store.addRule(kind, value, label) }
        }
        return
    }
    Column(Modifier.fillMaxSize().background(Net.c.bg).navigationBarsPadding()) {
        TopBar("Blocking", true, { nav.popBackStack() })
        LazyColumn {
            item {
                SwitchLine(
                    if (prefs.blockingOn) "Blocking is on" else "Blocking is off", prefs.blockingOn,
                    if (!running) "Works only while Netcheck is watching"
                    else if (prefs.watchOnly.isNotEmpty()) "Works only for the apps you chose to watch"
                    else totals?.let { if (it.blocked == 1) "1 connection stopped today" else "${it.blocked} connections stopped today" },
                    { Icon(Icons.Shield, null, tint = Net.c.accent) },
                ) { on -> Graph.settings.update { it.copy(blockingOn = on) } }
                MoreLine("Blocked servers", "See what was stopped, and undo it") { nav.navigate(Route.BLOCKED) }
                Section("Automatic rules")
                SwitchLine("Known malware servers", prefs.blockMalware, "Lists update every day") { on ->
                    Graph.settings.update { it.copy(blockMalware = on) }
                }
                MoreLine("Ads and trackers", adState(prefs.adBlocking, apps)) { nav.navigate(Route.ADS) }
                MoreLine("Smart engine", engineState(prefs)) { nav.navigate(Route.ENGINE) }
                SwitchLine("Suspicious downloads", prefs.blockDownloads, "Stops them, then asks you") { on ->
                    Graph.settings.update { it.copy(blockDownloads = on) }
                }
                SwitchLine("New apps from outside a store", prefs.holdSideloaded, "Blocked until you allow them") { on ->
                    Graph.settings.update { it.copy(holdSideloaded = on) }
                }
                SwitchLine("All new apps", prefs.blockNewApps, "Blocked until you allow them") { on ->
                    Graph.settings.update { it.copy(blockNewApps = on) }
                }
                SwitchLine("Unencrypted connections", prefs.blockUnencrypted, "May break older apps") { on ->
                    Graph.settings.update { it.copy(blockUnencrypted = on) }
                }
                Section("Your rules", "Add rule") { adding = true }
                if (rules.isEmpty()) Text(
                    "No rules yet. Add one to block an app, a country or a server.",
                    Modifier.padding(16.dp, 8.dp), Net.c.mute, style = Net.small,
                )
            }
            items(rules, key = { it.id }) { rule ->
                RuleLine(
                    rule, rule.label,
                    when (rule.kind) {
                        RuleKind.APP -> "App, all internet"
                        RuleKind.COUNTRY -> "Country, every app"
                        else -> "Server, every app"
                    },
                    { if (rule.kind == RuleKind.APP) AppIcon(rule.value, rule.label) else Tile(rule.value.take(2)) },
                )
            }
            if (answers.isNotEmpty()) item { Section("Servers you decided about") }
            items(answers, key = { it.id }) { rule ->
                val (pkg, server) = rule.value.split('|', limit = 2)
                RuleLine(
                    rule, server, if (rule.enabled) "Allowed for ${rule.label}" else "Blocked for ${rule.label}",
                    { AppIcon(pkg, rule.label) },
                )
            }
        }
    }
}
/** A switch with a delete button. The switch is on while the rule applies, and for an answer while the server is allowed. */
@Composable
private fun RuleLine(rule: Rule, title: String, sub: String, left: @Composable () -> Unit) {
    val scope = (LocalActivity.current as ComponentActivity).lifecycleScope
    Box {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                SwitchLine(title, rule.enabled, sub, left) { on -> scope.launch { Graph.store.setRuleEnabled(rule.id, on) } }
            }
            IconAction(Icons.Trash, "Delete rule for $title") { scope.launch { Graph.store.deleteRule(rule.id) } }
        }
        HorizontalDivider(Modifier.align(Alignment.BottomCenter), color = Net.c.line)
    }
}

@Composable
private fun AddRule(rules: List<Rule>, onBack: () -> Unit, onAdd: (RuleKind, String, String) -> Unit) {
    BackHandler(onBack = onBack)
    val own = LocalContext.current.packageName
    val apps by Graph.store.apps.collectAsStateWithLifecycle(emptyList())
    var kind by rememberSaveable { mutableStateOf(RuleKind.APP) }
    var query by rememberSaveable { mutableStateOf("") }
    val text = query.trim()
    val taken = rules.filter { it.kind == kind }.map { it.value }
    Column(Modifier.fillMaxSize().background(Net.c.bg).navigationBarsPadding().imePadding()) {
        TopBar("Add rule", true, onBack)
        Chips(listOf(RuleKind.APP to "App", RuleKind.COUNTRY to "Country", RuleKind.SERVER to "Server"), kind) {
            kind = it
            query = ""
        }
        SearchField(
            query,
            when (kind) {
                RuleKind.APP -> "Search apps"
                RuleKind.COUNTRY -> "Search countries"
                else -> "Server name or IP address"
            },
        ) { query = it }
        when (kind) {
            RuleKind.APP -> LazyColumn {
                items(apps.filter { it.pkg != own && it.pkg !in taken && it.name.contains(text, true) }, key = { it.pkg }) { app ->
                    Line(app.name, onClick = { onAdd(RuleKind.APP, app.pkg, app.name) }, left = { AppIcon(app.pkg, app.name) })
                }
            }
            RuleKind.COUNTRY -> {
                val countries = remember {
                    Locale.getISOCountries().map { it to Graph.lists.countryName(it) }
                        .sortedWith(compareBy(Collator.getInstance()) { it.second })
                }
                LazyColumn {
                    items(countries.filter { it.first !in taken && it.second.contains(text, true) }, key = { it.first }) { (code, name) ->
                        Line(name, onClick = { onAdd(RuleKind.COUNTRY, code, name) }, left = { Tile(code) })
                    }
                }
            }
            else -> Column(Modifier.padding(16.dp)) {
                // Rules match the short form that the engine reports, such as 2001:db8::1.
                val server = if (InetAddresses.isNumericAddress(text)) InetAddresses.parseNumericAddress(text).hostAddress.orEmpty()
                else text.lowercase(Locale.ROOT)
                val valid = InetAddresses.isNumericAddress(server) || Patterns.DOMAIN_NAME.matcher(server).matches()
                Text(
                    when {
                        server in taken -> "This server already has a rule."
                        text.isNotEmpty() && !valid -> "Enter only a name such as example.com, or an IP address."
                        else -> "The rule blocks this server for every app."
                    },
                    Modifier.padding(bottom = 16.dp), Net.c.mute, style = Net.small,
                )
                NetButton("Add rule", kind = Btn.PRIMARY, enabled = valid && server !in taken) { onAdd(RuleKind.SERVER, server, server) }
            }
        }
    }
}
