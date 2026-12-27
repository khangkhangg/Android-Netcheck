package org.netcheck.app.ui.screens

import android.content.Intent
import android.text.format.DateUtils
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavController
import kotlinx.coroutines.launch
import org.netcheck.app.core.AppInfo
import org.netcheck.app.core.Graph
import org.netcheck.app.core.RiskReason
import org.netcheck.app.core.ScanCheck
import org.netcheck.app.core.ScanReport
import org.netcheck.app.ui.ApkActivity
import org.netcheck.app.ui.AppIcon
import org.netcheck.app.ui.Btn
import org.netcheck.app.ui.Icons
import org.netcheck.app.ui.Line
import org.netcheck.app.ui.NetButton
import org.netcheck.app.ui.Route
import org.netcheck.app.ui.Section
import org.netcheck.app.ui.TopBar
import org.netcheck.app.ui.theme.Net

private val Threats = setOf(RiskReason.Kind.SPYWARE, RiskReason.Kind.MALWARE)

@Composable
fun ScanScreen(nav: NavController, onMenu: () -> Unit) {
    val report by Graph.scanner.report.collectAsStateWithLifecycle()
    val apps by Graph.store.apps.collectAsStateWithLifecycle(emptyList())
    Column(Modifier.fillMaxSize().background(Net.c.bg).navigationBarsPadding()) {
        TopBar("Spyware scan", true, { nav.popBackStack() })
        LazyColumn {
            item { ScanSummary(report) }
            item {
                val context = LocalContext.current
                val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                    if (uri != null) context.startActivity(Intent(context, ApkActivity::class.java).setData(uri))
                }
                MoreLine("Check an app file", "Before you install an APK that you downloaded") {
                    pick.launch(arrayOf("application/vnd.android.package-archive"))
                }
            }
            report?.let { r ->
                if (!r.listsLoaded()) item {
                    Line(
                        "Spyware lists are still downloading", sub = "Open Public lists",
                        onClick = { nav.navigate(Route.LISTS) },
                        left = { Icon(Icons.Alert, null, tint = Net.c.watch) },
                        right = { Icon(Icons.Chevron, null, tint = Net.c.mute) },
                    )
                }
                if (r.found.isNotEmpty()) item { Section("Found") }
                items(r.found, key = { it.pkg }) { FoundApp(it) { nav.navigate(Route.RISKY) } }
                item { Section("What was checked") }
                items(r.checks, key = { it.title }) { check ->
                    CheckLine(check, check.matches.map { m -> apps.find { it.pkg == m }?.name ?: m })
                }
            }
            item {
                Text(
                    "A clean scan does not prove the phone is safe. New or custom spyware may not be on any public list.",
                    Modifier.padding(16.dp), Net.c.mute, style = Net.small,
                )
            }
        }
    }
}

/** The scanner leaves these checks out until their lists are downloaded. */
private fun ScanReport.listsLoaded() = checks.map { it.kind }.containsAll(Threats)

@Composable
private fun ScanSummary(report: ScanReport?) {
    val scanning by Graph.scanner.scanning.collectAsStateWithLifecycle()
    val scope = (LocalActivity.current as ComponentActivity).lifecycleScope
    val found = report?.found?.size ?: 0
    Column(Modifier.fillMaxWidth().padding(16.dp), Arrangement.spacedBy(16.dp)) {
        Column {
            Text(
                when {
                    report == null -> "Not scanned yet"
                    found == 1 -> "1 app matches a public list"
                    found > 1 -> "$found apps match a public list"
                    report.listsLoaded() -> "No known match"
                    else -> "Scan not complete"
                },
                color = if (found > 0) Net.c.high else Net.c.text, style = Net.title,
            )
            Text(
                if (report == null) "The scan compares your apps with public lists of spyware and malware."
                else "${report.appsChecked} apps checked. Last scan: " + DateUtils.getRelativeDateTimeString(
                    LocalContext.current, report.time, DateUtils.DAY_IN_MILLIS, DateUtils.WEEK_IN_MILLIS, 0,
                ),
                color = Net.c.mute, style = Net.small,
            )
        }
        if (scanning) LinearProgressIndicator(Modifier.fillMaxWidth(), Net.c.accent, Net.c.tile)
        NetButton(if (scanning) "Scanning" else "Scan now", kind = Btn.PRIMARY, enabled = !scanning) {
            scope.launch { Graph.scanner.scan() }
        }
    }
    HorizontalDivider(color = Net.c.line)
}

@Composable
private fun FoundApp(app: AppInfo, onReview: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(16.dp, 12.dp), Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            AppIcon(app.pkg, app.name, flagged = true)
            Column(Modifier.weight(1f)) {
                Text(app.name, color = Net.c.text, style = Net.body)
                app.reasons.filter { it.kind in Threats }.forEach { Text(it.title, color = Net.c.mute, style = Net.small) }
            }
        }
        // No line limit: the detail contains a safety warning that must be readable in full.
        app.reasons.filter { it.kind == RiskReason.Kind.SPYWARE }.forEach { Text(it.detail, color = Net.c.text, style = Net.small) }
        NetButton("Review", describe = "Review ${app.name}", onClick = onReview)
    }
    HorizontalDivider(color = Net.c.line)
}

@Composable
private fun CheckLine(check: ScanCheck, names: List<String>) {
    var open by rememberSaveable { mutableStateOf(false) }
    if (names.isEmpty()) {
        Line(check.title, sub = if (check.kind == RiskReason.Kind.SPYWARE || check.kind == RiskReason.Kind.MALWARE) "No known match" else "None found", left = { Icon(Icons.Check, null, tint = Net.c.ok) })
        return
    }
    Line(
        check.title,
        Modifier.clickable { open = !open }.semantics { stateDescription = if (open) "Expanded" else "Collapsed" },
        sub = "${names.size} found",
        left = { Icon(Icons.Alert, null, tint = if (check.kind in Threats) Net.c.high else Net.c.watch) },
        right = { Icon(Icons.Chevron, null, Modifier.rotate(if (open) 90f else 0f), Net.c.mute) },
    )
    if (open) names.forEach {
        Text(it, Modifier.fillMaxWidth().padding(start = 52.dp, end = 16.dp, top = 8.dp, bottom = 8.dp), Net.c.text, style = Net.small)
    }
}
