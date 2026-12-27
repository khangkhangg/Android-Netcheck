package org.netcheck.app.lists

/** IPv4 as its 32-bit number. IPv6 as its top 64 bits, with the sign bit flipped so that signed order is address order. */
internal data class Ip(val v6: Boolean, val value: Long)

private val MAPPED = listOf(0L, 0L, 0L, 0L, 0L, 0xffffL)
private val NAT64 = listOf(0x64L, 0xff9bL, 0L, 0L, 0L, 0L)

/** Parses address literals only, so it never starts a DNS lookup. */
internal fun parseIp(text: String): Ip? {
    if (':' !in text) return parseV4(text)?.let { Ip(false, it) }
    var s = text.substringBefore('%')
    if ('.' in s) {
        val v4 = parseV4(s.substringAfterLast(':')) ?: return null
        s = s.substringBeforeLast(':') + ":" + (v4 shr 16).toString(16) + ":" + (v4 and 0xffff).toString(16)
    }
    val halves = s.split("::")
    val head = groups(halves[0]) ?: return null
    val g = when (halves.size) {
        1 -> head
        2 -> {
            val tail = groups(halves[1]) ?: return null
            head + List(maxOf(0, 8 - head.size - tail.size)) { 0L } + tail
        }
        else -> return null
    }
    if (g.size != 8) return null
    // Mobile carriers write IPv4 addresses as IPv6 through NAT64.
    val prefix = g.subList(0, 6)
    if (prefix == MAPPED || prefix == NAT64) return Ip(false, (g[6] shl 16) or g[7])
    return Ip(true, ((g[0] shl 48) or (g[1] shl 32) or (g[2] shl 16) or g[3]) xor Long.MIN_VALUE)
}

private fun groups(part: String): List<Long>? {
    if (part.isEmpty()) return emptyList()
    return part.split(':').map { g ->
        if (g.length !in 1..4) return null
        g.toLongOrNull(16)?.takeIf { it >= 0 } ?: return null
    }
}

private fun parseV4(text: String): Long? {
    val parts = text.split('.')
    if (parts.size != 4) return null
    return parts.fold(0L) { sum, part ->
        if (part.length !in 1..3 || !part.all { it in '0'..'9' } || part.toInt() > 255) return null
        (sum shl 8) or part.toLong()
    }
}

/** IPv4 network such as 192.0.2.0/24 as its first and last address. */
internal fun parseCidr(text: String): LongRange? {
    val ip = parseIp(text.substringBefore('/'))?.takeIf { !it.v6 } ?: return null
    val bits = text.substringAfter('/', "32").toIntOrNull()?.takeIf { it in 0..32 } ?: return null
    val size = 1L shl (32 - bits)
    val first = ip.value and (size - 1).inv()
    return first..(first + size - 1)
}
