package org.netcheck.app.lists

import android.util.Log
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.util.zip.GZIPInputStream
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLException

internal class HttpError(val code: Int) : IOException("HTTP $code")
internal class BadList(override val message: String) : IOException(message)

internal class Validators(val etag: String?, val modified: String?)

/** Saves [url] to [to]. Returns null when the server answers that nothing changed since [old]. */
internal fun download(url: String, userAgent: String, maxBytes: Long, old: Validators?, to: File, retries: Int = 5): Validators? {
    // The cast refuses plain HTTP, and Java never follows a redirect from HTTPS to HTTP.
    val conn = URL(url).openConnection() as HttpsURLConnection
    try {
        conn.connectTimeout = 20_000
        conn.readTimeout = 90_000
        conn.setRequestProperty("User-Agent", userAgent)
        if (old?.etag != null) conn.setRequestProperty("If-None-Match", old.etag)
        if (old?.modified != null) conn.setRequestProperty("If-Modified-Since", old.modified)
        val code = conn.responseCode
        if (code == HttpURLConnection.HTTP_NOT_MODIFIED && old != null) return null
        if (code >= 400) Log.w("Netcheck", "Error $code from $url")
        if (code >= 500 && retries > 0) {
            // GitHub often answers 503 for a file that few people download.
            Thread.sleep(12_000L - retries * 2_000)
            return download(url, userAgent, maxBytes, old, to, retries - 1)
        }
        if (code != HttpURLConnection.HTTP_OK) throw HttpError(code)
        Capped(conn.inputStream, maxBytes).use { input -> to.outputStream().use { input.copyTo(it) } }
        return Validators(conn.getHeaderField("ETag"), conn.getHeaderField("Last-Modified"))
    } finally {
        conn.disconnect()
    }
}

/** Opens a saved download, unpacked. The limit also stops small files that unpack to a huge size. */
internal fun openList(file: File, url: String, maxBytes: Long): InputStream {
    val input = file.inputStream().buffered()
    return Capped(if (url.endsWith(".gz")) GZIPInputStream(input) else input, maxBytes)
}

internal class Capped(input: InputStream, private var left: Long) : FilterInputStream(input) {
    override fun read(): Int {
        val b = super.read()
        if (b >= 0) count(1)
        return b
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        val n = super.read(b, off, len)
        if (n > 0) count(n)
        return n
    }

    private fun count(n: Int) {
        left -= n
        if (left < 0) throw BadList("The file is much larger than expected, so it was not used.")
    }
}

internal fun plainError(e: Throwable): String = when (e) {
    is BadList -> e.message
    is HttpError -> "The site answered with error ${e.code}. Netcheck will try again later."
    is UnknownHostException, is ConnectException -> "Could not reach the site. Check the internet connection."
    is SocketTimeoutException -> "The site took too long to answer. Netcheck will try again later."
    is SSLException -> "Could not make a secure connection to the site."
    is IOException -> "The download stopped early. Netcheck will try again later."
    else -> "The file was damaged, so it was not used."
}
