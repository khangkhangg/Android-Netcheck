package org.netcheck.app.lists

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate

/** All samples are made up, in the format of the real lists. */
class ListsTest {
    private val lists = ListsImpl()

    private fun load(vararg entries: Pair<String, Table>) {
        lists.tables = mapOf(*entries)
    }

    private fun stix(vararg objects: String) = """{"type":"bundle","objects":[${objects.joinToString(",")}]}""".byteInputStream()

    private fun indicator(id: String, pattern: String, malware: String) =
        """{"type":"indicator","id":"$id","pattern":"$pattern"},{"type":"relationship","source_ref":"$id","target_ref":"$malware"}"""

    @Test
    fun countryByRange() {
        val rows = """
            0.0.0.0,0.255.255.255,ZZ
            1.0.0.0,1.0.0.255,AU
            broken line
            1.0.1.0,1.0.3.255,CN
            175.45.176.0,175.45.177.255,DE
            200.0.0.0,255.255.255.255,BR
            2001:200::,2001:200:ffff:ffff:ffff:ffff:ffff:ffff,JP
            2a00::,2a00:ffff:ffff:ffff:ffff:ffff:ffff:ffff,FR
        """.trimIndent()
        load(COUNTRY to parseCountries(rows.byteInputStream()))
        assertEquals(7, lists.tables.getValue(COUNTRY).entries)
        val expected = mapOf(
            "0.1.2.3" to "??", "1.0.0.0" to "AU", "1.0.0.255" to "AU", "1.0.1.0" to "CN", "1.0.4.0" to "??",
            "175.45.176.1" to "KP", "175.45.179.255" to "KP", "175.45.180.0" to "??", "255.255.255.255" to "BR",
            "2001:200::1" to "JP", "2001:201::1" to "??", "2a00:1::5" to "FR", "::1" to "??",
            "::ffff:1.0.0.1" to "AU", "64:ff9b::100:101" to "CN", "example.com" to "??",
        )
        assertEquals(expected, expected.mapValues { lists.country(it.key) })
    }

    @Test
    fun beforeLoading() {
        assertEquals("??", lists.country("1.0.0.0"))
        assertEquals("KP", lists.country("175.45.176.0"))
        assertNull(lists.owner("1.0.0.0"))
        assertNull(lists.tracker("ads.example.com"))
        assertNull(lists.spam("+12015550123"))
    }

    @Test
    fun ownerNames() {
        val rows = "1.0.0.0,1.0.0.255,64500,\"Example, Inc.\"\n1.0.4.0,1.0.7.255,64501,PLAIN\n1.0.8.0,1.0.8.255,64502,\"The \"\"Net\"\"\"\n"
        load(OWNER to parseOwners(rows.byteInputStream()))
        assertEquals("Example, Inc.", lists.owner("1.0.0.9"))
        assertNull(lists.owner("1.0.1.0"))
        assertEquals("PLAIN", lists.owner("1.0.7.255"))
        assertEquals("The \"Net\"", lists.owner("1.0.8.1"))
    }

    @Test
    fun trackerSubdomains() {
        val names = """{"trackers":{"ex":{"name":"Example Ads"}},"trackerDomains":{"example.com":"ex","lost.com":"none"}}"""
        load(
            TRACKERS to parseDomains("# Title\nads.example.com\nother.net\ngoogle.com\n<html>\n".byteInputStream()),
            TRACKERS_VN to parseDomains("#[eclick]\n0.0.0.0 eclick.vn\n".byteInputStream()) { it.removePrefix("0.0.0.0 ") },
            TRACKER_NAMES to parseTrackerNames(names.byteInputStream()),
        )
        assertEquals("Example Ads", lists.tracker("a.b.ADS.example.com."))
        assertEquals("other.net", lists.tracker("x.other.net"))
        assertEquals("eclick.vn", lists.tracker("s.eclick.vn"))
        assertEquals("c.amazon-adsystem.com", lists.tracker("c.amazon-adsystem.com"))
        assertEquals("123gov22.com", lists.tracker("a9v1.123gov22.com"))
        assertNull(lists.tracker("www.googletagmanager.com"))
        assertNull(lists.tracker("example.com"))
        assertNull(lists.tracker("notother.net"))
        assertNull(lists.tracker("www.google.com"))
    }

    @Test
    fun trackerLibraries() {
        val rows = """
            {"path":"/com/example/ads","name":"Example Ads","type":"Advertisement"}
            {"path":"/com/example/ui","name":"Example UI","type":"UI Component"}
            not json
        """.trimIndent()
        load(TRACKER_CODE to parseLibraries(rows.byteInputStream()))
        assertEquals("Example Ads", lists.trackerLibrary("com.example.ads.Banner"))
        assertNull(lists.trackerLibrary("com.example.adsense.Banner"))
        assertNull(lists.trackerLibrary("com.example.ui.Button"))
    }

