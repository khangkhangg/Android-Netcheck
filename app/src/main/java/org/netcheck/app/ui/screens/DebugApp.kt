package org.netcheck.app.ui.screens

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import org.netcheck.app.core.AppInfo
import org.netcheck.app.core.Graph
import org.netcheck.app.engine.Debug
import org.netcheck.app.ui.Btn
import org.netcheck.app.ui.NetButton
import org.netcheck.app.ui.theme.Net

/** Button, explanation and result of a [Debug] recording. */
@Composable
internal fun DebugApp(app: AppInfo) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val running by Graph.engine.running.collectAsStateWithLifecycle()
    val recording by Graph.engine.recordingPcap.collectAsStateWithLifecycle()
    val session by Debug.session.collectAsStateWithLifecycle()
    val saved by Debug.saved.collectAsStateWithLifecycle()
    var explain by rememberSaveable { mutableStateOf(false) }

    if (session?.pkg == app.pkg) {
        NetButton("Stop recording", Modifier.fillMaxWidth(), Btn.DANGER) { Debug.stop() }
        Text("Use the app now. Other apps are not checked or blocked until the recording ends.", color = Net.c.text, style = Net.small)
    } else {
        NetButton("Debug this app", Modifier.fillMaxWidth(), enabled = running && !recording) { explain = true }
        if (!running) Text("Start Netcheck to debug an app.", color = Net.c.mute, style = Net.small)
    }
    saved?.takeIf { it.pkg == app.pkg }?.let {
        if (it.uri == null) Text("The recording could not be saved. Check the free space.", color = Net.c.high, style = Net.small)
        else {
            Text("Saved in Download as ${it.file}. It has private data of this app.", color = Net.c.text, style = Net.small)
            NetButton("Delete recording", Modifier.fillMaxWidth(), Btn.DANGER_OUTLINE) { scope.launch { Debug.delete(context) } }
        }
    }
    if (explain) AlertDialog(
        onDismissRequest = { explain = false },
        title = { Text("Record ${app.name}?", color = Net.c.text, style = Net.title) },
        text = {
            Text(
                "Netcheck records what this app sends for up to 5 minutes and saves it in Download. Its blocks stay on.\n\n" +
                    "Your other apps keep their internet, but Netcheck does not check or block them during that time.\n\n" +
                    "The file can have private data. Apps with access to all your files can read it.",
                Modifier.verticalScroll(rememberScrollState()), color = Net.c.text, style = Net.body,
            )
        },
        confirmButton = {
            NetButton("Start", kind = Btn.PRIMARY) {
                explain = false
                Debug.start(context, app.pkg, app.name)
            }
        },
        dismissButton = { NetButton("Cancel") { explain = false } },
    )
}
