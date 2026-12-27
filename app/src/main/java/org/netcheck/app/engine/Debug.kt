package org.netcheck.app.engine

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore.MediaColumns
import android.provider.MediaStore.Downloads
import android.util.Log
import eu.faircode.netguard.ServiceSinkhole
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.netcheck.app.core.Graph

private const val LIMIT = 300_000L

/** Store saves connections once a second. */
private const val SAVE_WAIT = 2_500L

/**
 * Records one app into a file in Download. Meanwhile the VPN has only this app, so traffic without an app name must be its own.
 * The state is only in memory, so a restart ends the recording and brings all apps back.
 */
object Debug {
    class Session(val pkg: String, val name: String, val start: Long)

    /** [uri] is null when the file could not be saved. */
    class Saved(val pkg: String, val file: String, val uri: Uri?)

    val session = MutableStateFlow<Session?>(null)
    val saved = MutableStateFlow<Saved?>(null)
    private val scope = MainScope()

    /** Main thread. */
    fun start(context: Context, pkg: String, name: String) {
        val service = ServiceSinkhole.instance ?: return
        if (session.value != null || Graph.engine.recordingPcap.value || !Graph.engine.running.value) return
        val app = context.applicationContext
        val current = Session(pkg, name, System.currentTimeMillis())
        saved.value = null
        session.value = current
        service.reconnect() // before the recording, so it has no other apps
        Graph.engine.startPcap(app)
        scope.launch {
            withTimeoutOrNull(LIMIT) {
                combine(session, Graph.engine.running) { now, running -> now == null || !running }.first { it }
            }
            val traffic = EngineImpl.pcapFile
            Graph.engine.stopPcap(app)
            session.value = null
            ServiceSinkhole.instance?.reconnect()
            delay(SAVE_WAIT)
            saved.value = save(app, current, traffic)
            ServiceSinkhole.recordingSaved(app, name)
        }
    }

    /** What a recording means for the other apps. The VPN lock cuts off every app outside the VPN. */
    fun others(locked: Boolean) = if (locked) "Other apps have no internet" else "Other apps are not checked or blocked"

    fun stop() {
        session.value = null
    }

    suspend fun delete(context: Context) = withContext(Dispatchers.IO) {
        saved.value?.uri?.let { context.contentResolver.delete(it, null, null) }
        saved.value = null
    }

    private suspend fun save(context: Context, session: Session, traffic: File?): Saved = withContext(Dispatchers.IO) {
        val time = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").format(LocalDateTime.now())
        val file = "netcheck-debug-${session.pkg}-$time.zip"
        val resolver = context.contentResolver
        var uri: Uri? = null
        try {
            uri = resolver.insert(
                Downloads.EXTERNAL_CONTENT_URI,
                ContentValues().apply {
                    put(MediaColumns.DISPLAY_NAME, file)
                    put(MediaColumns.MIME_TYPE, "application/zip")
                    put(MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    put(MediaColumns.IS_PENDING, 1)
                },
            )!!
            ZipOutputStream(resolver.openOutputStream(uri)!!).use { zip ->
                zip.putNextEntry(ZipEntry("about.txt"))
                zip.write(about(context, session).toByteArray())
                zip.putNextEntry(ZipEntry("connections.csv"))
                zip.write(Graph.store.csv(session.pkg, session.start).toByteArray())
                zip.putNextEntry(ZipEntry("traffic.pcap"))
                traffic?.takeIf { it.exists() }?.inputStream()?.use { it.copyTo(zip) }
            }
            resolver.update(uri, ContentValues().apply { put(MediaColumns.IS_PENDING, 0) }, null, null)
            Saved(session.pkg, file, uri)
        } catch (e: Exception) {
            Log.e("Netcheck", "Could not save the recording", e)
            uri?.let { resolver.delete(it, null, null) }
            Saved(session.pkg, file, null)
        } finally {
            traffic?.delete()
        }
    }

    private suspend fun about(context: Context, session: Session): String {
        val app = Graph.store.apps.first().find { it.pkg == session.pkg }
        val prefs = Graph.settings.state.value
        val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName
        return """
            App: ${session.name}, ${session.pkg}, uid ${app?.uid}
            Recorded: ${Instant.ofEpochMilli(session.start)} to ${Instant.now()}
            Netcheck $version, Android ${Build.VERSION.RELEASE}, ${Build.MODEL}
            App blocked: ${app?.blocked}. Wi-Fi allowed: ${app?.wifi}. Mobile data allowed: ${app?.mobile}.
            Blocking on: ${prefs.blockingOn}. Ads: ${prefs.adBlocking}. Tailscale: ${prefs.tailscale}. Own VPN: ${prefs.vpn.isNotEmpty()}.
            traffic.pcap also has the packets that Netcheck blocked. connections.csv has the decisions.
        """.trimIndent() + "\n"
    }
}
