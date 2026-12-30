package org.netcheck.app.ui.screens

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavController
import kotlinx.coroutines.launch
import org.netcheck.app.core.BlockedServer
import org.netcheck.app.core.Graph
import org.netcheck.app.core.RuleKind
import org.netcheck.app.core.answerKey
import org.netcheck.app.data.AD
import org.netcheck.app.data.UNKNOWN_PKG
import org.netcheck.app.ui.AppIcon
import org.netcheck.app.ui.Chips
import org.netcheck.app.ui.Empty
import org.netcheck.app.ui.Line
import org.netcheck.app.ui.NetButton
import org.netcheck.app.ui.Route
import org.netcheck.app.ui.SearchField
import org.netcheck.app.ui.TopBar
import org.netcheck.app.ui.theme.Net

/** Everything that was stopped, with a button that allows the server for that app. */
@Composable
fun BlockedScreen(nav: NavController) {
    val context = LocalContext.current
    val scope = (LocalActivity.current as ComponentActivity).lifecycleScope
    val blocked by Graph.store.blocked.collectAsStateWithLifecycle(null)
    val rules by Graph.store.rules.collectAsStateWithLifecycle(emptyList())
    val once by Graph.store.allowedOnce.collectAsStateWithLifecycle()
    var ads by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    val allowed = once + rules.filter { it.kind == RuleKind.ALLOW && it.enabled }.map { it.value }
    val rows = blocked?.filter {
        (ads == null || it.reason.startsWith(AD) == ads) &&
            (it.server.contains(query.trim(), true) || it.app.contains(query.trim(), true))
    }
    fun key(row: BlockedServer) = answerKey(row.pkg.takeIf { it != UNKNOWN_PKG }, row.server)
    Column(Modifier.fillMaxSize().background(Net.c.bg).navigationBarsPadding()) {
        TopBar("Blocked servers", true, { nav.popBackStack() })
        SearchField(query, "Search servers or apps") { query = it }
        Chips(listOf(null to "All", true to "Ads", false to "Other"), ads) { ads = it }
        LazyColumn {
            if (rows?.isEmpty() == true) item {
                Empty("Nothing here", "Servers appear here when Netcheck stops them.")
            }
            items(rows.orEmpty(), key = { "${it.pkg} ${it.server}" }) { row ->
                val isAllowed = key(row) in allowed
                Line(
                    row.server, sub = "${row.app}, ${counted(row.times, "time", "times")}, last ${time(context, row.time)}",
                    meta = if (isAllowed) "Allowed by you" else row.reason,
                    metaColor = if (isAllowed) Net.c.ok else Net.c.mute,
                    onClick = { nav.navigate("${Route.CONNECTION}/${row.connId}") },
                    left = { AppIcon(row.pkg, row.app) },
                    right = {
                        if (canAllow(row.reason)) NetButton(
                            if (isAllowed) "Undo" else "Allow",
                            describe = if (isAllowed) "Block ${row.server} again" else "Allow ${row.server} for ${row.app}",
                        ) {
                            val pkg = row.pkg.takeIf { it != UNKNOWN_PKG }
                            scope.launch { Graph.store.setAnswer(pkg, row.server, if (isAllowed) null else true) }
                        }
                    },
                )
            }
        }
    }
}
