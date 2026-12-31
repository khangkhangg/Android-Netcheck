package org.netcheck.app.ui.screens

import android.content.Context
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.netcheck.app.core.Graph
import org.netcheck.app.tailscale.Link
import org.netcheck.app.ui.Icons
import org.netcheck.app.ui.Line
import org.netcheck.app.ui.Section
import org.netcheck.app.ui.SwitchLine
import org.netcheck.app.ui.TopBar
import org.netcheck.app.ui.theme.Net
import org.netcheck.app.vpn.Place
import org.netcheck.app.vpn.Vpn
import org.netcheck.app.vpn.VpnState
import org.netcheck.app.vpn.OvpnConfig
import org.netcheck.app.vpn.Setup
import org.netcheck.app.vpn.lookUpPlace

/** Null in a field means that the lookup failed. */
private class Places(val vpn: Place?, val direct: Place?)

/** What a setup contains, and where websites see the phone while it runs. */
@Composable
internal fun VpnInfo(name: String, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val scope = (LocalActivity.current as ComponentActivity).lifecycleScope
    val prefs by Graph.settings.state.collectAsStateWithLifecycle()
    val running by Graph.engine.running.collectAsStateWithLifecycle()
    val state by Vpn.state.collectAsStateWithLifecycle()
    val link by Vpn.link.collectAsStateWithLifecycle()
    val config by produceState<Setup?>(null, name, link) { value = withContext(Dispatchers.IO) { Vpn.load(context, name) } }
    val on = prefs.vpn == name
    Column(Modifier.fillMaxSize().background(Net.c.bg).navigationBarsPadding()) {
        TopBar(name, true, onBack)
        LazyColumn {
            item {
                SwitchLine("Use this VPN", on, vpnState(on, running, state)) { value -> useVpn(name, value) }
            }
            val setup = config ?: return@LazyColumn
            item { Location(setup, link.takeIf { on && running && state == VpnState.CONNECTED }) }
            item {
                Section("This setup")
                val server by produceState<String?>(null, setup) { value = withContext(Dispatchers.IO) { serverPlace(setup.server) } }
                Line("VPN server", sub = listOfNotNull(setup.server, server).joinToString("\n"))
                Line("Your address in the VPN", sub = setup.addresses.joinToString { it.hostAddress.orEmpty() }.ifEmpty { "Known after the first connection" })
                Line("Uses the VPN", sub = if (setup.wholeInternet) "All internet traffic" else "Only " + setup.allowed.joinToString())
                Line("Name lookups (DNS)", sub = setup.dns.joinToString().ifEmpty { if (setup.wholeInternet) "9.9.9.9" else "Same as without the VPN" }, divider = false)
                if (setup is OvpnConfig && (setup.asksUser || setup.asksKey)) {
                    var asking by remember { mutableStateOf(false) }
                    Line("Change the sign-in", sub = "Username or password of this VPN", onClick = { asking = true })
                    if (asking) LoginDialog(setup.asksUser, setup.asksKey, { asking = false }) { user, password, key ->
                        asking = false
                        scope.launch(Dispatchers.IO) { Vpn.changeLogin(context, name, user, password, key) }
                    }
                }
            }
        }
    }
}

internal fun useVpn(name: String, on: Boolean) =
    Graph.settings.update { it.copy(vpn = if (on) name else "", tailscale = !on && it.tailscale) }

@Composable
private fun Location(setup: Setup, link: Link?) {
    val context = LocalContext.current
    var round by remember { mutableIntStateOf(0) }
    var places by remember { mutableStateOf<Places?>(null) }
    val throughVpn = link.takeIf { setup.wholeInternet }
    LaunchedEffect(link, round) {
        places = null
        if (link != null) places = coroutineScope {
            val vpn = async(Dispatchers.IO) { throughVpn?.let(::place) }
            val direct = async(Dispatchers.IO) { place(null) }
            Places(vpn.await(), direct.await())
        }
    }
    val found = places
    Section("Your location", if (found == null) null else "Check again") { round++ }
    if (link == null) return Hint("Turn the VPN on to check where websites see you.")
    if (found == null) return Hint("Checking your location")
    val (text, good) = verdict(setup.wholeInternet, found.vpn, found.direct)
    Line(
        text, sub = if (setup.wholeInternet) null else "The VPN only carries its own network",
        left = { Icon(if (good) Icons.Check else Icons.Alert, null, tint = if (good) Net.c.ok else Net.c.high) },
    )
    if (setup.wholeInternet) PlaceLine("With the VPN", found.vpn, context)
    PlaceLine("Without the VPN", found.direct, context)
    Hint("Netcheck asked get.geojs.io, which saw these 2 addresses. The city is an estimate.")
}

/** One sentence for the user, and whether the VPN does its job. */
internal fun verdict(wholeInternet: Boolean, vpn: Place?, direct: Place?): Pair<String, Boolean> = when {
    !wholeInternet -> "Websites see your normal location" to true
    vpn == null -> "The server answers, but the internet does not work through it" to false
    vpn.ip == direct?.ip -> "Your address is the same with and without the VPN" to false
    else -> "The VPN works. Websites see you in ${vpn.city ?: Graph.lists.countryName(vpn.country)}" to true
}

/** The last answer, so that returning to the Status screen does not ask again. */
private var lastPlace: Pair<Link, Place>? = null

/** The location and provider that websites see through [link], for the right side of a row. */
@Composable
internal fun VpnPlace(name: String, link: Link) {
    val context = LocalContext.current
    var place by remember(link) { mutableStateOf(lastPlace?.takeIf { it.first == link }?.second) }
    var note by remember(link) { mutableStateOf("Checking location") }
    LaunchedEffect(link) {
        if (place != null) return@LaunchedEffect
        val setup = withContext(Dispatchers.IO) { Vpn.load(context, name) }
        if (setup?.wholeInternet != true) {
            note = "Only its own network"
            return@LaunchedEffect
        }
        // The first requests can fail while the connection is new.
        repeat(3) {
            place = withContext(Dispatchers.IO) { place(link) }
            place?.let { found ->
                lastPlace = link to found
                return@LaunchedEffect
            }
            delay(5_000)
        }
        note = "Location not found"
    }
    Column(Modifier.widthIn(max = 180.dp), horizontalAlignment = Alignment.End) {
        val found = place ?: return@Column Text(note, color = Net.c.mute, style = Net.small, textAlign = TextAlign.End)
        Text(
            listOfNotNull(found.city, Graph.lists.countryName(found.country)).distinct().joinToString(),
            color = Net.c.text, style = Net.small, textAlign = TextAlign.End, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        found.provider?.let {
            Text(it, color = Net.c.mute, style = Net.small, textAlign = TextAlign.End, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun PlaceLine(title: String, place: Place?, context: Context) = Line(
    title,
    sub = if (place == null) "The lookup failed. Tap Check again"
    else listOfNotNull(place.city, Graph.lists.countryName(place.country)).distinct().joinToString() + "\n" +
        listOfNotNull(place.ip, place.provider).joinToString(", "),
)

private fun place(link: Link?): Place? = try {
    lookUpPlace(link)
} catch (e: IOException) {
    Log.w("Netcheck", "Location lookup failed", e)
    null
}

private fun serverPlace(host: String): String? {
    val ip = Vpn.resolve(host) ?: return "Its address was not found"
    val country = Graph.lists.country(ip)
    return listOfNotNull(country.takeIf { it != "??" }?.let(Graph.lists::countryName), Graph.lists.owner(ip)).joinToString().ifEmpty { null }
}
