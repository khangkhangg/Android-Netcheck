package org.netcheck.app.ui.screens

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavController
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.netcheck.app.lists.plainError
import org.netcheck.app.ui.Btn
import org.netcheck.app.ui.Line
import org.netcheck.app.ui.NetButton
import org.netcheck.app.ui.SearchField
import org.netcheck.app.ui.Section
import org.netcheck.app.ui.TopBar
import org.netcheck.app.ui.theme.Net
import org.netcheck.app.vpn.BadSetup
import org.netcheck.app.vpn.City
import org.netcheck.app.vpn.SERVICES
import org.netcheck.app.vpn.Service
import org.netcheck.app.vpn.SignInService
import org.netcheck.app.vpn.VpnAccounts

/** One VPN company: sign in and choose a city, or the steps to its setup file. */
@Composable
fun VpnServiceScreen(nav: NavController, id: String) {
    val context = LocalContext.current
    val service = SERVICES.first { it.id == id }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    var signedIn by remember { mutableStateOf(service is SignInService && VpnAccounts.signedIn(context, service)) }
    open?.let { return VpnInfo(it) { open = null } }
    Column(Modifier.fillMaxSize().background(Net.c.bg).navigationBarsPadding()) {
        TopBar(service.title, true, { nav.popBackStack() })
        when {
            service !is SignInService -> Steps(service) { open = it }
            signedIn -> Cities(service, onConnect = { open = it }, onSignOut = { signedIn = false })
            else -> SignIn(service) { signedIn = true }
        }
    }
}

@Composable
private fun Steps(service: Service, onAdded: (String) -> Unit) {
    val context = LocalContext.current
    val adder = rememberVpnAdder(onAdded)
    LazyColumn {
        item {
            service.steps.forEachIndexed { i, step -> Hint("${i + 1}. $step") }
            service.note?.let { Hint(it) }
            Column(Modifier.padding(16.dp), Arrangement.spacedBy(8.dp)) {
                NetButton("Open the website", Modifier.fillMaxWidth()) { openSite(context, service.site) }
                NetButton("Choose the file", Modifier.fillMaxWidth(), Btn.PRIMARY, onClick = adder.pickFile)
            }
        }
    }
}

@Composable
private fun SignIn(service: SignInService, onDone: () -> Unit) {
    val context = LocalContext.current
    val task = rememberTask()
    // Not saveable, because Android would write the password to storage.
    var user by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    LazyColumn {
        item {
            if (service.experimental) Hint(
                "Experimental. ${service.title} does not officially support sign-in from Netcheck, so it can stop working at any time.",
            )
            service.steps.forEach { Hint(it) }
            service.note?.let { Hint(it) }
            Column(Modifier.padding(16.dp), Arrangement.spacedBy(8.dp)) {
                service.userLabel?.let { label -> UserField(label, user) { user = it } }
                service.secretLabel?.let { label -> PasswordField(label, secret) { secret = it } }
                task.problem?.let { Text(it, color = Net.c.high, style = Net.small) }
                val filled = (service.userLabel == null || user.isNotBlank()) && (service.secretLabel == null || secret.isNotEmpty())
                NetButton(
                    if (task.busy) "Signing in..." else "Sign in", Modifier.fillMaxWidth(), Btn.PRIMARY, enabled = filled && !task.busy,
                ) {
                    task.run({ VpnAccounts.signIn(context, service, user, secret) }) { onDone() }
                }
                NetButton("Open the website", Modifier.fillMaxWidth()) { openSite(context, service.site) }
            }
            Hint("Netcheck sends these details only to ${service.title}. It keeps the sign-in on this phone, not your password.")
        }
    }
}

@Composable
private fun Cities(service: SignInService, onConnect: (String) -> Unit, onSignOut: () -> Unit) {
    val context = LocalContext.current
    val task = rememberTask()
    var cities by remember { mutableStateOf<List<City>?>(null) }
    var round by remember { mutableIntStateOf(0) }
    var search by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(round) { task.run({ VpnAccounts.cities(context, service) }) { cities = it } }
    val all = cities
    SearchField(search, "Search countries and cities") { search = it }
    LazyColumn {
        item {
            task.problem?.let { Text(it, Modifier.padding(16.dp, 8.dp), Net.c.high, style = Net.small) }
            if (all == null && !task.busy) NetButton("Try again", Modifier.padding(16.dp, 8.dp)) { round++ }
            if (task.busy) Hint(if (all == null) "Loading the cities" else "Working")
            service.note?.let { Hint(it) }
            Section("Choose a city", if (task.busy) null else "Sign out") {
                task.run({ VpnAccounts.signOut(context, service) }) { told ->
                    if (!told) Toast.makeText(
                        context, "Signed out here. Also remove this phone on ${service.title}'s website.", Toast.LENGTH_LONG,
                    ).show()
                    onSignOut()
                }
            }
        }
        items(all.orEmpty().filter { search.trim().let { s -> it.country.contains(s, true) || it.name.contains(s, true) } }) { city ->
            Line(city.name, sub = city.country.takeIf { it != city.name }, onClick = {
                if (!task.busy) task.run({ VpnAccounts.connect(context, service, city) }) { onConnect(it) }
            })
        }
    }
}

private class Task(private val context: ComponentActivity) {
    var busy by mutableStateOf(false)
    var problem by mutableStateOf<String?>(null)

    fun <T> run(work: () -> T, done: (T) -> Unit) {
        busy = true
        problem = null
        context.lifecycleScope.launch {
            try {
                done(withContext(Dispatchers.IO) { work() })
            } catch (e: BadSetup) {
                problem = e.message
            } catch (e: IOException) {
                problem = plainError(e)
            } catch (_: UnsatisfiedLinkError) {
                problem = "This copy of Netcheck has no VPN for this phone."
            } finally {
                busy = false
            }
        }
    }
}

@Composable
private fun rememberTask(): Task {
    val activity = LocalActivity.current as ComponentActivity
    return remember { Task(activity) }
}

private fun openSite(context: Context, site: String) = try {
    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(site)))
} catch (_: ActivityNotFoundException) {
    Toast.makeText(context, "No browser is installed.", Toast.LENGTH_LONG).show()
}
