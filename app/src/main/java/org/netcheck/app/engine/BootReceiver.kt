package org.netcheck.app.engine

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.netcheck.app.core.Graph

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED &&
            Graph.settings.state.value.startOnBoot &&
            Graph.engine.prepare(context) == null
        ) Graph.engine.start(context)
    }
}
