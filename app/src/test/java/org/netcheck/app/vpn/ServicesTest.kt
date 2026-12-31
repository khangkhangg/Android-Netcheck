package org.netcheck.app.vpn

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

private const val KEY = "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE="

class ServicesTest {
    private val calls = ArrayList<Call>()
    private val keys = { Keys(ByteArray(64) { 1 }) }

    private fun service(id: String) = SERVICES.first { it.id == id } as SignInService

    /** Answers by a part of the address. */
    private fun web(vararg answers: Pair<String, Any>): (Call) -> Answer = { call ->
        calls += call
        when (val found = answers.first { it.first in "${call.method} ${call.url}" }.second) {
            is Answer -> found
            else -> Answer(200, found.toString())
        }
    }

    /** Signs in, takes the first city and returns the setup that Netcheck would save. */
    private fun connect(id: String, web: (Call) -> Answer): WgConfig {
        val session = service(id).signIn("user", "secret-word", keys, web)
        if (id != "airvpn") assertFalse("the password is saved", "secret-word" in session.toString())
        val city = service(id).cities(web).first()
        return WgConfig.parse(service(id).setup(session, city.servers.first(), keys, web))
    }

    @Test fun azire() {
        val web = web(
            "POST https://api.azirevpn.com/v3/tokens" to """{"data":{"id":"a","key":"token1"}}""",
            "POST https://api.azirevpn.com/v3/ips" to
                """{"data":{"ipv4_address":"10.0.1.136","ipv6_address":"2a0e:1c80::1","dns":["10.0.0.1","2a0e::1"]}}""",
            "locations" to
                """{"locations":[{"name":"se-sto","city":"Stockholm","country":"Sweden","pool":"se-sto.azirevpn.net","pubkey":"$KEY"}]}""",
        )
        val setup = connect("azirevpn", web)
        assertEquals("se-sto.azirevpn.net", setup.server)
        assertTrue(setup.wholeInternet && setup.v6)
        assertEquals("token1", calls.first { "/ips" in it.url }.token)
    }

    @Test fun azireRemovesTheTokenWhenTheKeyFails() {
        val web = web("POST https://api.azirevpn.com/v3/tokens" to """{"data":{"key":"token1"}}""", "/ips" to Answer(500, ""), "DELETE" to "{}")
        assertThrows(BadSetup::class.java) { service("azirevpn").signIn("u", "p", keys, web) }
        assertEquals("DELETE", calls.last().method)
    }

    @Test fun pia() {
        val web = web(
            "client/v2/token" to """{"token":"tok/1"}""",
            "servers/v6" to """{"regions":[{"name":"Off","country":"AL","offline":true,"servers":{}},
                {"name":"DE Berlin","country":"DE","offline":false,"servers":{"wg":[{"ip":"1.2.3.4","cn":"berlin401"}]}}]}
                c2lnbmF0dXJl""",
            "addKey" to """{"status":"OK","server_key":"$KEY","server_port":1337,"peer_ip":"10.5.1.2","dns_servers":["10.0.0.243"]}""",
        )
        val setup = connect("pia", web)
        assertEquals("1.2.3.4", setup.server)
        assertEquals(listOf("10.0.0.243"), setup.dns)
        assertTrue(setup.wholeInternet && !setup.v6)
        val last = calls.last()
        assertEquals("1.2.3.4", last.ip)
        assertTrue(last.url, last.url.startsWith("https://berlin401:1337/addKey?pt=tok%2F1&pubkey="))
        assertEquals("Germany", service("pia").cities(web).single().country)
    }

    @Test fun ivpn() {
        val web = web(
            "session/new" to """{"status":200,"token":"t","wireguard":{"status":200,"ip_address":"172.27.1.2"}}""",
            "servers.json" to """{"wireguard":[{"country":"Austria","city":"Vienna","hosts":[
                {"host":"9.9.9.1","public_key":"$KEY","local_ip":"172.16.0.1/12","load":80},
                {"host":"9.9.9.2","public_key":"$KEY","local_ip":"172.16.0.1/12","load":5}]}]}""",
        )
        val setup = connect("ivpn", web)
        assertEquals("9.9.9.2", setup.server)
        assertEquals(listOf("172.16.0.1"), setup.dns)
        val refused = web("session/new" to Answer(400, """{"status":70001,"message":"x","captcha_id":"1"}"""))
        val e = assertThrows(BadSetup::class.java) { service("ivpn").signIn("u", "", keys, refused) }
        assertTrue(e.message!!.contains("person"))
    }

