package org.netcheck.app.ui.screens

import android.content.ActivityNotFoundException
import android.content.Context
import android.net.Uri
import android.text.format.DateUtils
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavController
import com.google.i18n.phonenumbers.PhoneNumberUtil
import java.text.Collator
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.netcheck.app.calls.MAX_IMPORT_BYTES
import org.netcheck.app.calls.MAX_IMPORT_NUMBERS
import org.netcheck.app.calls.findNumbers
import org.netcheck.app.core.CallAction
import org.netcheck.app.core.Graph
import org.netcheck.app.core.RuleKind
import org.netcheck.app.ui.Btn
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

private class CallCountry(val code: String, val name: String, val calling: String)

private enum class CountryPick { BLOCK, HOME }

@Composable
fun CallRulesScreen(nav: NavController, onMenu: () -> Unit) {
    val context = LocalContext.current
    val scope = (LocalActivity.current as ComponentActivity).lifecycleScope
    val prefs by Graph.settings.state.collectAsStateWithLifecycle()
    val rules by Graph.store.rules.collectAsStateWithLifecycle(emptyList())
    val history by Graph.calls.history.collectAsStateWithLifecycle(emptyList())
    val countries by produceState(emptyList<CallCountry>()) { value = withContext(Dispatchers.Default) { callCountries() } }
    var pick by rememberSaveable { mutableStateOf<CountryPick?>(null) }
    val blocked = remember(rules) { rules.filter { it.kind == RuleKind.CALL_COUNTRY } }
    val numbers = remember(rules) { rules.filter { it.kind == RuleKind.NUMBER } }
    var importFile by rememberSaveable { mutableStateOf<Uri?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { importFile = it }

    importFile?.let { file ->
        val home = prefs.homeCountry ?: remember { phoneCountry(context) }
        ImportNumbers(file, home, { importFile = null }) { found ->
            importFile = null
            scope.launch {
                Graph.store.blockNumbers(found)
                Toast.makeText(context, "${counted(found.size, "number", "numbers")} blocked", Toast.LENGTH_SHORT).show()
            }
        }
        return
    }

    if (pick == CountryPick.BLOCK) {
        CountryPicker("Add country", countries.filter { c -> blocked.none { it.value == c.code } }, { pick = null }) { country ->
            pick = null
            if (country != null) scope.launch { Graph.store.addRule(RuleKind.CALL_COUNTRY, country.code, country.name) }
        }
        return
    }
    if (pick == CountryPick.HOME) {
        CountryPicker("Home country", countries, { pick = null }, "Use the country of my SIM card") { country ->
            pick = null
            Graph.settings.update { it.copy(homeCountry = country?.code) }
        }
        return
    }

    Column(Modifier.fillMaxSize().background(Net.c.bg).navigationBarsPadding()) {
        TopBar("Call blocking", true, { nav.popBackStack() })
        LazyColumn {
            item {
                // Older records are deleted, so the sentence must not claim more days than are kept.
                val days = minOf(prefs.keepDays, 7)
                val stopped = remember(history, days) {
                    val start = System.currentTimeMillis() - days * DateUtils.DAY_IN_MILLIS
                    history.count { it.action == CallAction.BLOCKED && it.time >= start }
                }
                SwitchLine(
                    if (prefs.callBlocking) "Call blocking is on" else "Call blocking is off", prefs.callBlocking,
                    (if (stopped == 1) "1 call" else "$stopped calls") + " stopped in the last " + if (days == 1) "day" else "$days days",
                    { Icon(Icons.Shield, null, tint = Net.c.accent) },
                ) { on -> Graph.settings.update { it.copy(callBlocking = on) } }
                if (!Graph.calls.hasRole(context)) Line(
                    "Netcheck cannot check calls yet", sub = "Turn it on from the Calls screen",
                    onClick = { nav.navigate(Route.CALLS) { popUpTo(Route.CALLS) { inclusive = true } } },
                    left = { Icon(Icons.Alert, null, tint = Net.c.watch) },
                    right = { Icon(Icons.Chevron, null, tint = Net.c.mute) },
                )
            }
            item {
                Section("Block these calls")
                SwitchLine("Known spam numbers", prefs.blockSpamCalls, "Numbers with 3 or more US complaints, and sales numbers in Spain and Slovakia. Other lists only warn.") { on ->
                    Graph.settings.update { it.copy(blockSpamCalls = on) }
                }
                SwitchLine("Calls from abroad", prefs.blockForeignCalls, "Every country except yours") { on ->
                    Graph.settings.update { it.copy(blockForeignCalls = on) }
                }
                Line(
                    "Home country",
                    sub = prefs.homeCountry?.let { Graph.lists.countryName(it) } ?: "The country of your SIM card",
                    onClick = { pick = CountryPick.HOME },
                    right = { Icon(Icons.Chevron, null, tint = Net.c.mute) },
                )
                Text(
                    "Saved contacts always ring. Calls that hide their number cannot be checked by any app of this kind.",
                    Modifier.padding(16.dp), Net.c.mute, style = Net.small,
                )
            }
            item {
                Section("When a call is blocked")
                BlockedChoice("Hang up without ringing", "Still shown in your call list", !prefs.silenceInstead) {
                    Graph.settings.update { it.copy(silenceInstead = false) }
                }
                BlockedChoice("Silence it", "The call comes in, but the phone does not ring", prefs.silenceInstead) {
                    Graph.settings.update { it.copy(silenceInstead = true) }
                }
            }
            item {
                Section("Blocked countries", "Add country") { pick = CountryPick.BLOCK }
                if (blocked.isEmpty()) Text("No blocked countries", Modifier.padding(16.dp, 8.dp), Net.c.mute, style = Net.small)
            }
            items(blocked, key = { it.id }) { rule ->
                Box {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) {
                            SwitchLine(
                                rule.label, rule.enabled, countries.find { it.code == rule.value }?.calling, { Tile(rule.value) },
                            ) { on -> scope.launch { Graph.store.setRuleEnabled(rule.id, on) } }
                        }
                        IconAction(Icons.Trash, "Remove ${rule.label}") { scope.launch { Graph.store.deleteRule(rule.id) } }
                    }
                    HorizontalDivider(Modifier.align(Alignment.BottomCenter), color = Net.c.line)
                }
            }
            item {
                Section("Blocked numbers")
                Line(
                    "Import numbers", sub = "From a text or CSV file",
                    onClick = {
                        try {
                            // Phones with a spreadsheet app often list CSV files as Excel files.
                            picker.launch(arrayOf("text/*", "application/csv", "application/vnd.ms-excel"))
                        } catch (_: ActivityNotFoundException) {
                            Toast.makeText(context, "This phone has no file picker.", Toast.LENGTH_LONG).show()
                        }
                    },
                    right = { Icon(Icons.Chevron, null, tint = Net.c.mute) },
                )
                if (numbers.isEmpty()) Text("No blocked numbers", Modifier.padding(16.dp, 8.dp), Net.c.mute, style = Net.small)
            }
            items(numbers, key = { it.id }) { rule ->
                Line(rule.value, sub = rule.label.takeIf { it.isNotBlank() && it != rule.value }, right = {
                    NetButton("Unblock", describe = "Unblock ${rule.value}") { scope.launch { Graph.store.deleteRule(rule.id) } }
                })
            }
        }
    }
}

