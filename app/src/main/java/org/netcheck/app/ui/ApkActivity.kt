package org.netcheck.app.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.netcheck.app.core.Graph
import org.netcheck.app.scan.ApkReport
import org.netcheck.app.scan.checkApk
import org.netcheck.app.scan.deleteApkCopies
import org.netcheck.app.scan.isListMatch
import org.netcheck.app.ui.screens.bytes
import org.netcheck.app.ui.theme.Net
import org.netcheck.app.ui.theme.NetcheckTheme

/** Checks an app file that the user opened with Netcheck, then hands it to Android's own installer. */
class ApkActivity : ComponentActivity() {
    private val report = MutableStateFlow<ApkReport?>(null)
    private val problem = MutableStateFlow<String?>(null)
    private val installer = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == RESULT_OK) finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val uri = if (intent.action == Intent.ACTION_SEND) IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java) else intent.data
        lifecycleScope.launch {
            try {
                report.value = withContext(Dispatchers.IO) { checkApk(applicationContext, requireNotNull(uri)) }
                if (report.value == null) problem.value = "Netcheck can only check files that end in .apk and contain one app."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) { // the file and its address come from another app
                Log.w("Netcheck", "App file not read", e)
                problem.value = "The file could not be read. Download it again."
            }
        }
        setContent {
            val prefs by Graph.settings.state.collectAsStateWithLifecycle()
            NetcheckTheme(prefs.theme) {
                Column(Modifier.fillMaxSize().background(Net.c.bg).navigationBarsPadding()) {
                    TopBar("Check app file", true, ::finish)
                    val found by report.collectAsStateWithLifecycle()
                    val error by problem.collectAsStateWithLifecycle()
                    val r = found
                    if (error != null) Empty("Not checked", error!!)
                    else if (r == null) {
                        LinearProgressIndicator(Modifier.fillMaxWidth(), Net.c.accent, Net.c.tile)
                        Empty("Checking the file", "Netcheck reads it without running it.")
                    } else Result(r, ::finish, ::install)
                }
            }
        }
    }

    override fun onDestroy() {
        if (isFinishing) deleteApkCopies(applicationContext)
        super.onDestroy()
    }

    private fun install(r: ApkReport, internet: Boolean) {
        @Suppress("DEPRECATION") // the replacement would skip Android's own warnings
        val intent = Intent(Intent.ACTION_INSTALL_PACKAGE, FileProvider.getUriForFile(this, "org.netcheck.app.files", r.file))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).putExtra(Intent.EXTRA_RETURN_RESULT, true)
        // Without a name Android could open Netcheck again.
        val system = packageManager.queryIntentActivities(intent, PackageManager.MATCH_SYSTEM_ONLY)
            .firstOrNull { it.activityInfo.packageName != packageName }
        lifecycleScope.launch {
            if (r.installed == null) Graph.store.expectInstall(r.pkg, internet)
            try {
                installer.launch(intent.setPackage(system?.activityInfo?.packageName ?: throw ActivityNotFoundException()))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(this@ApkActivity, "Android's installer was not found.", Toast.LENGTH_LONG).show()
            }
        }
    }
}

@Composable
private fun Result(r: ApkReport, onDelete: () -> Unit, onInstall: (ApkReport, Boolean) -> Unit) {
    val context = LocalContext.current
    var confirm by rememberSaveable { mutableStateOf(false) }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Install known malware?", style = Net.title) },
        text = { Text("This file is on a public malware list. It can harm the phone even without internet.", style = Net.body) },
        confirmButton = { NetButton("Install anyway", kind = Btn.DANGER) { confirm = false; onInstall(r, false) } },
        dismissButton = { NetButton("Cancel") { confirm = false } },
    )
    Column(Modifier.verticalScroll(rememberScrollState())) {
        Row(Modifier.padding(16.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            val icon = remember(r) { r.icon?.toBitmap(96, 96)?.asImageBitmap() }
            if (icon != null) Image(icon, null, Modifier.size(40.dp)) else Tile(r.name.take(2))
            Column {
                Text(r.name, color = Net.c.text, style = Net.title)
                Text("${r.pkg}\nVersion ${r.version}, ${bytes(context, r.size)}", color = Net.c.mute, style = Net.small)
            }
        }
        val bad = r.match?.isListMatch == true
        val fine = r.match == null && r.compared
        Line(
            r.match?.title ?: if (r.compared) "On no malware list" else "Not compared yet",
            sub = when {
                r.match != null -> r.match.detail
                r.compared -> "New malware is on no list, so only install files you trust"
                else -> "The public lists are still downloading"
            },
            left = { Icon(if (fine) Icons.Check else Icons.Alert, null, tint = if (bad) Net.c.high else if (fine) Net.c.ok else Net.c.watch) },
        )
        if (r.installed != null) Line("Update of an app you have", sub = "Now version ${r.installed}. Its internet setting stays the same")
        Section("What it could ask to do")
        if (r.abilities.isEmpty()) Text("It asks for no private data or special access.", Modifier.padding(16.dp, 8.dp), Net.c.mute, style = Net.small)
        r.abilities.forEach { Line(it) }
        if (r.trackers.isNotEmpty()) Line("Contains trackers", sub = r.trackers.joinToString())
        Section("More about this file")
        Line("Look it up on VirusTotal", sub = "Opens your browser and sends the fingerprint of the file", onClick = {
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, "https://www.virustotal.com/gui/file/${r.sha256}".toUri()))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(context, "No browser is installed.", Toast.LENGTH_LONG).show()
            }
        }, right = { Icon(Icons.Chevron, null, tint = Net.c.mute) })
        Column(Modifier.padding(16.dp), Arrangement.spacedBy(8.dp)) {
            val wide = Modifier.fillMaxWidth()
            if (bad) {
                NetButton("Do not install", wide, Btn.PRIMARY, onClick = onDelete)
                NetButton("Install anyway", wide, Btn.DANGER_OUTLINE) { confirm = true }
            } else {
                if (r.installed != null) NetButton("Update", wide, Btn.PRIMARY) { onInstall(r, true) }
                else {
                    NetButton("Install without internet", wide, Btn.PRIMARY) { onInstall(r, false) }
                    NetButton("Install", wide) { onInstall(r, true) }
                }
                NetButton("Do not install", wide, onClick = onDelete)
            }
            Text("Netcheck deletes its own copy when you leave. The file you opened stays where it is.", color = Net.c.mute, style = Net.small)
        }
    }
}
