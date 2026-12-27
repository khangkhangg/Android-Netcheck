package org.netcheck.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.netcheck.app.core.Clues
import org.netcheck.app.core.Conn
import org.netcheck.app.core.ConnStatus
import org.netcheck.app.ui.screens.likelyApp
import org.netcheck.app.ui.screens.networkNote
import org.netcheck.app.ui.screens.portMeaning
import org.netcheck.app.ui.screens.whyUnknown

class ExplainTest {
    private fun conn(uid: Int = -1, protocol: Int = 17, port: Int = 3478, askedBy: String? = null) = Conn(
        id = 1, uid = uid, pkg = "a", appName = "A", time = 0, endTime = null, protocol = protocol, sport = 40000,
        daddr = "1.2.3.4", dport = port, host = null, country = "VN", owner = null, sent = 0, received = 0,
        status = ConnStatus.CLOSED, encrypted = null, tracker = null, blockReason = null, preview = null,
        askedBy = askedBy,
    )

    @Test fun likelyAppNeedsEvidence() {
        assertNull(likelyApp(conn(), Clues()))
        assertNull(likelyApp(conn(), Clues(samePort = listOf("Zalo", "Chrome"))))
        assertNull(likelyApp(conn(uid = 10001, askedBy = "Zalo"), Clues(samePort = listOf("Zalo"))))
        assertTrue(likelyApp(conn(), Clues(samePort = listOf("Zalo")))!!.startsWith("Zalo, because"))
        assertTrue(likelyApp(conn(askedBy = "Chrome"), Clues())!!.startsWith("Chrome, because"))
    }

    @Test fun plainWordsForTraffic() {
        assertEquals("Setting up voice or video calls (STUN)", portMeaning(conn()))
        assertEquals("Ping, which tests if a server answers", portMeaning(conn(protocol = 1)))
        assertNull(whyUnknown(conn(uid = 10001)))
        assertTrue(whyUnknown(conn(protocol = 1))!!.contains("ping"))
    }

    @Test fun carriersAndCaches() {
        val viettel = listOf("Viettel")
        assertTrue(networkNote("Viettel Group", null, viettel)!!.contains("your mobile carrier"))
        assertTrue(networkNote("VNPT Corp", null, listOf("VN VINAPHONE"))!!.contains("your mobile carrier"))
        assertTrue(networkNote("VNPT Corp", null, viettel)!!.contains("VNPT, a Vietnamese"))
        assertTrue(networkNote("Viettel Group", "r1.googlevideo.com", viettel)!!.startsWith("Google content"))
        assertNull(networkNote("Google LLC", "r1.googlevideo.com", viettel))
        assertNull(networkNote("Hetzner Online GmbH", null, listOf("")))
    }
}
