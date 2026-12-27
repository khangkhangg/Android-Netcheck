package org.netcheck.app.scan

import android.content.Context
import android.util.Log
import java.io.File
import java.net.URLEncoder

internal class AppReport(name: String, private val pkg: String, private val installer: String?, private val sha256: String) {
    // The app chose its own name, so it must not add links or mentions to the issue or make the address too long.
    private val name = name.replace(Regex("[`\\s]+"), " ").trim().take(100)

    val details get() = "Package name: $pkg\nInstalled by: ${installer ?: "Not recorded"}\nSHA-256 of the APK: $sha256"
    val issueTitle get() = "Suspicious app: $pkg"
    val issueBody get() = "App name: `$name`\nPackage name: `$pkg`\nSHA-256 of the APK: `$sha256`"
    val issueUrl get() = "https://github.com/AssoEchap/stalkerware-indicators/issues/new" +
        "?title=${URLEncoder.encode(issueTitle, "UTF-8")}&body=${URLEncoder.encode(issueBody, "UTF-8")}"
}

/** Null when the app is gone or its file cannot be read. */
internal fun loadAppReport(context: Context, pkg: String, name: String): AppReport? = try {
    val pm = context.packageManager
    AppReport(name, pkg, installer(pm, pkg), sha256(File(pm.getApplicationInfo(pkg, 0).sourceDir)))
} catch (e: Exception) {
    Log.w("AppReport", "Could not read $pkg", e)
    null
}
