package org.netcheck.app.hotspot

import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RequestTest {
    @Test fun tunnel() {
        val r = parseRequest("CONNECT Example.com:443 HTTP/1.1\r\nHost: other.com\r\n\r\n")!!
        assertEquals("example.com" to 443, r.host to r.port)
        assertNull(r.head)
        assertEquals("2001:db8::1", parseRequest("CONNECT [2001:db8::1]:443 HTTP/1.1\r\n\r\n")!!.host)
    }

    @Test fun plainRequestNamesTheServerItGoesTo() {
        val r = parseRequest(
            "GET http://user@example.com:81/a?b=1 HTTP/1.1\r\nHost: ads.com\r\nProxy-Authorization: x\r\n" +
                "Connection: keep-alive\r\nCookie: c\r\n\r\n",
        )!!
        assertEquals("example.com" to 81, r.host to r.port)
        assertEquals(
            "GET /a?b=1 HTTP/1.1\r\nHost: example.com:81\r\nCookie: c\r\nConnection: close\r\n\r\n",
            String(r.head!!),
        )
        assertTrue(String(parseRequest("GET http://a.com?x HTTP/1.1\r\n\r\n")!!.head!!).startsWith("GET /?x HTTP/1.1\r\nHost: a.com\r\n"))
    }

    @Test fun wrongRequests() {
        for (line in listOf(
            "GET / HTTP/1.1", "CONNECT example.com HTTP/1.1", "CONNECT a.com:0 HTTP/1.1", "CONNECT a.com:70000 HTTP/1.1",
            "CONNECT a b:443 HTTP/1.1", "CONNECT :443 HTTP/1.1", "GET ftp://a.com/ HTTP/1.1", "GET http:///x HTTP/1.1", "hello",
        )) assertNull(line, parseRequest("$line\r\n\r\n"))
        assertNull(readHead("GET http://a.com/ HTTP/1.1\r\n".byteInputStream()))
        assertNull(readHead(ByteArray(40_000) { 65 }.inputStream()))
    }

    @Test fun dns() {
        val question = dnsQuestion("a.example", 0x1234)
        assertEquals(question.size - 2, ByteBuffer.wrap(question).short.toInt())
        val body = question.copyOfRange(14, question.size)
        // An alias first, then the address, both with a compressed name.
        val answer = byteArrayOf(0x12, 0x34, 0x81.toByte(), 0x80.toByte(), 0, 1, 0, 2, 0, 0, 0, 0) + body +
            byteArrayOf(0xc0.toByte(), 12, 0, 5, 0, 1, 0, 0, 0, 9, 0, 2, 0xc0.toByte(), 12) +
            byteArrayOf(0xc0.toByte(), 12, 0, 1, 0, 1, 0, 0, 0, 9, 0, 4, 93, 1, 2, 3)
        assertArrayEquals(byteArrayOf(93, 1, 2, 3), dnsAddress(answer, 0x1234)!!.address)
        assertNull(dnsAddress(answer.copyOf(answer.size - 6), 0x1234))
        assertNull(dnsAddress(byteArrayOf(0x12, 0x34, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0), 0x1234))
    }
}
