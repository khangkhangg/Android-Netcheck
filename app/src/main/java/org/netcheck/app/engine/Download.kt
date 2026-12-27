package org.netcheck.app.engine

private const val MAX_HEAD = 16_384

/** Enough of a ZIP file to reach the name of its first or second entry. */
private const val ZIP_START = 1024

private val PROGRAM_TYPE = Regex(
    "(?im)^Content-Type:[ \\t]*application/(vnd\\.android\\.package-archive|(x-|vnd\\.android\\.)?dex)\\b",
)
private val PROGRAM_NAME = Regex("(?im)^Content-Disposition:.*filename.*\\.(apk|apks|apkm|xapk|dex)\\b")
private val CHUNKED = Regex("(?im)^Transfer-Encoding:.*chunked")
private val EMPTY = Regex("(?im)^Content-Length:[ \\t]*0[ \\t]*\\r?$")
private val APP_ENTRIES = listOf("AndroidManifest.xml", "classes.dex", "META-INF/com/android/")

/**
 * True when a plain web answer starts an Android app or program file. Null when [head] is too short to tell.
 * shortcut: a compressed or resumed file only counts by its headers, unpack it if malware starts to do that
 */
internal fun hasProgram(head: ByteArray): Boolean? {
    val text = String(head, Charsets.ISO_8859_1)
    if (!text.startsWith("HTTP/1.".take(text.length))) return false
    val end = text.indexOf("\r\n\r\n")
    if (end < 0) return if (head.size < MAX_HEAD) null else false
    val headers = text.substring(0, end)
    val status = headers.substringAfter(' ').take(3)
    if (status != "200" && status != "206") return false
    if (PROGRAM_TYPE.containsMatchIn(headers) || PROGRAM_NAME.containsMatchIn(headers)) return true
    if (EMPTY.containsMatchIn(headers)) return false
    var body = text.substring(end + 4)
    if (CHUNKED.containsMatchIn(headers)) {
        val size = body.indexOf("\r\n")
        if (size < 0) return if (body.length < 20) null else false
        body = body.substring(size + 2)
    }
    return when {
        body.length < 4 -> null
        body.startsWith("dex\n") || body.startsWith("\u007fELF") -> true
        !body.startsWith("PK\u0003\u0004") -> false
        APP_ENTRIES.any { it in body } -> true
        else -> if (body.length < ZIP_START) null else false
    }
}