    @Test fun mullvad() {
        val web = web(
            "auth/v1/token" to """{"access_token":"t","expiry":"2027-01-01T00:00:00+00:00"}""",
            "accounts/v1/devices" to Answer(201, """{"id":"d1","ipv4_address":"10.64.1.2/32","ipv6_address":"fc00:bbbb::2/128"}"""),
            "relays" to """{"locations":{"se-sto":{"country":"Sweden","city":"Stockholm"}},"wireguard":{"relays":[
                {"location":"se-sto","active":false,"ipv4_addr_in":"1.1.1.2","public_key":"$KEY"},
                {"location":"se-sto","active":true,"ipv4_addr_in":"1.1.1.3","public_key":"$KEY"}]}}""",
        )
        val setup = connect("mullvad", web)
        assertEquals("1.1.1.3", setup.server)
        assertEquals(listOf("10.64.0.1"), setup.dns)
        val full = web("auth" to """{"access_token":"t"}""", "devices" to Answer(400, """{"code":"MAX_DEVICES_REACHED"}"""))
        assertThrows(BadSetup::class.java) { service("mullvad").signIn("1", "", keys, full) }
        val wrong = web("auth" to Answer(400, """{"code":"INVALID_ACCOUNT"}"""))
        assertThrows(BadSetup::class.java) { service("mullvad").signIn("1", "", keys, wrong) }
    }

    @Test fun airvpn() {
        val file = "[Interface]\nAddress = 10.1.2.3/32\nPrivateKey = $KEY\n[Peer]\nPublicKey = $KEY\nEndpoint = 5.6.7.8:1637\nAllowedIPs = 0.0.0.0/0\n"
        val web = web(
            "userinfo" to """{"user":{"login":"x"}}""",
            "status" to """{"servers":[{"public_name":"Bad","country_name":"Italy","location":"Rome","health":"error"},
                {"public_name":"Busy","country_name":"Italy","location":"Rome","health":"ok","currentload":90},
                {"public_name":"Free","country_name":"Italy","location":"Rome","health":"ok","currentload":3}]}""",
            "generator" to file,
        )
        assertEquals("5.6.7.8", connect("airvpn", web).server)
        assertTrue("servers=Free&" in calls.last().url)
        val wrong = web("userinfo" to """{"error":"Not authorized"}""")
        assertThrows(BadSetup::class.java) { service("airvpn").signIn("", "k", keys, wrong) }
        val ended = web("generator" to """{"result":"No user"}""")
        val e = assertThrows(BadSetup::class.java) {
            service("airvpn").setup(JSONObject("""{"key":"k"}"""), JSONObject("""{"public_name":"Free"}"""), keys, ended)
        }
        assertTrue(e.message!!.contains("ended"))
    }

    @Test fun surfsharkFileWithoutKey() {
        val file = """
            [Interface]
            Address = 10.14.0.2/16
            PrivateKey = <insert_your_private_key_here>
            DNS = 162.252.172.57, 149.154.159.92
            [Peer]
            PublicKey = $KEY
            AllowedIPs = 0.0.0.0/0
            Endpoint = de-ber.prod.surfshark.com:51820
        """.trimIndent()
        assertThrows(NoPrivateKey::class.java) { WgConfig.parse(file) }
        val without = file.lines().filterNot { "PrivateKey" in it }.joinToString("\r\n")
        assertThrows(NoPrivateKey::class.java) { WgConfig.parse(without) }
        for (text in listOf(file, without)) assertEquals("de-ber.prod.surfshark.com", WgConfig.parse(WgConfig.withKey(text, " $KEY\n")).server)
    }
}