@Composable
private fun BlockedChoice(title: String, sub: String, selected: Boolean, onSelect: () -> Unit) {
    Line(
        title, Modifier.selectable(selected, role = Role.RadioButton, onClick = onSelect), sub,
        right = { RadioButton(selected, null) },
    )
}

/** [error] is null when the file could be read. [skipped] numbers are already blocked or marked as not spam. */
private class ImportPreview(val numbers: List<String>, val skipped: Int, val unread: Int, val error: String? = null)

@Composable
private fun ImportNumbers(file: Uri, home: String, onBack: () -> Unit, onConfirm: (List<String>) -> Unit) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val preview by produceState<ImportPreview?>(null, file) {
        value = withContext(Dispatchers.IO) { loadImport(context, file, home) }
    }
    Column(Modifier.fillMaxSize().background(Net.c.bg).navigationBarsPadding()) {
        TopBar("Import numbers", true, onBack)
        val p = preview
        if (p == null) {
            Text("Reading the file", Modifier.padding(16.dp), Net.c.mute, style = Net.small)
            return@Column
        }
        if (p.error != null) {
            Text(p.error, Modifier.padding(16.dp), Net.c.watch, style = Net.body)
            return@Column
        }
        LazyColumn {
            item {
                Column(Modifier.padding(16.dp), Arrangement.spacedBy(8.dp)) {
                    Text("${counted(p.numbers.size, "new number", "new numbers")} found", color = Net.c.text, style = Net.title)
                    val place = if (home.isEmpty()) "Numbers without a country code are left out."
                    else "Numbers without a country code are read as numbers in ${Graph.lists.countryName(home)}."
                    Text(place, color = Net.c.mute, style = Net.small)
                    if (p.skipped > 0) Text(
                        "${counted(p.skipped, "number", "numbers")} left out, already blocked or marked as not spam",
                        color = Net.c.mute, style = Net.small,
                    )
                    if (p.unread > 0) Text(
                        "${counted(p.unread, "line", "lines")} without a valid number", color = Net.c.mute, style = Net.small,
                    )
                    if (p.numbers.isNotEmpty()) NetButton("Block these numbers", kind = Btn.DANGER) { onConfirm(p.numbers) }
                }
                if (p.numbers.isNotEmpty()) HorizontalDivider(color = Net.c.line)
            }
            items(p.numbers, key = { it }) { Line(it) }
        }
    }
}

