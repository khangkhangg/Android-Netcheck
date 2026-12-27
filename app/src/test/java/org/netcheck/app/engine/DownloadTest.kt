package org.netcheck.app.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadTest {
    private fun check(headers: String, body: String = "", status: String = "200 OK") =
        hasProgram("HTTP/1.1 $status\r\n$headers\r\n\r\n$body".toByteArray(Charsets.ISO_8859_1))

    @Test fun findsAppsAndPrograms() {
        assertEquals(true, check("Content-Type: application/vnd.android.package-archive"))
        assertEquals(true, check("content-disposition: attachment; filename=\"a.apk\""))
        assertEquals(true, check("Content-Type: image/png", "dex\n035\u0000"))
        assertEquals(true, check("Content-Type: text/plain", "\u007fELF\u0002"))
        assertEquals(true, check("Transfer-Encoding: chunked", "1f4\r\n\u007fELF"))
        assertEquals(true, check("A: b", "PK\u0003\u0004" + "x".repeat(26) + "AndroidManifest.xml"))
        assertEquals(true, check("Content-Type: application/vnd.android.package-archive", status = "206 Partial Content"))
    }

    @Test fun leavesOtherFilesAlone() {
        assertEquals(false, check("Content-Type: text/html", "<html>app.apk"))
        assertEquals(false, check("A: b", "PK\u0003\u0004word/document.xml" + "x".repeat(2000)))
        assertEquals(false, check("Content-Type: application/vnd.android.package-archive", status = "302 Found"))
        assertEquals(false, check("Content-Length: 0"))
        assertEquals(false, hasProgram("SSH-2.0".toByteArray()))
    }

    @Test fun waitsForTheRest() {
        val answer = "HTTP/1.1 200 OK\r\nContent-Type: a/b\r\n\r\ndex\n"
        for (n in 0 until answer.length) assertEquals("$n", null, hasProgram(answer.take(n).toByteArray()))
        assertEquals(true, hasProgram(answer.toByteArray()))
        assertEquals(null, check("A: b", "PK\u0003\u0004short"))
        assertEquals(false, hasProgram(("HTTP/1.1 200 OK\r\n" + "x".repeat(20_000)).toByteArray()))
    }
}
