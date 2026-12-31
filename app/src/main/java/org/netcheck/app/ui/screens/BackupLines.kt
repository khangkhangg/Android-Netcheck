package org.netcheck.app.ui.screens

import android.content.ActivityNotFoundException
import android.net.Uri
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import java.io.IOException
import java.time.LocalDate
import kotlinx.coroutines.launch
import org.netcheck.app.data.BadBackup
import org.netcheck.app.data.restoreBackup
import org.netcheck.app.data.saveBackup
import org.netcheck.app.ui.Btn
import org.netcheck.app.ui.Icons
import org.netcheck.app.ui.Line
import org.netcheck.app.ui.NetButton
import org.netcheck.app.ui.theme.Net

private const val MIN_PASSWORD = 8

/** Waits here while the user picks a place for the file, so that it never gets saved with the screen. */
private var newPassword: String? = null

@Composable
internal fun BackupLines() {
    val context = LocalContext.current.applicationContext
    val scope = (LocalActivity.current as ComponentActivity).lifecycleScope
    var saving by rememberSaveable { mutableStateOf(false) }
    var restoring by rememberSaveable { mutableStateOf<Uri?>(null) }
    var busy by remember { mutableStateOf(false) }
    fun tell(text: String) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()
    fun run(done: String, failed: String, work: suspend () -> Unit) {
        busy = true
        scope.launch {
            val message = try {
                work()
                done
            } catch (e: BadBackup) {
                e.message!!
            } catch (_: IOException) {
                failed
            } catch (_: SecurityException) {
                failed
            }
            busy = false
            tell(message)
        }
    }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { file ->
        val password = newPassword
        newPassword = null
        if (file != null && password != null) run("Backup saved.", "The backup could not be saved.") { saveBackup(context, file, password) }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { restoring = it }
    fun pick(start: () -> Unit) = try {
        start()
    } catch (_: ActivityNotFoundException) {
        tell("No app for files is installed.")
    }

    if (saving) PasswordDialog(
        "Save a backup",
        "It has your settings, rules, blocked numbers and VPN keys. Without this password nobody can restore it, and Netcheck cannot recover it.",
        "Save", repeat = true, { saving = false },
    ) { password ->
        saving = false
        newPassword = password
        pick { create.launch("netcheck-${LocalDate.now()}.backup") }
    }
    restoring?.let { file ->
        PasswordDialog(
            "Restore this backup?", "It replaces your current settings and rules. You cannot undo it.",
            "Restore", repeat = false, { restoring = null },
        ) { password ->
            restoring = null
            run("Backup restored.", "The file could not be read.") { restoreBackup(context, file, password) }
        }
    }
    Line(
        "Save a backup", sub = if (busy) "Working" else "Settings, rules and VPN setups, with a password",
        onClick = { if (!busy) saving = true }, left = { Icon(Icons.Save, null, tint = Net.c.accent) },
    )
    Line(
        "Restore a backup", sub = "Replaces your current settings and rules",
        onClick = { if (!busy) pick { open.launch(arrayOf("*/*")) } }, left = { Icon(Icons.Save, null, Modifier.rotate(180f), Net.c.accent) },
    )
}

@Composable
private fun PasswordDialog(
    title: String, detail: String, action: String, repeat: Boolean, onClose: () -> Unit, onDone: (String) -> Unit,
) {
    var password by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    val problem = when {
        !repeat || password.isEmpty() -> null
        password.length < MIN_PASSWORD -> "Use at least $MIN_PASSWORD characters"
        again.isNotEmpty() && again != password -> "The passwords are different"
        else -> null
    }
    val ready = password.isNotEmpty() && problem == null && (!repeat || again == password)
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = { NetButton(action, kind = Btn.PRIMARY, enabled = ready) { onDone(password) } },
        dismissButton = { NetButton("Cancel", onClick = onClose) },
        title = { Text(title, style = Net.title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(12.dp)) {
                Text(detail, style = Net.body)
                PasswordField("Password", password) { password = it }
                if (repeat) PasswordField("Repeat the password", again) { again = it }
                if (problem != null) Text(problem, color = Net.c.high, style = Net.small)
            }
        },
    )
}

@Composable
internal fun PasswordField(label: String, value: String, onChange: (String) -> Unit) = OutlinedTextField(
    value, onChange, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = true,
    visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
)