    @Test
    fun spyware() {
        val map = parseStix(
            stix(
                """{"type":"malware","id":"m1","name":"FakeSpy","description":"Stalkerware application"}""",
                """{"type":"malware","id":"m2","name":"FakeFamily","description":"Watchware application"}""",
                indicator("i1", "[app:id='com.fake.spy']", "m1"),
                indicator("i2", "[app:cert.sha1='ABCD01']", "m1"),
                indicator("i3", "[file:hashes.sha256='ab12']", "m1"),
                indicator("i4", "[domain-name:value='fakespy.example']", "m1"),
                indicator("i5", "[ipv4-addr:value='203.0.113.7']", "m1"),
                indicator("i6", "[ipv4-addr:value='104.21.0.1']", "m1"),
                indicator("i7", "[app:id='com.fake.family']", "m2"),
                indicator("i8", "[process:name='x']", "m1"),
            ),
        )
        load(SPYWARE to Table(map.size, map = map))
        assertEquals(6, map.size)
        assertEquals("FakeSpy", lists.spywareApp("com.other", listOf("FFFF", "ABCD01")))
        assertEquals("FakeSpy (name match only)", lists.spywareApp("com.fake.spy", listOf("FFFF")))
        assertEquals("FakeFamily (watchware) (name match only)", lists.spywareApp("com.fake.family", emptyList()))
        assertEquals("FakeSpy", lists.malwareFile("ab12"))
        assertEquals("Suspicious server linked to FakeSpy", lists.badServer("api.fakespy.example"))
        assertEquals("Suspicious server linked to FakeSpy", lists.badServer("203.0.113.7"))
        assertNull(lists.badServer("104.21.0.1"))
    }

    @Test
    fun badServers() {
        val drop = "{\"cidr\":\"203.0.113.0/24\",\"sblid\":\"SBL1\"}\n{\"cidr\":\"198.51.100.0/24\"}\n{\"type\":\"metadata\",\"records\":2}"
        load(
            NETWORKS to parseDrop(drop.byteInputStream()),
            SERVERS to parseDomains("bad.example\ngitlab.com\n".byteInputStream()),
            SERVERS_VN to parseDomains("# Title\n0.0.0.0 scam.vn\n".byteInputStream()) { it.removePrefix("0.0.0.0 ") },
            ADDRESSES to parseAddresses("5.6.7.9\n# note\n5.6.7.8\n5.6.7.8\n".byteInputStream()),
        )
        assertEquals("Scam or malware site on the hostsVN list", lists.badServer("scam.vn"))
        assertNull(lists.badServer("other.scam.vn"))
        assertEquals(listOf(true, true, false), listOf("5.6.7.8", "::ffff:5.6.7.9", "5.6.7.10").map(lists::riskyAddress))
        assertNull(lists.badServer("5.6.7.8"))
        assertEquals("Suspicious network on the Spamhaus DROP list", lists.badServer("203.0.113.255"))
        assertNull(lists.badServer("203.0.114.0"))
        assertEquals("Suspicious server on the HaGeZi threat list", lists.badServer("cdn.bad.example"))
        assertNull(lists.badServer("gitlab.com"))
    }

    @Test
    fun spamNumbers() {
        val rows = """[{"caller_id_number":"","n":"900","last":"2026-12-01T00:00:00.000"},
            {"caller_id_number":"555-555-5555","n":"35","last":"2026-12-01T00:00:00.000"},
            {"caller_id_number":"000-000-0000","n":"31","last":"2026-12-01T00:00:00.000"},
            {"caller_id_number":"201-555-01234567","n":"9","last":"2026-12-01T00:00:00.000"},
            {"caller_id_number":"201-555-0123","n":"7","last":"2026-11-02T00:00:00.000"}]"""
        load(SPAM to parseSpam(rows.byteInputStream()))
        assertEquals(1, lists.tables.getValue(SPAM).entries)
        assertEquals(7, lists.spam("+12015550123")?.reports)
        assertEquals("2026-11-02", lists.spam("+12015550123")?.lastReported)
    }

    @Test
    fun otherSpamLists() {
        val german = """<tr><td>15.12.2026</td><td>030 23125001, 1</td><td>Sonstiges</td><td>x</td></tr>
            <tr><td>14.12.2026</td><td>03023125002</td><td>Internet PopUp</td><td>x</td></tr>"""
        load(
            SPAM_DE to parseGermanSpam(german.byteInputStream()),
            SPAM_US to parseFtc("phone,complaints\n2015550123,7,1,9.5,2026-01-01,2026-08-31,4,x\n2015550124,2,1,9.5,a,b,4,x".byteInputStream()),
            SPAM_CL to parseNumbers("PhoneNumber,name\n+56221234567,Fraude\n5644332*,Fraude".byteInputStream(), "CL"),
        )
        assertEquals("2026-12-15", lists.spam("+493023125001")?.lastReported)
        assertEquals(true, lists.spam("+493023125001")?.warnOnly)
        assertNull(lists.spam("+493023125002"))
        assertEquals(7, lists.spam("+12015550123")?.reports)
        assertEquals(false, lists.spam("+12015550123")?.warnOnly)
        assertNull(lists.spam("+12015550124"))
        assertEquals(1, lists.tables.getValue(SPAM_CL).entries)
    }

