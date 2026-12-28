package org.netcheck.app.ui.screens

import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavController
import java.text.NumberFormat
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import org.netcheck.app.core.AppInfo
import org.netcheck.app.core.Bucket
import org.netcheck.app.core.CountryUse
import org.netcheck.app.core.Graph
import org.netcheck.app.core.Risk
import org.netcheck.app.core.Totals
import org.netcheck.app.ui.AppIcon
import org.netcheck.app.engine.Debug
import org.netcheck.app.ui.BlockButton
import org.netcheck.app.ui.Btn
import org.netcheck.app.ui.Empty
import org.netcheck.app.ui.Icons
import org.netcheck.app.ui.Line
import org.netcheck.app.ui.NetButton
import org.netcheck.app.ui.Route
import org.netcheck.app.ui.Section
import org.netcheck.app.ui.theme.Net
import org.netcheck.app.vpn.Vpn
import org.netcheck.app.vpn.VpnState

@Composable
fun StatusScreen(nav: NavController, onStart: () -> Unit) {
    val totals by Graph.store.totals.collectAsStateWithLifecycle(null)
    val countries by Graph.store.countries.collectAsStateWithLifecycle(emptyList())
    val apps by Graph.store.apps.collectAsStateWithLifecycle(emptyList())
    val alerts by Graph.store.alerts.collectAsStateWithLifecycle(emptyList())
    val running by Graph.engine.running.collectAsStateWithLifecycle()
    val prefs by Graph.settings.state.collectAsStateWithLifecycle()
    val vpn by Vpn.state.collectAsStateWithLifecycle()
    val vpnLink by Vpn.link.collectAsStateWithLifecycle()
    val debug by Debug.session.collectAsStateWithLifecycle()
    val locked by Graph.engine.locked.collectAsStateWithLifecycle()
    var explainLock by rememberSaveable { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        Graph.engine.checkLock()
        onPauseOrDispose {}
    }
    if (explainLock) VpnLockDialog { explainLock = false }
    val now = totals ?: return

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        if (now.connections > 0) Traffic(now, countries, running)
        else if (running) Empty("No connections yet", "Netcheck is watching. Open an app that uses the internet and its connections appear here.")
        else Empty("Netcheck is stopped", "Start it to list which apps contact which countries.", "Start", onStart)

        if (!running && locked) Line(
            "Your apps may have no internet", sub = "The VPN lock was on. Start Netcheck, or turn the lock off.",
            onClick = { explainLock = true },
        )
        // With the lock on, the apps that are not watched would lose their internet.
        if (running && !locked && prefs.watchOnly.isEmpty()) Line(
            "Turn on the VPN lock", sub = "Blocked apps can connect while Netcheck restarts or updates",
            onClick = { explainLock = true }, left = { Icon(Icons.Locked, null, tint = Net.c.watch) },
            right = { Icon(Icons.Chevron, null, tint = Net.c.mute) },
        )
        WebViewLine(onlyOld = true)
        debug?.let {
            Line(
                "Recording ${it.name}", sub = Debug.others(locked),
                right = { NetButton("Stop", kind = Btn.DANGER) { Debug.stop() } },
            )
        }

        if (prefs.vpn.isNotEmpty() && running) Line(
            "VPN ${prefs.vpn}", sub = vpnState(true, true, vpn), onClick = { nav.navigate(Route.VPN) },
            right = vpnLink?.takeIf { vpn == VpnState.CONNECTED }?.let { { VpnPlace(prefs.vpn, it) } },
        )

        val attention = remember(apps) {
            apps.filter { it.risk != Risk.NONE && !it.kept }
                .sortedWith(compareByDescending { it.score }).take(3)
        }
        if (attention.isNotEmpty() || alerts.isNotEmpty()) {
            Section(
                "Needs attention",
                if (alerts.isEmpty()) null else if (alerts.size == 1) "1 alert" else "All ${counted(alerts.size, "alert", "alerts")}",
            ) { nav.navigate(Route.ALERTS) }
        }
        attention.forEachIndexed { i, app -> AppLine(app, app.reasons.firstOrNull()?.title, nav, divider = i < attention.lastIndex) }

        val top = remember(countries) { countries.filter { it.bytes > 0 }.sortedByDescending { it.bytes }.take(3) }
        if (top.isNotEmpty()) {
            Section("Where your data went")
            val all = countries.sumOf { it.bytes }
            top.forEach { CountryBar(it, it.bytes.toFloat() / all) }
        }
    }
}

/** App row with its risk and a block button, shared by Status and Apps. */
@Composable
internal fun AppLine(app: AppInfo, sub: String?, nav: NavController, divider: Boolean = true) {
    val scope = LocalLifecycleOwner.current.lifecycleScope
    Line(
        app.name, sub = sub, risk = app.risk, divider = divider,
        onClick = { nav.navigate("${Route.APP}/${Uri.encode(app.pkg)}") },
        left = { AppIcon(app.pkg, app.name, app.risk == Risk.HIGH) },
        right = { BlockButton(app.name, app.blocked) { scope.launch { Graph.store.setAppBlocked(app.pkg, it) } } },
    )
}

