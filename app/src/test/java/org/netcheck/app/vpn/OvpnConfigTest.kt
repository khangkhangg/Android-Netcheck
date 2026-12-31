package org.netcheck.app.vpn

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class OvpnConfigTest {
    private val office = "client\r\ndev tun\r\n# remote old.example.com\r\nremote vpn.example.com 1194 udp\r\nremote b.example.com 443 tcp\r\n" +
        "auth-user-pass\r\n<ca>\r\n-----BEGIN CERTIFICATE-----\r\ndev tap\r\n-----END CERTIFICATE-----\r\n</ca>\r\n"

    @Test fun asksForTheSignIn() {
        assertTrue(OvpnConfig.isOvpn(office))
        val needs = assertThrows(NeedsLogin::class.java) { Setup.parse(office) }
        assertTrue(needs.user && !needs.key)
        val text = OvpnConfig.withLogin(OvpnConfig.withLogin(office, "old", "x", ""), "khang", "p\"1\nü", "")
        val setup = Setup.parse(text) as OvpnConfig
        assertEquals("vpn.example.com", setup.server)
        assertEquals("p\"1\nü", setup.login.getString("password"))
        assertFalse("the library gets the password line", "netcheck-login" in setup.content)
    }

    @Test fun waitsForTheServerBeforeItLetsTrafficOut() {
        val file = File.createTempFile("ovpn", ".pushed").apply { delete() }
        val text = office.replace("auth-user-pass\r\n", "")
        val setup = OvpnConfig.parse(text, file)
        assertTrue(setup.wholeInternet && !setup.v6 && setup.addresses.isEmpty())
        setup.update(JSONObject("""{"addresses":["10.8.0.6/24"],"routes":["192.168.5.0/24"],"dns":["10.8.0.1"]}"""))
        for (known in listOf(setup, OvpnConfig.parse(text, file))) {
            assertFalse(known.wholeInternet)
            assertTrue(known.carries("192.168.5.9") && known.carries("10.8.0.1") && !known.carries("8.8.8.8"))
            assertEquals(listOf("10.8.0.1"), known.dns)
        }
        setup.update(JSONObject("""{"addresses":["10.8.0.6/24","fd00::2/64"],"routes":["0.0.0.0/0","::/0"],"dns":[]}"""))
        assertTrue(setup.wholeInternet && setup.v6)
        file.delete()
    }

    @Test fun refusesWhatCannotWork() {
        val open = office.replace("auth-user-pass\r\n", "")
        for (extra in listOf("tls-auth ta.key 1", "dev-type tap", "cert client.crt")) {
            assertThrows(extra, BadSetup::class.java) { OvpnConfig.parse(open + extra + "\n") }
        }
        assertThrows(BadSetup::class.java) { OvpnConfig.parse(open.replace("dev tun", "dev tap0")) }
        val key = "<key>\n-----BEGIN ENCRYPTED PRIVATE KEY-----\n-----END ENCRYPTED PRIVATE KEY-----\n</key>\n"
        assertTrue(assertThrows(NeedsLogin::class.java) { OvpnConfig.parse(open + key) }.key)
    }

    @Test fun explainsProblems() {
        assertEquals("The username or password is wrong", ovpnProblem("AUTH_FAILED", "x"))
        assertTrue("certificate" in ovpnProblem("CERT_VERIFY_FAIL", ""))
        assertTrue("option_error" in ovpnProblem("", "option_error: remote"))
    }
}
