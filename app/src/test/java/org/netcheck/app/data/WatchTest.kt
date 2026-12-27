package org.netcheck.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.netcheck.app.scan.abilities
import org.netcheck.app.ui.screens.verdict
import org.netcheck.app.vpn.Place

class WatchTest {
    @Test
    fun sites() {
        assertEquals("example.com", siteOf("a.b.Example.com."))
        assertEquals("shop.com.vn", siteOf("img.shop.com.vn"))
        assertEquals("zalo.vn", siteOf("chat.zalo.vn"))
        assertEquals("com.vn", siteOf("com.vn"))
        assertEquals("evil.duckdns.org", siteOf("evil.duckdns.org"))
    }

    @Test
    fun serversWithoutAName() {
        assertEquals("Amazon, no name", Contact(null, "3.3.3.3", "US", "Amazon", 0).name)
        assertEquals("3.3.3.3", Contact(null, "3.3.3.3", "US", null, 0).name)
    }

    @Test
    fun uploads() {
        assertNull(uploadLimit(0, 20_000_000))
        assertNotNull(uploadLimit(0, 20_000_001))
        assertNull(uploadLimit(50_000_000, 140_000_000))
        assertNotNull(uploadLimit(50_000_000, 160_000_000))
    }

    @Test
    fun locationVerdict() {
        val hanoi = Place("1.2.3.4", "Hanoi", "VN", null)
        val paris = Place("5.6.7.8", "Paris", "FR", null)
        assertEquals("The VPN works. Websites see you in Paris" to true, verdict(true, paris, hanoi))
        assertTrue(verdict(true, paris, null).second)
        assertFalse(verdict(true, hanoi, hanoi).second)
        assertFalse(verdict(true, null, hanoi).second)
        assertTrue(verdict(false, null, hanoi).second)
    }

    @Test
    fun whatAnApkCanAskFor() {
        assertEquals(emptyList<String>(), abilities(setOf("android.permission.INTERNET"), emptySet()))
        assertEquals(
            listOf("Read your screen and tap for you", "Use your messages"),
            abilities(
                setOf("android.permission.READ_SMS", "android.permission.RECEIVE_SMS"), setOf("android.permission.BIND_ACCESSIBILITY_SERVICE"),
            ),
        )
    }
}