@Composable
private fun Traffic(totals: Totals, countries: List<CountryUse>, running: Boolean) {
    val flagged = countries.filter { it.notFree && it.bytes > 0 }
    val share = flagged.sumOf { it.bytes }.toFloat() / countries.sumOf { it.bytes }.coerceAtLeast(1)
    val flaggedName = flagged.singleOrNull()?.name ?: "countries rated not free"

    Column(Modifier.padding(16.dp)) {
        if (largeText()) Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(16.dp), Alignment.CenterHorizontally) {
            Ring(totals.sent + totals.received, share, running)
            Counts(totals, Modifier.fillMaxWidth())
        } else Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(20.dp), Alignment.CenterVertically) {
            Ring(totals.sent + totals.received, share, running)
            Counts(totals, Modifier.weight(1f))
        }
        if (share > 0) {
            val percent = if (share < 0.01f) "Less than ${percent(0.01f)}" else percent(share)
            Text("$percent of data went to $flaggedName", Modifier.padding(top = 12.dp), Net.c.high, style = Net.small)
        }
        Chart(totals.buckets, flaggedName)
    }
    HorizontalDivider(color = Net.c.line)
}

private fun percent(share: Float) = NumberFormat.getPercentInstance().format(share)

@Composable
private fun Ring(total: Long, share: Float, running: Boolean) {
    val context = LocalContext.current
    val startedAt by Graph.engine.startedAt.collectAsStateWithLifecycle()
    val clock by remember {
        flow { while (true) { emit(System.currentTimeMillis()); delay(30_000) } }
    }.collectAsStateWithLifecycle(System.currentTimeMillis())
    val base = Net.c.accent
    val high = Net.c.high
    Box(Modifier.size(132.dp * LocalDensity.current.fontScale.coerceIn(1f, 2f)), Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = Stroke(8.dp.toPx())
            val inset = stroke.width / 2
            val area = Size(size.width - stroke.width, size.height - stroke.width)
            drawArc(base, 0f, 360f, false, Offset(inset, inset), area, style = stroke)
            drawArc(high, -90f, 360f * share, false, Offset(inset, inset), area, style = stroke)
        }
        Column(Modifier.padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(bytes(context, total), color = Net.c.text, style = Net.title)
            Text(if (running) "Watching" else "Stopped", color = if (running) Net.c.ok else Net.c.mute, style = Net.tiny)
            startedAt?.takeIf { running }?.let {
                Text(duration(context, clock - it), color = Net.c.mute, style = Net.tiny, textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
private fun Counts(totals: Totals, modifier: Modifier) {
    val context = LocalContext.current
    val number = NumberFormat.getIntegerInstance()
    Column(modifier, Arrangement.spacedBy(16.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
            Count("Sent", bytes(context, totals.sent), Modifier.weight(1f))
            Count("Received", bytes(context, totals.received), Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
            Count("Connections", number.format(totals.connections), Modifier.weight(1f))
            Count("Blocked", number.format(totals.blocked), Modifier.weight(1f))
        }
    }
}

@Composable
private fun Count(label: String, value: String, modifier: Modifier) {
    Column(modifier.semantics(mergeDescendants = true) {}) {
        Text(label, color = Net.c.mute, style = Net.tiny)
        Text(value, color = Net.c.text, style = Net.body)
    }
}

@Composable
private fun Chart(buckets: List<Bucket>, flaggedName: String) {
    val base = Net.c.accent
    val high = Net.c.high
    val flagged = buckets.count { it.mostlyFlagged }
    val label = "Traffic over the last 2 hours." +
        if (flagged > 0) " $flagged of ${buckets.size} bars are mostly traffic to $flaggedName." else ""
    Canvas(Modifier.padding(top = 12.dp).fillMaxWidth().height(48.dp).semantics { contentDescription = label }) {
        val max = buckets.maxOfOrNull { it.bytes }?.coerceAtLeast(1) ?: return@Canvas
        val step = size.width / buckets.size
        buckets.forEachIndexed { i, bucket ->
            if (bucket.bytes == 0L) return@forEachIndexed
            val height = (size.height * bucket.bytes / max).coerceAtLeast(2.dp.toPx())
            drawRect(if (bucket.mostlyFlagged) high else base, Offset(i * step, size.height - height), Size(step * 0.75f, height))
        }
    }
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), Arrangement.spacedBy(8.dp)) {
        Text("2 hours ago", color = Net.c.mute, style = Net.tiny)
        Text(if (flagged > 0) "Orange: mostly $flaggedName" else "", Modifier.weight(1f), Net.c.high, style = Net.tiny, textAlign = TextAlign.Center)
        Text("Now", color = Net.c.mute, style = Net.tiny)
    }
}

private val Bucket.mostlyFlagged get() = flaggedBytes * 2 > bytes

@Composable
private fun CountryBar(country: CountryUse, share: Float) {
    val shape = RoundedCornerShape(4.dp)
    val color: Color = if (country.notFree) Net.c.high else Net.c.accent
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).semantics(mergeDescendants = true) {},
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        Text(countryLabel(country.code), Modifier.weight(1.1f), Net.c.text, style = Net.small)
        Box(Modifier.weight(1.5f).height(8.dp).background(Net.c.tile, shape)) {
            Box(Modifier.fillMaxWidth(share).fillMaxHeight().background(color, shape))
        }
        Text(bytes(LocalContext.current, country.bytes), Modifier.weight(0.7f), Net.c.mute, style = Net.small, textAlign = TextAlign.End)
    }
}
