package org.netcheck.app.calls

import android.app.Activity
import android.net.Uri
import android.os.Bundle
import android.telecom.DisconnectCause
import android.telecom.TelecomManager
import kotlinx.coroutines.launch
import org.netcheck.app.core.Graph

/** Android 11 and later open this in the caller ID app after each call. It shows nothing. */
class CallEndedActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val cause = intent.getIntExtra(TelecomManager.EXTRA_DISCONNECT_CAUSE, DisconnectCause.UNKNOWN)
        @Suppress("DEPRECATION") val handle = intent.getParcelableExtra<Uri>(TelecomManager.EXTRA_HANDLE)
        val calls = Graph.calls as CallsImpl
        if (cause == DisconnectCause.MISSED) calls.scope.launch { calls.missed(handle?.schemeSpecificPart) }
        finish()
    }
}
