package org.netcheck.app.calls

import android.os.Build
import android.telecom.Call
import android.telecom.CallScreeningService
import android.telecom.Connection
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.netcheck.app.core.CallAction
import org.netcheck.app.core.Graph

class ScreeningService : CallScreeningService() {
    override fun onScreenCall(details: Call.Details) {
        if (details.callDirection != Call.Details.DIRECTION_INCOMING) return
        val answered = AtomicBoolean()
        fun answer(block: Boolean): Boolean {
            if (!answered.compareAndSet(false, true)) return false
            val response = CallResponse.Builder()
            if (block && Graph.settings.state.value.silenceInstead) response.setSilenceCall(true)
            else if (block) response.setDisallowCall(true).setRejectCall(true)
            respondToCall(details, response.build())
            return true
        }

        val calls = Graph.calls as CallsImpl
        val timeout = calls.scope.launch {
            delay(4000) // Android waits 5 seconds
            answer(block = false)
        }
        calls.scope.launch {
            try {
                val raw = details.handle?.takeIf { it.scheme == "tel" }?.schemeSpecificPart
                val (caller, verdict) = raw?.let { calls.check(it) } ?: return@launch
                val blocked = verdict.action == CallAction.BLOCKED
                val inTime = answer(blocked)
                val result = if (blocked && !inTime) Verdict(CallAction.ALLOWED) else verdict
                val failedVerification = Build.VERSION.SDK_INT >= 30 &&
                    details.callerNumberVerificationStatus == Connection.VERIFICATION_STATUS_FAILED
                if (result.action != CallAction.BLOCKED) calls.notify(caller, result, failedVerification)
                calls.record(caller, result, failedVerification)
            } catch (e: Exception) {
                Log.w("ScreeningService", "Call check failed", e)
            } finally {
                timeout.cancel()
                answer(block = false)
            }
        }
    }
}
