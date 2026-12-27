package org.netcheck.app.ui.screens

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavController
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.netcheck.app.core.Graph
import org.netcheck.app.tailscale.Tailscale
import org.netcheck.app.tailscale.TailscaleStatus
import org.netcheck.app.ui.Btn
import org.netcheck.app.ui.Line
import org.netcheck.app.ui.MainActivity
import org.netcheck.app.ui.NetButton
import org.netcheck.app.ui.Section
import org.netcheck.app.ui.SwitchLine
import org.netcheck.app.ui.TopBar
import org.netcheck.app.ui.theme.Net

@Composable
fun TailscaleScreen(nav: NavController) {
    val context = LocalContext.current
    val scope = (LocalActivity.current as ComponentActivity).lifecycleScope
    val prefs by Graph.settings.state.collectAsStateWithLifecycle()
    val running by Graph.engine.running.collectAsStateWithLifecycle()
    val status by Tailscale.status.collectAsStateWithLifecycle()
    val url = status?.loginUrl.orEmpty()
    var signingIn by remember { mutableStateOf(false) }
    LaunchedEffect(signingIn, url) {
        if (!signingIn || !url.startsWith("https://")) return@LaunchedEffect
        signingIn = false
        try {
            context.startActivity(browserTab(url))
            scope.launch { returnAfterSignIn(context) }
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, "No browser is installed.", Toast.LENGTH_LONG).show()
        }
    }

    Column(Modifier.fillMaxSize().background(Net.c.bg).navigationBarsPadding()) {
        TopBar("Tailscale", true, { nav.popBackStack() })
        LazyColumn {
            item {
                SwitchLine("Use Tailscale", prefs.tailscale, tailscaleState(prefs.tailscale, running, status)) { on ->
                    Graph.settings.update { it.copy(tailscale = on, vpn = if (on) "" else it.vpn) }
                }
                Note("Your apps can reach the devices in your Tailscale network while Netcheck checks the traffic. Ping does not work. " +
                    "Turn off the separate Tailscale app first, because Android allows one VPN at a time.")
                if (prefs.tailscale && prefs.watchOnly.isNotEmpty()) Note("Only the apps that Netcheck watches can use it.")
                if (status?.state == "NeedsLogin") NetButton(
                    if (signingIn) "Opening..." else "Sign in", Modifier.padding(16.dp, 8.dp), Btn.PRIMARY, enabled = !signingIn,
                ) {
                    signingIn = true
                    if (url.isEmpty()) Tailscale.login()
                }
            }
            val now = status?.takeIf { it.state == "Running" } ?: return@LazyColumn
            item {
                Section("This phone")
                now.self?.let { Line(it.name, sub = it.ip) }
                Section("Devices")
                if (now.peers.isEmpty()) Note("No other devices yet.")
            }
            items(now.peers) {
                Line(it.name, sub = it.ip, meta = if (it.online) "Online" else "Offline", metaColor = if (it.online) Net.c.ok else Net.c.mute)
            }
            item {
                NetButton("Sign out", Modifier.padding(16.dp), Btn.DANGER_OUTLINE) {
                    Tailscale.signOut(context) { told ->
                        Graph.settings.update { it.copy(tailscale = false, tailnet = "") }
                        if (!told) Toast.makeText(
                            context, "Signed out here. Also remove this phone on Tailscale's website.", Toast.LENGTH_LONG,
                        ).show()
                    }
                }
            }
        }
    }
}

/** Opens in a tab on top of Netcheck, with the accounts of the user's browser. Browsers without such tabs open normally. */
private fun browserTab(url: String) = Intent(Intent.ACTION_VIEW, Uri.parse(url))
    .putExtras(Bundle().apply { putBinder("android.support.customtabs.extra.SESSION", null) })

/** Closes the tab once Tailscale accepts the phone. */
private suspend fun returnAfterSignIn(context: Context) {
    withTimeoutOrNull(10.minutes) {
        Tailscale.status.first { it?.state == "Running" || it?.state == "NeedsMachineAuth" }
    } ?: return
    context.startActivity(
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    )
}

@Composable
private fun Note(text: String) = Text(text, Modifier.padding(16.dp, 8.dp), Net.c.mute, style = Net.small)

internal fun tailscaleState(on: Boolean, running: Boolean, status: TailscaleStatus?): String = when {
    !on -> "Off"
    !running -> "Tailscale needs Netcheck to run. Start it on the Status screen."
    status?.error != null -> status.error
    else -> when (status?.state) {
        "Running" -> "Connected"
        "NeedsLogin" -> "Not signed in"
        "NeedsMachineAuth" -> "Waiting for the owner of the network to approve this phone"
        else -> "Connecting"
    }
}
