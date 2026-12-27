package org.netcheck.app.ui.screens

import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavController
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.netcheck.app.core.Graph
import org.netcheck.app.ui.Btn
import org.netcheck.app.ui.IconAction
import org.netcheck.app.ui.Icons
import org.netcheck.app.ui.Line
import org.netcheck.app.ui.NetButton
import org.netcheck.app.ui.Route
import org.netcheck.app.ui.Section
import org.netcheck.app.ui.SwitchLine
import org.netcheck.app.ui.TopBar
import org.netcheck.app.ui.theme.Net
import org.netcheck.app.vpn.BadSetup
import org.netcheck.app.vpn.Vpn
import org.netcheck.app.vpn.VpnState
import org.netcheck.app.vpn.readQrCode

@Composable
fun VpnScreen(nav: NavController) {
    val context = LocalContext.current
    val scope = (LocalActivity.current as ComponentActivity).lifecycleScope
    val prefs by Graph.settings.state.collectAsStateWithLifecycle()
    val running by Graph.engine.running.collectAsStateWithLifecycle()
    val state by Vpn.state.collectAsStateWithLifecycle()
    val names by Vpn.names.collectAsStateWithLifecycle()
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { Vpn.refresh(context) } }

    fun add(name: String, read: () -> String) {
        scope.launch {
            val message = withContext(Dispatchers.IO) {
                try {
                    open = Vpn.add(context, name, read())
                    null
                } catch (e: BadSetup) {
                    e.message
                } catch (_: IOException) {
                    "The file could not be read."
                } catch (_: SecurityException) {
                    "Android does not let Netcheck read this file."
                }
            }
            if (message != null) Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
    }
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) add(fileName(context, uri)) { setupText(context, uri) }
    }
    val photo = File(context.cacheDir, "export/qr.jpg")
    val takePhoto = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        // The picture shows the key, so it goes away in every case.
        if (taken) add("") { try { setupText(context, Uri.fromFile(photo)) } finally { photo.delete() } } else photo.delete()
    }

    deleting?.let { name ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            confirmButton = {
                NetButton("Delete", kind = Btn.DANGER) {
                    deleting = null
                    if (prefs.vpn == name) Graph.settings.update { it.copy(vpn = "") }
                    scope.launch(Dispatchers.IO) { Vpn.delete(context, name) }
                }
            },
            dismissButton = { NetButton("Cancel") { deleting = null } },
            title = { Text("Delete \"$name\"?", style = Net.title) },
            text = { Text("To use it again, you need the file or QR code from your router or VPN service.", style = Net.body) },
        )
    }

    open?.let { return VpnInfo(it) { open = null } }

    Column(Modifier.fillMaxSize().background(Net.c.bg).navigationBarsPadding()) {
        TopBar("VPN", true, { nav.popBackStack() })
        LazyColumn {
            item {
                Hint("Your apps use one VPN at a time, and Netcheck still checks and blocks their traffic. If the VPN stops answering, the apps have no internet until you turn it off.")
                if (prefs.vpn.isNotEmpty() && prefs.watchOnly.isNotEmpty()) Hint("Only the apps that Netcheck watches use the VPN.")
                if (names.isNotEmpty()) Section("Your VPNs")
            }
            items(names, key = { it }) { name ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        SwitchLine(name, prefs.vpn == name, vpnState(prefs.vpn == name, running, state)) { on -> useVpn(name, on) }
                    }
                    IconAction(Icons.Chevron, "Details and location of $name") { open = name }
                    IconAction(Icons.Trash, "Delete $name") { deleting = name }
                }
            }
            item {
                MoreLine("Tailscale", if (prefs.tailscale) "On" else "Off") { nav.navigate(Route.TAILSCALE) }
                Section("Add a WireGuard VPN")
                Line("Choose a file", sub = "A .conf file, or a picture of a QR code", onClick = { pickFile.launch(arrayOf("*/*")) })
                Line("Take a photo of a QR code", onClick = {
                    photo.parentFile?.mkdirs()
                    try {
                        takePhoto.launch(FileProvider.getUriForFile(context, "org.netcheck.app.files", photo))
                    } catch (_: ActivityNotFoundException) {
                        Toast.makeText(context, "No camera app is installed.", Toast.LENGTH_LONG).show()
                    }
                })
                Line("Paste a copied setup", onClick = {
                    val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
                    val text = clip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                    add("") { text }
                })
                Section("GL.iNet router")
                Hint(
                    "1. On the router's page, turn on Applications, Dynamic DNS.\n" +
                        "2. Open VPN, WireGuard Server, and tap Generate Configuration.\n" +
                        "3. Under Profiles, add one for this phone and pick the DDNS address.\n" +
                        "4. Under Options, turn on Allow Remote Access to the LAN Subnet.\n" +
                        "5. Tap Start, then add the QR code or file here.",
                )
                Hint("The router needs its own public address. Behind another router, forward UDP port 51820 to it. On hotel Wi-Fi or a mobile connection this often cannot work, so use Tailscale on the router and here.")
            }
        }
    }
}

internal fun vpnState(on: Boolean, running: Boolean, state: VpnState?): String = when {
    !on -> "Off"
    !running -> "Start Netcheck on the Status screen to connect"
    else -> when (state) {
        VpnState.CONNECTED -> "Connected"
        VpnState.NO_ANSWER -> "The server does not answer"
        VpnState.FAILED -> "This setup does not work"
        VpnState.CONNECTING, null -> "Connecting"
    }
}

private fun fileName(context: Context, uri: Uri): String {
    val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { if (it.moveToFirst()) it.getString(0) else null }.orEmpty()
    return name.removeSuffix(".json").substringBeforeLast('.')
}

private const val MAX_BYTES = 30_000_000

private fun setupText(context: Context, uri: Uri): String {
    val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
        val out = java.io.ByteArrayOutputStream()
        val part = ByteArray(65536)
        while (true) {
            val size = input.read(part)
            if (size < 0) break
            out.write(part, 0, size)
            if (out.size() > MAX_BYTES) throw BadSetup("This file is too large.")
        }
        out.toByteArray()
    } ?: throw IOException()
    return readQrCode(bytes) ?: if (bytes.size > 65536) throw BadSetup("This is not a WireGuard setup.") else bytes.decodeToString()
}

@Composable
private fun Hint(text: String) = Text(text, Modifier.padding(16.dp, 8.dp), Net.c.mute, style = Net.small)