private suspend fun loadImport(context: Context, file: Uri, home: String): ImportPreview {
    fun failed(error: String) = ImportPreview(emptyList(), 0, 0, error)
    val bytes = ByteArray(MAX_IMPORT_BYTES + 1)
    var size = 0
    try {
        val input = context.contentResolver.openInputStream(file) ?: return failed("The file could not be read.")
        input.use {
            while (size < bytes.size) {
                val n = it.read(bytes, size, bytes.size - size)
                if (n < 0) break
                size += n
            }
        }
    } catch (e: Exception) { // other apps provide the file and can throw anything
        Log.w("CallRulesScreen", "Import failed", e)
        return failed("The file could not be read.")
    }
    if (size > MAX_IMPORT_BYTES) return failed("The file is larger than 2 MB. Split it into smaller files.")
    val job = currentCoroutineContext()
    val found = findNumbers(String(bytes, 0, size).lineSequence().onEach { job.ensureActive() }, home)
    if (found.numbers.size > MAX_IMPORT_NUMBERS) return failed("The file has more than 5,000 numbers. Split it into smaller files.")
    val known = Graph.store.rules.first().filter { it.kind == RuleKind.NUMBER }.map { it.value } + Graph.settings.state.value.notSpam
    val new = found.numbers - known.toSet()
    return ImportPreview(new.toList(), found.numbers.size - new.size, found.unread)
}

/** [onPick] gets null for the [automatic] row. */
@Composable
private fun CountryPicker(
    title: String, countries: List<CallCountry>, onBack: () -> Unit, automatic: String? = null, onPick: (CallCountry?) -> Unit,
) {
    BackHandler(onBack = onBack)
    var query by rememberSaveable { mutableStateOf("") }
    val text = query.trim()
    val shown = countries.filter { it.name.contains(text, true) || it.calling.substringBefore(',').contains(text) }
    Column(Modifier.fillMaxSize().background(Net.c.bg).navigationBarsPadding().imePadding()) {
        TopBar(title, true, onBack)
        SearchField(query, "Search country or code") { query = it }
        LazyColumn {
            if (automatic != null && text.isEmpty()) item { Line(automatic, onClick = { onPick(null) }) }
            items(shown, key = { it.code }) { country ->
                Line(country.name, sub = country.calling, onClick = { onPick(country) }, left = { Tile(country.code) })
            }
            if (shown.isEmpty() && countries.isNotEmpty()) item {
                Text("No country matches", Modifier.padding(16.dp), Net.c.mute, style = Net.small)
            }
        }
    }
}

private fun callCountries(): List<CallCountry> {
    val util = PhoneNumberUtil.getInstance()
    fun name(code: String) = Locale.Builder().setRegion(code).build().displayCountry
    return util.supportedCallingCodes.flatMap { calling ->
        // "001" stands for services without a country, such as satellite phones.
        val regions = util.getRegionCodesForCountryCode(calling).filter { it != "001" }
        regions.map { region ->
            val others = regions - region
            CallCountry(region, name(region), "+$calling" + when (others.size) {
                0 -> ""
                1 -> ", shared with ${name(others[0])}"
                else -> ", shared with ${others.size} other countries or territories"
            })
        }
    }.sortedWith(compareBy(Collator.getInstance()) { it.name })
}