    @Test
    fun appLists() {
        val hash = "a".repeat(64)
        val rules = """entries:
- indicator: com.bad.app
  family: NoviSpy
  source: amnesty-investigations
  - indicator: "com.other.app"
    family: "ClayRat"
    source: "threat_research"
    reference: feed:zimperium-ioc#ClayRat
"""
        val map = HashMap<String, String>()
        parseAndroDr(rules.byteInputStream(), "p:", map)
        parseHashes("sha256,family\n$hash,x\n${hash}b,too long".byteInputStream(), "x", map)
        assertEquals(mapOf("p:com.bad.app" to "NoviSpy", "f:" + hash.uppercase() to "x"), map)
        val loans = """{"packages":{"a.b":[{"status":"approved"}],"c.d":[{"status":"reported"}]}}"""
        assertEquals(setOf("p:c.d"), parseLoans(loans.byteInputStream()).map?.keys)
        load(SERVERS_PL to parseDomains("scam.example\n".byteInputStream()))
        assertEquals("Scam site on the CERT Polska list", lists.badServer("scam.example"))
        assertNull(lists.badServer("www.scam.example"))
        load(SERVERS_TW to parseDomains("11511,fraud.example,x,y,z\n".byteInputStream()) { it.split(',')[1] })
        assertEquals("Scam site on the Taiwan police list", lists.badServer("fraud.example"))
    }

    @Test
    fun agidListsOnlyAndroid() {
        val site = "https://cert-agid.gov.it/wp-content/uploads/2026/12"
        val index = listOf("$site/a.json", "$site/phishing_x.json", "https://evil.example/a.json").joinToString(",", "[", "]") { """{"source_url":"$it"}""" }
        assertEquals(listOf("$site/a.json"), parseAgidIndex(index.byteInputStream()))
        fun event(type: String, hash: String) = """{"file_type":["$type"],"malware":"BTMob","ioc_list":{"sha256":["$hash"]}}"""
        val map = HashMap<String, String>()
        parseAgid("""{"1":${event("apk", "a".repeat(64))},"2":${event("exe", "b".repeat(64))}}""".byteInputStream(), map)
        assertEquals(mapOf("f:" + "A".repeat(64) to "BTMob"), map)
    }

    @Test
    fun mvtIndexStaysOnGitHub() {
        fun entry(owner: String, path: String) =
            "  -\n    type: github\n    name: X\n    github:\n      owner: $owner\n      repo: r\n      branch: main\n      path: $path\n"
        val index = "indicators:\n" + entry("mvt-project", "a/b.stix2") + entry("AssoEchap", "c.stix2") +
            entry("x", "../../evil") + entry("x@evil.example", "d")
        assertEquals(listOf("https://raw.githubusercontent.com/mvt-project/r/main/a/b.stix2"), parseMvtIndex(index.byteInputStream()))
    }

    @Test
    fun savedCopyIsTheSame() {
        val file = File.createTempFile("table", null)
        try {
            Table(
                3,
                v4 = RangesBuilder().apply { add(5, 9, 0) }.build(),
                v6 = RangesBuilder().apply { add(Long.MIN_VALUE, Long.MAX_VALUE, 1) }.build(),
                names = listOf("Caf\u00e9", "B"),
                hashes = longArrayOf(-1, 4),
                map = mapOf("k" to "v"),
            ).write(file)
            val t = Table.read(file)
            assertEquals(3, t.entries)
            assertEquals("Caf\u00e9", t.rangeName(Ip(false, 9)))
            assertNull(t.rangeName(Ip(false, 10)))
            assertEquals("B", t.rangeName(Ip(true, 0)))
            assertEquals(listOf(-1L, 4L), t.hashes.toList())
            assertEquals(mapOf("k" to "v"), t.map)
        } finally {
            file.delete()
        }
    }

    @Test
    fun tooLargeDownloadStops() {
        assertThrows(BadList::class.java) { Capped("12345".byteInputStream(), 4).readBytes() }
        assertEquals(5, Capped("12345".byteInputStream(), 5).readBytes().size)
    }

    @Test
    fun addresses() {
        val urls = SOURCES.first { it.info.id == COUNTRY }.urls(LocalDate.of(2027, 1, 1))
        assertEquals("https://download.db-ip.com/free/dbip-country-lite-2027-01.csv.gz", urls[0])
        assertEquals("https://download.db-ip.com/free/dbip-country-lite-2026-12.csv.gz", urls[1])
        assertTrue(SOURCES.flatMap { it.urls(LocalDate.of(2027, 1, 1)) }.all { it.startsWith("https://") })
    }

    @Test
    fun notFree() {
        assertTrue(lists.isNotFree("KP") && lists.isNotFree("HK"))
        assertFalse(lists.isNotFree("US") || lists.isNotFree("??"))
    }
}
