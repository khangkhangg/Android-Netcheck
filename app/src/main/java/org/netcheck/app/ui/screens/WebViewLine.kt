package org.netcheck.app.ui.screens

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.text.format.DateUtils
import android.webkit.WebView
import android.widget.Toast
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import org.netcheck.app.ui.Btn
import org.netcheck.app.ui.Icons
import org.netcheck.app.ui.Line
import org.netcheck.app.ui.NetButton
import org.netcheck.app.ui.theme.Net

private const val OLD = 90 * DateUtils.DAY_IN_MILLIS

/** From September 2026. shortcut: fixed number, raise it with new Netcheck versions. */
private const val OLDEST_GOOD = 153

/** Phones can give their old built-in version a new date after a reset, so the version number counts too. */
internal fun isOldWebView(version: String?, age: Long) =
    age > OLD || (version?.substringBefore('.')?.toIntOrNull() ?: OLDEST_GOOD) < OLDEST_GOOD

/** The part of Android that shows web pages inside apps. With [onlyOld], it shows only when it needs an update. */
@Composable
internal fun WebViewLine(onlyOld: Boolean = false) {
    val context = LocalContext.current
    var shown by remember { mutableStateOf(WebView.getCurrentWebViewPackage()) }
    // The user comes back here from the store.
    LifecycleResumeEffect(Unit) {
        shown = WebView.getCurrentWebViewPackage()
        onPauseOrDispose {}
    }
    val view = shown ?: return
    // The version that came with the phone has no real update time, but it is as old as the system.
    val updated = maxOf(view.lastUpdateTime, Build.TIME)
    val old = isOldWebView(view.versionName, System.currentTimeMillis() - updated)
    if (onlyOld && !old) return
    val date = DateUtils.formatDateTime(context, updated, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_ABBREV_MONTH)
    val open = { openStore(context, view.packageName) }
    Line(
        if (old) "Update Android System WebView" else "Android System WebView",
        sub = if (old) "Version ${view.versionName}" else "Version ${view.versionName}, updated $date",
        meta = if (old) "Apps show web pages with it, and old versions have known security holes" else null,
        onClick = open,
        right = { if (old) NetButton("Update", kind = Btn.PRIMARY, onClick = open) else Icon(Icons.Chevron, null, tint = Net.c.mute) },
    )
}

/** The Play Store hides WebView from its search, so this opens its page. */
private fun openStore(context: Context, pkg: String) {
    for (page in listOf("market://details?id=$pkg", "https://play.google.com/store/apps/details?id=$pkg")) try {
        return context.startActivity(Intent(Intent.ACTION_VIEW, page.toUri()))
    } catch (_: ActivityNotFoundException) {
    }
    Toast.makeText(context, "No app store or browser is installed.", Toast.LENGTH_LONG).show()
}
