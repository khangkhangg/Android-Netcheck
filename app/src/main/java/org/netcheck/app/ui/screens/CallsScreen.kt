package org.netcheck.app.ui.screens

import android.content.Context
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import android.text.format.DateUtils
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavController
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.netcheck.app.calls.callChannels
import org.netcheck.app.core.CallAction
import org.netcheck.app.core.CallRecord
import org.netcheck.app.core.Graph
import org.netcheck.app.core.Rule
import org.netcheck.app.core.RuleKind
import org.netcheck.app.core.SpamInfo
import org.netcheck.app.ui.Btn
import org.netcheck.app.ui.Chips
import org.netcheck.app.ui.Empty
import org.netcheck.app.ui.Icons
import org.netcheck.app.ui.Line
import org.netcheck.app.ui.NetButton
import org.netcheck.app.ui.Route
import org.netcheck.app.ui.Section
import org.netcheck.app.ui.Tile
import org.netcheck.app.ui.TopBar
import org.netcheck.app.ui.theme.Net

private enum class CallFilter { ALL, SPAM, BLOCKED, ABROAD }

@Composable
fun CallsScreen(nav: NavController, onMenu: () -> Unit) {
    val context = LocalContext.current
    val history by Graph.calls.history.collectAsStateWithLifecycle(null)
    val rules by Graph.store.rules.collectAsStateWithLifecycle(emptyList())
    val prefs by Graph.settings.state.collectAsStateWithLifecycle()
    var hasRole by remember { mutableStateOf(Graph.calls.hasRole(context)) }
    LifecycleResumeEffect(Unit) {
        hasRole = Graph.calls.hasRole(context)
        onPauseOrDispose { }
    }
    var filter by rememberSaveable { mutableStateOf(CallFilter.ALL) }
    var openId by rememberSaveable { mutableStateOf<Long?>(null) }
    val home = prefs.homeCountry ?: remember { phoneCountry(context) }
    val days = remember(history, filter, home) {
        history?.filter {
            when (filter) {
                CallFilter.ALL -> true
                CallFilter.SPAM -> it.action == CallAction.SPAM
                CallFilter.BLOCKED -> it.action == CallAction.BLOCKED
                CallFilter.ABROAD -> it.country != "??" && it.country != home
            }
        }?.groupBy {
            DateUtils.getRelativeTimeSpanString(it.time, System.currentTimeMillis(), DateUtils.DAY_IN_MILLIS).toString()
        }
    }
    Column(Modifier.fillMaxSize().background(Net.c.bg).navigationBarsPadding()) {
        TopBar("Calls", true, { nav.popBackStack() })
        LazyColumn {
            if (!hasRole) item { RolePrompt { hasRole = Graph.calls.hasRole(context) } }
            if (hasRole || history?.isNotEmpty() == true) {
                item {
                    Chips(
                        listOf(
                            CallFilter.ALL to "All", CallFilter.SPAM to "Spam",
                            CallFilter.BLOCKED to "Blocked", CallFilter.ABROAD to "Abroad",
                        ),
                        filter,
                    ) { filter = it }
                }
                item {
                    val countries = rules.count { it.kind == RuleKind.CALL_COUNTRY && it.enabled }
                    Line(
                        "Call blocking",
                        sub = if (!prefs.callBlocking) "Off" else listOfNotNull(
                            if (countries == 1) "1 country" else "$countries countries",
                            "known spam numbers".takeIf { prefs.blockSpamCalls },
                            "calls from abroad".takeIf { prefs.blockForeignCalls },
                        ).joinToString(", "),
                        onClick = { nav.navigate(Route.CALL_RULES) },
                        left = { Icon(Icons.Shield, null, tint = Net.c.accent) },
                        right = { Icon(Icons.Chevron, null, tint = Net.c.mute) },
                    )
                }
                days?.forEach { (day, calls) ->
                    item(day) { Section(day) }
                    items(calls, key = { it.id }) { call ->
                        CallLine(call, home, openId == call.id, rules, call.number in prefs.notSpam, history.orEmpty(), minOf(prefs.keepDays, 7)) {
                            openId = if (openId == call.id) null else call.id
                        }
                    }
                }
                if (days?.isEmpty() == true) item {
                    if (filter == CallFilter.ALL) Empty("No calls yet", "Only calls checked since you turned this on appear here.")
                    else Empty("No calls of this kind", "Choose All to show every checked call.")
                }
            }
        }
    }
}

