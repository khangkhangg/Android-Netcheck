package org.netcheck.app.scan

import android.Manifest.permission
import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.net.Uri
import android.util.Log
import java.io.File
import java.io.IOException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import org.netcheck.app.core.Graph
import org.netcheck.app.core.RiskReason
import org.netcheck.app.lists.SPYWARE
import org.netcheck.app.lists.SPYWARE_MVT

private const val MAX_APK = 2_000_000_000L

/** [match] can also be a weaker sign, such as only the name of a spyware app. [compared] is false while the malware lists are missing. [installed] is the version on the phone, if any. */
class ApkReport(
    val file: File, val pkg: String, val name: String, val version: String, val size: Long, val sha256: String, val icon: Drawable?,
    val match: RiskReason?, val compared: Boolean, val abilities: List<String>, val trackers: List<String>, val installed: String?,
)

private fun folder(context: Context) = File(context.cacheDir, "apk").apply { mkdirs() }

internal fun deleteApkCopies(context: Context) = folder(context).listFiles().orEmpty().forEach { it.delete() }

/** Copies the file first, so that exactly the checked file gets installed. Null when it is not a single APK. */
@Throws(IOException::class)
internal suspend fun checkApk(context: Context, uri: Uri): ApkReport? {
    // Other apps choose this address, so it must not name a file of Netcheck.
    if (uri.scheme != ContentResolver.SCHEME_CONTENT) throw IOException("Not a shared file")
    deleteApkCopies(context)
    val file = File(folder(context), "check.apk")
    context.contentResolver.openInputStream(uri)?.use { input ->
        file.outputStream().use { output ->
            val buffer = ByteArray(65536)
            var size = 0L
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                size += n
                if (size > MAX_APK) throw IOException("The file is too large")
                output.write(buffer, 0, n)
            }
        }
    } ?: throw IOException("The file is gone")

    val pm = context.packageManager
    val info = pm.getPackageArchiveInfo(
        file.path,
        PackageManager.GET_PERMISSIONS or PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS,
    )
    val app = info?.applicationInfo ?: return null
    app.sourceDir = file.path
    app.publicSourceDir = file.path
    val compared = withTimeoutOrNull(10_000) {
        Graph.lists.sources.first { all -> all.count { it.id in setOf(SPYWARE, SPYWARE_MVT) && it.entries > 0 } == 2 }
    } != null
    val hash = sha256(file)
    val trackers = sortedSetOf<String>()
    val temp = File(context.cacheDir, "apk.dex")
    try {
        forEachClass(file, temp) { name -> Graph.lists.trackerLibrary(name)?.let(trackers::add) }
    } catch (e: Exception) { // a damaged file throws many kinds
        Log.w("Netcheck", "Trackers were not read", e)
    } finally {
        temp.delete()
    }
    val facts = AppFacts(
        name = info.packageName, sideloaded = true,
        spyware = Graph.lists.spywareApp(info.packageName, certificates(info)), malware = Graph.lists.malwareFile(hash),
    )
    val reasons = reasonsFor(facts)
    val match = reasons.find { it.isListMatch } ?: reasons.first().takeIf { facts.spyware != null }
    val installed = try {
        pm.getPackageInfo(info.packageName, 0).versionName ?: "unknown"
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }
    return ApkReport(
        file, info.packageName, app.loadLabel(pm).toString().take(100), info.versionName ?: "unknown", file.length(), hash,
        app.loadIcon(pm), match, compared, abilities(info.requestedPermissions.orEmpty().toSet(), bound(info)),
        trackers.toList(), installed,
    )
}

/** The permissions that Android needs to start parts of the app, which show the special access it can ask for. */
private fun bound(info: PackageInfo): Set<String> =
    (info.services.orEmpty().map { it.permission } + info.receivers.orEmpty().map { it.permission }).filterNotNull().toSet()

/** What the app can ask for after the installation, worst first. */
internal fun abilities(permissions: Set<String>, bound: Set<String>): List<String> = buildList {
    if (permission.BIND_ACCESSIBILITY_SERVICE in bound) add("Read your screen and tap for you")
    if (permission.BIND_DEVICE_ADMIN in bound) add("Lock or erase the phone")
    if (permission.BIND_NOTIFICATION_LISTENER_SERVICE in bound) add("Read your notifications, including sign-in codes")
    if (permission.REQUEST_INSTALL_PACKAGES in permissions) add("Install other apps")
    if (permission.SYSTEM_ALERT_WINDOW in permissions) add("Cover other apps, such as a bank app")
    if (permission.MANAGE_EXTERNAL_STORAGE in permissions) add("Read and change all your files")
    if (permission.SEND_SMS in permissions) add("Send text messages, which can cost money")
    PRIVATE_DATA.filterKeys { it in permissions }.values.distinct().forEach { add("Use your $it") }
    if (permission.CAMERA in permissions) add("Use your camera")
}
