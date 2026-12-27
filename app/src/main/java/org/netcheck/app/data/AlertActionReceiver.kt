package org.netcheck.app.data

import android.app.Notification
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.netcheck.app.core.Alert
import org.netcheck.app.core.Graph
import org.netcheck.app.core.Severity

private const val ALLOW = "org.netcheck.app.ALLOW_ALERT"
private const val BLOCK = "org.netcheck.app.BLOCK_ALERT"

class AlertActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.data?.schemeSpecificPart?.toLongOrNull() ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                Graph.store.answer(id, intent.action == ALLOW)
            } catch (e: Exception) {
                Log.w("AlertActionReceiver", "Action failed", e)
            } finally {
                pending.finish()
            }
        }
    }
}

internal fun Alert.blockLabel() = if (severity == Severity.WATCH) "Block" else "Keep blocked"

/** The buttons of the notification about [alert]. */
internal fun alertActions(context: Context, alert: Alert, appBlocked: Boolean): List<Notification.Action> {
    fun answer(label: String, action: String): Notification.Action {
        val intent = Intent(action, Uri.fromParts("alert", alert.id.toString(), null), context, AlertActionReceiver::class.java)
        val button = Notification.Action.Builder(null, label, PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_IMMUTABLE))
        // Someone else with the locked phone must not allow anything.
        if (Build.VERSION.SDK_INT >= 31) button.setAuthenticationRequired(action == ALLOW)
        return button.build()
    }
    val server = alert.ask ?: return emptyList()
    if (server.isNotEmpty()) return listOf(answer("Allow", ALLOW), answer(alert.blockLabel(), BLOCK))
    val uninstall = Intent(Intent.ACTION_DELETE, Uri.fromParts("package", alert.pkg, null))
    return listOf(
        if (appBlocked) answer("Allow", ALLOW) else answer("Block", BLOCK),
        Notification.Action.Builder(null, "Uninstall", PendingIntent.getActivity(context, 0, uninstall, PendingIntent.FLAG_IMMUTABLE)).build(),
    )
}
