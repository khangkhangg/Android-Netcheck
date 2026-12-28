package org.netcheck.app.ui

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricManager.Authenticators
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.os.PowerManager
import android.os.SystemClock
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableStateFlow
import org.netcheck.app.core.Graph
import org.netcheck.app.ui.theme.Net

/** Long enough to pick a file or change a permission in another app. */
private const val GRACE = 60_000L

/** The optional lock of the app's screens. Blocking and call checks go on behind it. */
object AppLock {
    /** Starts locked, so that a new process asks again. */
    val locked = MutableStateFlow(true)
    private var left = 0L

    fun onStop(context: Context) {
        left = SystemClock.elapsedRealtime()
        if (!context.getSystemService(PowerManager::class.java).isInteractive) locked.value = true
    }

    fun onStart() {
        if (left != 0L && SystemClock.elapsedRealtime() - left > GRACE) locked.value = true
    }

    /** Android has nothing to ask for without a screen lock. */
    fun available(context: Context) = context.getSystemService(KeyguardManager::class.java).isDeviceSecure

    /** Asks for the fingerprint, face, or the PIN, pattern or password of the phone. */
    fun ask(activity: Activity, title: String, onSuccess: () -> Unit) {
        val prompt = BiometricPrompt.Builder(activity).setTitle(title)
        if (Build.VERSION.SDK_INT >= 30) {
            prompt.setAllowedAuthenticators(Authenticators.BIOMETRIC_WEAK or Authenticators.DEVICE_CREDENTIAL)
        } else {
            @Suppress("DEPRECATION")
            prompt.setDeviceCredentialAllowed(true)
        }
        prompt.build().authenticate(CancellationSignal(), activity.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onSuccess()
        })
    }

    fun change(activity: Activity, on: Boolean) = ask(activity, if (on) "Turn on the app lock" else "Turn off the app lock") {
        locked.value = false
        Graph.settings.update { it.copy(appLock = on) }
    }
}

@Composable
internal fun LockScreen() {
    val activity = LocalActivity.current ?: return
    fun unlock() = AppLock.ask(activity, "Unlock Netcheck") { AppLock.locked.value = false }
    LaunchedEffect(Unit) { unlock() }
    Column(
        Modifier.fillMaxSize().background(Net.c.bg).padding(32.dp),
        Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Locked, null, tint = Net.c.mute)
        Text("Netcheck is locked", color = Net.c.text, style = Net.title)
        NetButton("Unlock", kind = Btn.PRIMARY) { unlock() }
    }
}
