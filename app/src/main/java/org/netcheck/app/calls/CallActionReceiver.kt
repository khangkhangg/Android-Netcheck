package org.netcheck.app.calls

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.launch
import org.netcheck.app.core.Graph

class CallActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val e164 = intent.data?.schemeSpecificPart ?: return
        val calls = Graph.calls as CallsImpl
        val pending = goAsync()
        calls.scope.launch {
            try {
                when (intent.action) {
                    BLOCK -> calls.blockNumber(e164)
                    NOT_SPAM -> calls.markNotSpam(e164)
                }
                context.getSystemService(NotificationManager::class.java).cancel(e164, NOTIFICATION)
            } catch (e: Exception) {
                Log.w("CallActionReceiver", "Action failed", e)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val BLOCK = "org.netcheck.app.BLOCK_NUMBER"
        const val NOT_SPAM = "org.netcheck.app.NOT_SPAM"
        const val NOTIFICATION = 4000
    }
}
