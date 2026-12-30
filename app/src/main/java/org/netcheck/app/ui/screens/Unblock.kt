package org.netcheck.app.ui.screens

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavController
import kotlinx.coroutines.launch
import org.netcheck.app.core.Conn
import org.netcheck.app.core.Graph
import org.netcheck.app.core.Rule
import org.netcheck.app.core.RuleKind
import org.netcheck.app.core.answerKey
import org.netcheck.app.data.AD
import org.netcheck.app.data.BAD_SERVER
import org.netcheck.app.ui.NetButton
import org.netcheck.app.ui.Route
import org.netcheck.app.ui.theme.Net

/** An answer for a server does not undo these, because they stop more than that server. */
internal fun canAllow(reason: String?) = reason != null &&
    listOf("App is blocked", "No app name", "Country is blocked", "Server is blocked").none(reason::startsWith)

/** The choices to undo the block of [conn]. */
@Composable
internal fun Unblock(nav: NavController, conn: Conn, rules: List<Rule>) {
    val scope = (LocalActivity.current as ComponentActivity).lifecycleScope
    val once by Graph.store.allowedOnce.collectAsStateWithLifecycle()
    val reason = conn.blockReason.orEmpty()
    val wide = Modifier.fillMaxWidth()
    fun allowed(pkg: String?) = answerKey(pkg, conn.server).let { key ->
        key in once || rules.any { it.kind == RuleKind.ALLOW && it.value == key && it.enabled }
    }
    // Traffic without an app has no app to allow it for.
    val app = conn.pkg.takeIf { conn.uid != -1 }
    val given = listOfNotNull(app?.let { it to conn.appName }, null to "every app").filter { (pkg) -> allowed(pkg) }
    Column(Modifier.padding(16.dp), Arrangement.spacedBy(8.dp)) {
        when {
            reason.startsWith("App is blocked") -> if (app != null) NetButton("Open ${conn.appName} to unblock it", wide) {
                nav.navigate("${Route.APP}/${Uri.encode(app)}")
            }
            reason.startsWith("Country is blocked") -> NetButton("Unblock ${countryLabel(conn.country)}", wide) {
                scope.launch { Graph.store.setCountryAllowed(conn.country, true) }
            }
            !canAllow(reason) -> Unit
            given.isNotEmpty() -> given.forEach { (pkg, name) ->
                Text("You allowed this server for $name.", color = Net.c.ok, style = Net.small)
                NetButton("Undo", wide) { scope.launch { Graph.store.setAnswer(pkg, conn.server, null) } }
            }
            else -> {
                Text(
                    if (reason.startsWith(BAD_SERVER)) "This server is on a threat list. Allow it only if you are sure."
                    else "Is something not working? Allow this server.",
                    color = if (reason.startsWith(BAD_SERVER)) Net.c.high else Net.c.mute, style = Net.small,
                )
                NetButton("Allow once, for 1 hour", wide) { scope.launch { Graph.store.allowOnce(app, conn.server) } }
                if (app != null) NetButton("Allow for ${conn.appName}", wide) {
                    scope.launch { Graph.store.setAnswer(app, conn.server, true) }
                }
                NetButton("Allow for every app", wide) { scope.launch { Graph.store.setAnswer(null, conn.server, true) } }
                if (app != null && conn.uid >= 0 && reason.startsWith(AD)) NetButton("Trust ${conn.appName} and show its ads", wide) {
                    scope.launch { Graph.store.setTrusted(app, true) }
                    nav.navigate("${Route.APP}/${Uri.encode(app)}")
                }
            }
        }
    }
    HorizontalDivider(color = Net.c.line)
}
