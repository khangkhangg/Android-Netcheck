package org.netcheck.app.ui.screens

import android.net.Uri
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import org.netcheck.app.core.Alert
import org.netcheck.app.core.Graph
import org.netcheck.app.core.RiskReason
import org.netcheck.app.core.Severity
import org.netcheck.app.ui.Chips
import org.netcheck.app.ui.Empty
import org.netcheck.app.ui.Icons
import org.netcheck.app.ui.Line
import org.netcheck.app.ui.Route
import org.netcheck.app.ui.Section
import org.netcheck.app.ui.TopBar
import org.netcheck.app.ui.theme.Net

@Composable
fun AlertsScreen(nav: NavController, onMenu: () -> Unit) {
    val alerts by Graph.store.alerts.collectAsStateWithLifecycle(null)
    var severity by rememberSaveable { mutableStateOf<Severity?>(null) }
    val days = remember(alerts, severity) {
        alerts?.filter { severity == null || it.severity == severity }?.groupBy {
            DateUtils.getRelativeTimeSpanString(it.time, System.currentTimeMillis(), DateUtils.DAY_IN_MILLIS).toString()
        }
    }
    Column(Modifier.fillMaxSize().background(Net.c.bg).navigationBarsPadding()) {
        TopBar("Alerts", true, { nav.popBackStack() })
        LazyColumn {
            item {
                Chips(
                    listOf<Pair<Severity?, String>>(null to "All", Severity.HIGH to "High risk", Severity.WATCH to "Watch"),
                    severity,
                ) { severity = it }
            }
            days?.forEach { (day, list) ->
                item(day) { Section(day) }
                items(list, key = { it.id }) { AlertLine(it, nav) }
            }
            if (days?.isEmpty() == true) item {
                if (severity == null) Empty("No alerts yet", "Alerts appear here when an app does something risky.")
                else Empty("No alerts of this kind", "Choose All to show every alert.")
            }
        }
    }
}

@Composable
private fun AlertLine(alert: Alert, nav: NavController) {
    val route = when {
        alert.connId != null -> "${Route.CONNECTION}/${alert.connId}"
        alert.pkg != null -> "${Route.APP}/${Uri.encode(alert.pkg)}"
        else -> null
    }
    val high = alert.severity == Severity.HIGH
    Line(
        alert.title,
        sub = alert.detail,
        onClick = route?.let { { nav.navigate(it) } },
        left = { Icon(alertIcon(alert.kind), if (high) "High risk" else "Watch", tint = if (high) Net.c.high else Net.c.watch) },
        right = { Text(time(LocalContext.current, alert.time), color = Net.c.mute, style = Net.small) },
    )
}

private fun alertIcon(kind: RiskReason.Kind) = when (kind) {
    RiskReason.Kind.UNENCRYPTED -> Icons.Unlocked
    RiskReason.Kind.COUNTRY -> Icons.Globe
    RiskReason.Kind.SPYWARE, RiskReason.Kind.MALWARE -> Icons.Shield
    RiskReason.Kind.TRACKER, RiskReason.Kind.ADWARE -> Icons.Eye
    RiskReason.Kind.SIDELOADED, RiskReason.Kind.HIDDEN -> Icons.Grid
    else -> Icons.Alert
}
