package org.netcheck.app.engine

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.net.VpnService
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import eu.faircode.netguard.ServiceSinkhole
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.netcheck.app.core.Engine
import org.netcheck.app.hotspot.Hotspot

class EngineImpl : Engine {
    override val running: StateFlow<Boolean> get() = Companion.running
    override val startedAt: StateFlow<Long?> get() = Companion.startedAt
    override val recordingPcap = MutableStateFlow(false)

    override val locked: StateFlow<Boolean> get() = Companion.locked

    override fun prepare(context: Context): Intent? = VpnService.prepare(context)

    override fun start(context: Context) {
        ContextCompat.startForegroundService(context, Intent(context, ServiceSinkhole::class.java))
    }

    override fun stop(context: Context) {
        ServiceSinkhole.instance?.stop()
    }

    override fun checkLock() {
        ServiceSinkhole.instance?.checkLock()
    }

    override fun rulesChanged() {
        ServiceSinkhole.instance?.recheck()
        Hotspot.recheck()
    }

    override fun startPcap(context: Context) {
        val service = ServiceSinkhole.instance ?: return
        if (recordingPcap.value) return // a second open leaks the file
        val folder = File(context.cacheDir, "export").apply { mkdirs() }
        folder.listFiles { file -> file.extension == "pcap" }?.forEach { it.delete() }
        val file = File(folder, "netcheck-${System.currentTimeMillis()}.pcap")
        pcapFile = file
        service.startPcap(file)
        recordingPcap.value = true
    }

    override fun stopPcap(context: Context): Uri? {
        ServiceSinkhole.instance?.stopPcap()
        recordingPcap.value = false
        val file = pcapFile?.takeIf { it.exists() }
        pcapFile = null
        return file?.let { FileProvider.getUriForFile(context, "org.netcheck.app.files", it) }
    }

    /** Written by ServiceSinkhole. A set [pcapFile] makes a restarted service continue the recording. */
    companion object {
        val running = MutableStateFlow(false)
        val locked = MutableStateFlow(false)
        val startedAt = MutableStateFlow<Long?>(null)
        @Volatile var pcapFile: File? = null
    }
}

private val HTTP_REQUEST = Regex("^(GET|POST|PUT|HEAD|DELETE|OPTIONS|PATCH|CONNECT|TRACE) ")
private val SECRET_HEADER =
    Regex("(?im)^(Authorization|Cookie|Set-Cookie|Proxy-Authorization)[ \\t]*:[^\\n]*(\\n[ \\t][^\\n]*)*")

/** First 512 printable characters of a plain HTTP request, without secrets. Null for other text. */
internal fun httpPreview(data: ByteArray): String? {
    val text = String(data, Charsets.ISO_8859_1)
    if (!HTTP_REQUEST.containsMatchIn(text)) return null
    return SECRET_HEADER.replace(text, "$1: [hidden]")
        .filter { it == '\n' || it in ' '..'~' }
        .take(512)
}