@Composable
private fun RolePrompt(onResult: () -> Unit) {
    val context = LocalContext.current
    var refused by rememberSaveable { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        refused = !Graph.calls.hasRole(context)
        onResult()
    }
    Empty(
        "Check who is calling",
        "Netcheck can show the country of a caller and warn about known spam numbers. " +
            "Android must first make it your caller ID and spam app.",
        "Turn on",
    ) { request.launch(Graph.calls.requestRole(context)) }
    // Android stops asking after repeated refusals, so the button alone could do nothing.
    if (refused) Text(
        "Android did not turn this on. You can do it in the phone's Settings, under Default apps, Caller ID and spam app.",
        Modifier.padding(16.dp), Net.c.watch, style = Net.small,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CallLine(
    call: CallRecord, home: String, open: Boolean, rules: List<Rule>, notSpam: Boolean,
    history: List<CallRecord>, days: Int, onClick: () -> Unit,
) {
    val context = LocalContext.current
    val scope = (LocalActivity.current as ComponentActivity).lifecycleScope
    val number = remember(call.number, home) { PhoneNumberUtils.formatNumber(call.number, home) ?: call.number }
    val country = if (call.country == "??") "Country unknown" else Graph.lists.countryName(call.country)
    Line(
        number,
        // Numbers that could not be read are saved without a +, and no rule can match them.
        if (!call.number.startsWith("+")) Modifier
        else Modifier.clickable(onClick = onClick).semantics { stateDescription = if (open) "Expanded" else "Collapsed" },
        sub = listOf(country, call.place).filter { it.isNotBlank() }.distinct().joinToString(", "),
        meta = call.note, metaColor = Net.c.watch,
        divider = !open,
        left = { Tile(call.country, call.action == CallAction.SPAM) },
        right = {
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    when (call.action) {
                        CallAction.SPAM -> "Spam"
                        CallAction.BLOCKED -> "Blocked"
                        CallAction.ALLOWED -> "Allowed"
                    },
                    color = if (call.action == CallAction.ALLOWED) Net.c.mute else Net.c.high, style = Net.small,
                )
                Text(time(context, call.time), color = Net.c.mute, style = Net.small)
            }
        },
    )
    if (!open) return
    val spam by produceState<SpamInfo?>(null, call.number) {
        value = withContext(Dispatchers.IO) { Graph.lists.spam(call.number) }
    }
    val rule = rules.find { it.kind == RuleKind.NUMBER && it.value == call.number && it.enabled }
    val times = remember(history, call.number, days) {
        val start = System.currentTimeMillis() - days * DateUtils.DAY_IN_MILLIS
        history.count { it.number == call.number && it.time >= start }
    }
    val channels = remember(call.country) {
        val phone = context.getSystemService(TelephonyManager::class.java)
        callChannels(phone?.simCountryIso, phone?.networkCountryIso, call.country)
    }
    var reporting by rememberSaveable { mutableStateOf(false) }
    val block: () -> Unit = { scope.launch { Graph.calls.blockNumber(call.number) } }
    if (reporting) CallReportDialog(call, channels, block.takeIf { rule == null }) { reporting = false }
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp), Arrangement.spacedBy(12.dp)) {
        if (times > 1) Text(
            "Called $times times in the last ${if (days == 1) "day" else "$days days"}",
            color = Net.c.watch, style = Net.small,
        )
        spam?.let {
            val reports = when (it.reports) {
                0 -> "Listed by ${it.source}."
                1 -> "Reported 1 time, listed by ${it.source}."
                else -> "Reported ${it.reports} times, listed by ${it.source}."
            }
            Text(
                "$reports The number shown can be faked, so the real caller may be somewhere else.",
                color = Net.c.mute, style = Net.small,
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (rule != null) NetButton("Unblock number") { scope.launch { Graph.store.deleteRule(rule.id) } }
            else NetButton("Block number", kind = Btn.DANGER, onClick = block)
            if (!notSpam && (spam != null || call.action == CallAction.SPAM)) {
                NetButton("Not spam") { scope.launch { Graph.calls.markNotSpam(call.number) } }
            }
            if (channels.isNotEmpty()) NetButton("Report this number") { reporting = true }
        }
    }
    HorizontalDivider(color = Net.c.line)
}

internal fun phoneCountry(context: Context): String =
    context.getSystemService(TelephonyManager::class.java)
        .let { listOf(it?.simCountryIso, it?.networkCountryIso, Locale.getDefault().country) }
        .firstOrNull { !it.isNullOrEmpty() }.orEmpty().uppercase(Locale.ROOT)
