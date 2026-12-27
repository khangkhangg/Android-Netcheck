package org.netcheck.app.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

private const val KEY = "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE="
private val HEX = "01".repeat(32)

class WgConfigTest {
    private val glinet = """
        [Interface]
        Address = 10.1.0.2/24,fd00:ff14:e440:ae83::2/64
        PrivateKey = $KEY
        DNS = 10.1.0.1,fd00:ff14:e440:ae83::1,64.6.64.6
        MTU = 1420

        [Peer]
        AllowedIPs = 0.0.0.0/0,::/0
        Endpoint = abc.glddns.com:51820
        PersistentKeepalive = 25
        PublicKey = $KEY
    """.trimIndent()

    @Test fun glinetRouter() {
        val c = WgConfig.parse(glinet)
        assertTrue(c.wholeInternet && c.v6)
        assertEquals("abc.glddns.com", c.server)
        assertEquals(listOf("10.1.0.1", "fd00:ff14:e440:ae83::1", "64.6.64.6"), c.dns)
        assertEquals(
            "private_key=$HEX\npublic_key=$HEX\npersistent_keepalive_interval=25\n" +
                "allowed_ip=0.0.0.0/0\nallowed_ip=0:0:0:0:0:0:0:0/0\nendpoint=1.2.3.4:51820\n",
            c.settings { "1.2.3.4" },
        )
        assertEquals("public_key=$HEX\nupdate_only=true\nendpoint=[2001:db8::1]:51820\n", c.endpoints { "2001:db8::1" })
        assertEquals("", c.endpoints { null })
    }

    @Test fun obfuscationAndWindowsLines() {
        val text = glinet.replace("MTU = 1420", "Jc = 11\nJmin = 472\nJmax = 1277\nH1 = 1318795025-1318795156\nHeaderProtectionKey = $KEY\nRandomTrailers = on\nPostUp = rm x")
        val settings = WgConfig.parse("\uFEFF" + text.replace("\n", "\r\n")).settings { "1.2.3.4" }
        assertTrue(settings, settings.startsWith("private_key=$HEX\njc=11\njmin=472\njmax=1277\nh1=1318795025-1318795156\nheader_protection_key=$HEX\nrandom_trailers=true\npublic_key="))
        assertFalse("rm x" in settings)
        assertThrows(BadSetup::class.java) { WgConfig.parse(text.replace("Jmin = 472", "Jmin = 2000")) }
    }

    @Test fun homeNetworkOnly() {
        val c = WgConfig.parse(glinet.replace("0.0.0.0/0,::/0", "192.168.8.1/24, 10.1.0.0/24"))
        assertFalse(c.wholeInternet || c.v6)
        assertTrue(c.carries("192.168.8.77") && c.carries("10.1.0.1"))
        assertFalse(c.carries("192.168.9.1") || c.carries("8.8.8.8") || c.carries("fd00::1"))
        assertEquals("[192.168.8.0/24, 10.1.0.0/24]", c.allowed.toString())
    }

    @Test fun withoutIpv6Address() = assertFalse(WgConfig.parse(glinet.replace(",fd00:ff14:e440:ae83::2/64", "")).v6)

    @Test fun badFiles() {
        val bad = listOf(
            "", "client\ndev tun\n", glinet.replace("PrivateKey = AQ", "PrivateKey = A"), glinet.replace(":51820", ""),
            glinet.replace("10.1.0.2/24", "router/24"), glinet.replace("::/0", "::/200"),
            glinet.replace("Endpoint", "#"), glinet.replace("AllowedIPs", "#"), glinet.replace("abc.gl", "a c\n.gl"),
        )
        for (text in bad) assertThrows(text, BadSetup::class.java) { WgConfig.parse(text) }
    }
}
