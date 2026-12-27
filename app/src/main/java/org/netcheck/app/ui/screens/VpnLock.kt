package org.netcheck.app.ui.screens

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import org.netcheck.app.ui.Btn
import org.netcheck.app.ui.NetButton
import org.netcheck.app.ui.theme.Net

/** Only the user can turn on this lock, in Android's own settings. */
@Composable
internal fun VpnLockDialog(onClose: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("VPN lock", color = Net.c.text, style = Net.title) },
        text = {
            Text(
                "Without the lock, blocked apps can connect while Netcheck is stopped, restarts or updates.\n\n" +
                    "1. Open the VPN settings.\n" +
                    "2. Tap the gear next to Netcheck.\n" +
                    "3. Turn on Always-on VPN.\n" +
                    "4. Turn on Block connections without VPN.\n\n" +
                    "With the lock on, no app has internet while Netcheck is stopped. " +
                    "Apps that Netcheck does not watch have none either.",
                Modifier.verticalScroll(rememberScrollState()), color = Net.c.text, style = Net.body,
            )
        },
        confirmButton = {
            NetButton("Open VPN settings", kind = Btn.PRIMARY) {
                onClose()
                try {
                    context.startActivity(Intent(Settings.ACTION_VPN_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(context, "Search for VPN in the Android settings.", Toast.LENGTH_LONG).show()
                }
            }
        },
        dismissButton = { NetButton("Close", onClick = onClose) },
    )
}
