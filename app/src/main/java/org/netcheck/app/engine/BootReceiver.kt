package org.netcheck.app.engine

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.netcheck.app.core.Graph

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val prefs = Graph.settings.state.value
        val start = when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> prefs.startOnBoot
            Intent.ACTION_MY_PACKAGE_REPLACED -> prefs.watching
            else -> false
        }
        if (start && Graph.engine.prepare(context) == null) Graph.engine.start(context)
    }
}
