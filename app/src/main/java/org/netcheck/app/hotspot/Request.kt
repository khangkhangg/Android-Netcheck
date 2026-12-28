package org.netcheck.app.hotspot

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer

private const val MAX_HEAD = 32_768

/** Headers for the proxy itself. Host is written again from the address, so both always match. */
private val PROXY_HEADERS = setOf(
    "host", "connection", "proxy-connection", "keep-alive", "proxy-authorization", "te", "upgrade",
)

/** The server that a device asks for. [head] goes to it first, and is null for a tunnel. */
internal class Request(val host: String, val port: Int, val head: ByteArray?)

/** The request line and headers, or null when the device sent something else. */
internal fun readHead(input: InputStream): String? {
    val head = StringBuilder()
    while (head.length < MAX_HEAD) {
        val next = input.read()
        if (next < 0) return null
        head.append(next.toChar())
        if (next == '\n'.code && head.endsWith("\r\n\r\n")) return head.toString()
    }
    return null
}

internal fun parseRequest(head: String): Request? {
    val lines = head.trimEnd().split("\r\n")
    val (method, url, version) = lines[0].split(' ').takeIf { it.size == 3 } ?: return null
    if (!version.startsWith("HTTP/1.")) return null
    if (method == "CONNECT") return hostPort(url, null)?.let { (host, port) -> Request(host, port, null) }
    if (!url.startsWith("http://", true)) return null
    val rest = url.substring("http://".length)
    val end = rest.indexOfAny(charArrayOf('/', '?', '#')).let { if (it < 0) rest.length else it }
    val authority = rest.substring(0, end).substringAfterLast('@')
    val (host, port) = hostPort(authority, 80) ?: return null
    val path = rest.substring(end).let { if (it.startsWith("/")) it else "/$it" }
    val headers = lines.drop(1).filter { it.substringBefore(':').trim().lowercase() !in PROXY_HEADERS }
    // One request for each connection, so a second one cannot go to the wrong server.
    val own = listOf("$method $path $version", "Host: $authority") + headers + "Connection: close"
    return Request(host, port, own.joinToString("\r\n", postfix = "\r\n\r\n").toByteArray(Charsets.ISO_8859_1))
}

private fun hostPort(text: String, usual: Int?): Pair<String, Int>? {
    val v6 = text.startsWith("[")
    val host = if (v6) text.substring(1).substringBefore(']') else text.substringBefore(':')
    val after = if (v6) text.substringAfter(']', "") else text.substring(host.length)
    val port = if (after.isEmpty()) usual else after.removePrefix(":").toIntOrNull()
    val valid = host.length in 1..253 &&
        if (v6) host.all { it in "0123456789abcdefABCDEF:." } else host.all { it.code < 128 && (it.isLetterOrDigit() || it in ".-_") }
    return if (valid && port in 1..65535) host.lowercase().trimEnd('.') to port!! else null
}

internal fun isAddress(host: String) = ':' in host || host.all { it.isDigit() || it == '.' }

/** A DNS question for the IPv4 address of [name], with the length in front that TCP needs. */
internal fun dnsQuestion(name: String, id: Int): ByteArray {
    val question = ByteArrayOutputStream()
    DataOutputStream(question).run {
        writeShort(id)
        writeShort(0x0100) // the server should ask other servers
        writeShort(1)
        repeat(3) { writeShort(0) }
        name.split('.').forEach { part ->
            if (part.length !in 1..63) throw IOException("Not a server name")
            writeByte(part.length)
            writeBytes(part)
        }
        writeByte(0)
        writeShort(1)
        writeShort(1)
    }
    return ByteBuffer.allocate(question.size() + 2).putShort(question.size().toShort()).put(question.toByteArray()).array()
}

/** The first IPv4 address in [answer], without the length in front. */
internal fun dnsAddress(answer: ByteArray, id: Int): InetAddress? = try {
    val data = ByteBuffer.wrap(answer)
    fun short() = data.short.toInt() and 0xffff
    fun skip(size: Int) = repeat(size) { data.get() }
    fun skipName() {
        while (true) {
            val size = data.get().toInt() and 0xff
            if (size >= 0xc0) data.get()
            if (size == 0 || size >= 0xc0) return
            skip(size)
        }
    }
    if (short() != id) throw IOException("Answer to another question")
    skip(2)
    val questions = short()
    val answers = short()
    skip(4)
    repeat(questions) { skipName(); skip(4) }
    var found: InetAddress? = null
    for (i in 0 until answers) {
        skipName()
        val type = short()
        skip(6)
        val size = short()
        if (type == 1 && size == 4) {
            found = InetAddress.getByAddress(ByteArray(4).also { data.get(it) })
            break
        }
        skip(size)
    }
    found
} catch (_: BufferUnderflowException) {
    null
}
