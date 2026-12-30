package org.netcheck.app.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.netcheck.app.core.AdBlocking
import org.netcheck.app.core.ListSource
import org.netcheck.app.core.Lists
import org.netcheck.app.core.Risk
import org.netcheck.app.core.RiskReason
import org.netcheck.app.core.SpamInfo

private object FakeLists : Lists {
    override val sources = MutableStateFlow(emptyList<ListSource>())
    override val updating = MutableStateFlow(false)
    override fun start(context: Context) = Unit
    override suspend fun updateNow() = Unit
    override fun country(ip: String) = if (ip == "9.9.9.9") "??" else "CN"
    override fun owner(ip: String): String? = null
    override fun tracker(host: String) = "Ads".takeIf { host == "ads.example.com" }
    override fun badServer(hostOrIp: String) = if (hostOrIp == "family.example.com") "FamilyTool (watchware)" else "List".takeIf { hostOrIp == "ads.example.com" || hostOrIp == "192.168.1.1" }
    override fun riskyAddress(ip: String) = false
    override fun listsWith(host: String) = emptyList<String>()
    override fun isNotFree(country: String) = country == "CN"
    override fun countryName(country: String) = country
    override fun spywareApp(pkg: String, certificates: List<String>): String? = null
    override fun malwareFile(sha256: String): String? = null
    override fun trackerLibrary(className: String): String? = null
    override fun spam(e164: String): SpamInfo? = null
}

class DataTest {
    private val all = Rules(
        ownUid = 10001, blockMalware = true, blockTrackers = true, blockUnencrypted = true, blockedUids = setOf(10002),
        noWifiUids = setOf(10002, 10003), noMobileUids = setOf(10004), countries = mapOf("CN" to "China"), servers = setOf("example.com"),
    )

    private fun Rules.reason(
        uid: Int = 10005, ip: String = "1.2.3.4", port: Int = 80, host: String? = "ads.example.com", wifi: Boolean = true,
    ) = decide(uid, ip, port, host, wifi, FakeLists).reason

    @Test fun familyTrackingServersAreNotBlocked() =
        assertNull(Rules(ownUid = 1, blockMalware = true).reason(host = "family.example.com"))

    @Test fun hiddenNamesOverQuicAreBlockedWithAds() {
        val rules = Rules(ownUid = 1, blockTrackers = true)
        fun allowed(rules: Rules, host: String? = null, ip: String = "1.2.3.4", protocol: Int = 17) =
            rules.decide(10005, ip, 443, host, true, FakeLists, protocol).allow
        assertFalse(allowed(rules))
        assertTrue(allowed(rules, host = "good.example.com"))
        assertTrue(allowed(rules, protocol = 6))
        assertTrue(allowed(rules, ip = "192.168.1.5"))
        assertTrue(allowed(rules.copy(trackerExceptionUids = setOf(10005))))
        assertTrue(allowed(Rules(ownUid = 1)))
    }

    @Test fun unnamedTrafficIsBlockedNextToBlockedApps() {
        fun allowed(rules: Rules, uid: Int = -1, wifi: Boolean = true) =
            rules.decide(uid, "9.9.9.9", 0, null, wifi, FakeLists, 1).allow
        assertTrue(allowed(Rules(ownUid = 1)))
        val blocked = Rules(ownUid = 1, blockedUids = setOf(10002))
        assertFalse(allowed(blocked))
        assertTrue(allowed(blocked, uid = 10003))
        assertTrue(allowed(blocked.copy(blockingOn = false)))
        val noWifi = Rules(ownUid = 1, noWifiUids = setOf(10002))
        assertFalse(allowed(noWifi))
        assertTrue(allowed(noWifi, wifi = false))
        assertTrue(noWifi.isAppBlocked(10002, true))
        assertFalse(noWifi.isAppBlocked(10002, false))
        assertFalse(noWifi.isAppBlocked(-1, true))
        assertFalse(noWifi.copy(blockingOn = false).isAppBlocked(10002, true))
    }

    @Test fun answersCountForOneAppAndServer() {
        val rules = Rules(ownUid = 1, blockMalware = true, answers = mapOf(10005 to mapOf("example.com" to true, "9.9.9.9" to false)))
        assertNull(rules.reason())
        assertEquals("Known bad server: List", rules.reason(uid = 10006))
        assertEquals("Not allowed for this app: 9.9.9.9", rules.reason(ip = "9.9.9.9", host = null))
        assertEquals("Server is blocked: example.com", rules.copy(servers = setOf("example.com")).reason())
        assertEquals(true, rules.dnsAnswer(10005, "ads.example.com"))
        assertNull(rules.dnsAnswer(10006, "ads.example.com"))
        assertEquals(true, rules.dnsAnswer(-1, "ads.example.com"))
        val everyApp = rules.copy(answers = mapOf(ANY_UID to mapOf("example.com" to false)))
        assertEquals("Not allowed for this app: ads.example.com", everyApp.reason(uid = 10006))
    }

    @Test fun hiddenNamesAreJudged() {
        val rules = Rules(ownUid = 1, blockTrackers = true)
        fun reason(rules: Rules, vararg names: String) = rules.decideName(10005, names.toList(), FakeLists).reason
        val names = arrayOf("shop.example.org", "ads.example.com")
        assertNull(reason(rules, "shop.example.org", "cdn.example.org"))
        assertEquals("Ad or tracker: Ads, hidden behind this name: ads.example.com", reason(rules, *names))
        assertEquals("Known bad server: List, hidden behind this name: ads.example.com", reason(rules.copy(blockMalware = true), *names))
        assertNull(reason(rules.copy(blockingOn = false), *names))
        assertNull(reason(rules.copy(answers = mapOf(10005 to mapOf("shop.example.org" to true))), *names))
        val exempt = rules.copy(trackerExceptionUids = setOf(10007), answers = mapOf(10007 to mapOf("shop.example.org" to true)))
        fun system(lookup: Boolean) = exempt.decideName(1000, names.toList(), FakeLists, lookup).allow
        assertTrue("the lookup may be for the app with the exception", system(lookup = true))
        assertFalse("the connection is from Android itself", system(lookup = false))
        assertNull("essential", reason(rules, "www.google.com", "ads.example.com"))
    }

    @Test fun sharedAddressesStayOpen() {
        val ad = "ads.example.com"
        fun name(vararg looked: Pair<Int, String>, uid: Int = 10005, quic: Boolean = false) =
            chooseName(looked.toList(), uid, quic) { it != ad }
        assertEquals("good.org", name(10005 to ad, 10005 to "good.org"))
        assertEquals("QUIC hides which one it is", ad, name(10005 to "good.org", 10005 to ad, quic = true))
        assertEquals(ad, name(10005 to ad))
        assertNull("another app asked", name(10006 to ad))
        assertEquals("good.org", name(10006 to "good.org"))
        assertEquals("Android asked for the app", ad, name(1000 to ad))
        assertEquals("no app name", ad, name(10006 to ad, uid = -1))
        assertNull(name())
    }

    @Test fun engineNeedsSeveralSigns() {
        val clock = List(20) { it * 600_000L }
        fun points(
            server: String, times: List<Long> = listOf(0), sent: Long = 0, named: Boolean = true,
            notFree: Boolean = false, plain: Boolean = false, address: Boolean = false, app: Boolean = false,
        ) = guess(ServerUse(Contacts("a", server, named, times), Unseen("a", sent, 0), notFree, plain, address), "A", 1, app)?.points
        assertNull("name only", points("ads.example.org"))
        assertNull("backup app", points("backup.example.org", clock, 50_000_000))
        assertEquals(60, points("ads.example.org", clock))
        assertEquals(60, points("8e15.com", sent = 50_000_000))
        assertEquals(75, points("backup.example.org", clock, 50_000_000, app = true))
        assertEquals(60, points("1.2.3.4", clock, named = false, notFree = true))
        assertNull("protected", points("ads.zalo.me", clock, 50_000_000, app = true))
        assertEquals(100, points("ads.example.org", clock, 50_000_000, notFree = true, plain = true, address = true, app = true))
        assertTrue(hasAdWord("ads2.example.com"))
        assertFalse(hasAdWord("uploads.example.com"))
        listOf("8e15.com", "a.123gov22.com", "x1y2.com.vn").forEach { assertTrue(it, looksMadeUp(it)) }
        listOf("163.com", "llvn07.com", "s3-1-w.example.com", "web24.com", "localhost").forEach { assertFalse(it, looksMadeUp(it)) }
        assertTrue(engineLearns(0, 5))
        assertTrue(engineLearns(1, LEARN_MS))
        assertFalse(engineLearns(1, LEARN_MS + 1))
    }

    @Test fun suspiciousDownloads() {
        val rules = Rules(ownUid = 1, blockDownloads = true, storeUids = setOf(10007), answers = mapOf(10008 to mapOf("new.example" to true)))
        val installers = mapOf(10005 to setOf("old.example"), 10008 to emptySet())
        fun allowed(uid: Int, host: String, program: Boolean = false, ip: String = "1.2.3.4") =
            rules.decideDownload(uid, ip, host, program, installers).allow
        assertFalse(allowed(10005, "new.example"))
        assertTrue(allowed(10005, "old.example"))
        assertTrue("answered", allowed(10008, "new.example"))
        assertTrue("cannot install apps", allowed(10006, "new.example"))
        assertFalse(allowed(10006, "new.example", program = true))
        assertTrue("store", allowed(10007, "new.example", program = true))
        assertTrue("home network", allowed(10005, "new.example", program = true, ip = "192.168.1.5"))
        assertTrue(rules.copy(blockDownloads = false).decideDownload(10006, "1.2.3.4", null, true, installers).allow)
    }

    @Test fun policyOrder() {
        assertNull(all.reason(uid = 10001))
        assertNull(all.copy(blockingOn = false).reason(uid = 10002))
        assertEquals("App is blocked", all.reason(uid = 10002, port = 53))
        assertEquals("App is blocked", all.reason(uid = 10002))
        assertEquals("App is blocked on Wi-Fi", all.reason(uid = 10003))
        assertEquals("App is blocked on mobile data", all.reason(uid = 10004, wifi = false))
        assertEquals("Country is blocked: China", all.reason())
        assertEquals("Server is blocked: example.com", all.reason(ip = "9.9.9.9"))
        val noServer = all.copy(countries = emptyMap(), servers = emptySet())
        assertEquals("Known bad server: List", noServer.reason())
        val noMalware = noServer.copy(blockMalware = false)
        assertEquals("Ad or tracker: Ads", noMalware.reason())
        val noTrackers = noMalware.copy(blockTrackers = false)
        assertEquals("Unencrypted connection", noTrackers.reason())
        assertNull(noTrackers.reason(port = 443))
        assertEquals("Ad or tracker: Ads", noTrackers.copy(trackerExceptionUids = setOf(10005)).reason(port = 443))
    }

    @Test fun adBlockingPerApp() {
        val chosen = AppChoice(blockTrackers = true)
        val allowed = AppChoice(allowAds = true)
        fun blocked(mode: AdBlocking) = listOf(AppChoice(), chosen, allowed).map { it.blocksAds(mode) }
        assertEquals(listOf(false, false, false), blocked(AdBlocking.OFF))
        assertEquals(listOf(true, true, false), blocked(AdBlocking.ALL))
        assertEquals(listOf(false, true, false), blocked(AdBlocking.CHOSEN))

        val off = Rules(ownUid = 1)
        assertNull(off.reason())
        assertFalse(off.blocksAdNames(10005))
        val everyApp = off.copy(blockTrackers = true)
        assertEquals("Ad or tracker: Ads", everyApp.reason())
        assertTrue(everyApp.blocksAdNames(-1))
        val oneAllowed = everyApp.copy(trackerExceptionUids = setOf(10005))
        assertNull(oneAllowed.reason())
        assertEquals("Ad or tracker: Ads", oneAllowed.reason(uid = 10006))
        assertFalse(oneAllowed.blocksAdNames(-1))
        assertFalse(oneAllowed.blocksAdNames(10005))
        assertTrue(oneAllowed.blocksAdNames(10006))
        val oneChosen = off.copy(trackerExceptionUids = setOf(10005))
        assertEquals("Ad or tracker: Ads", oneChosen.reason())
        assertNull(oneChosen.reason(uid = 10006))
        assertFalse(oneChosen.blocksAdNames(-1))
        assertTrue(oneChosen.blocksAdNames(10005))
        assertFalse(oneChosen.blocksAdNames(10006))
    }

    @Test fun localAddressesSkipCountryAndIpLists() {
        assertNull(all.reason(ip = "192.168.1.1", port = 443, host = null))
        listOf("10.0.0.1", "172.31.0.1", "100.64.0.1", "::1", "fd00::1", "fe80::1", "::ffff:192.168.0.1").forEach { assertTrue(it, isLocal(it)) }
        listOf("172.32.0.1", "8.8.8.8", "2001:db8::1", "::ffff:8.8.8.8").forEach { assertFalse(it, isLocal(it)) }
    }

    @Test fun serverRuleCoversSubdomainsOnly() {
        val servers = setOf("example.com")
        assertEquals("example.com", matchServer("example.com", servers))
        assertEquals("example.com", matchServer("A.b.Example.com.", servers))
        assertNull(matchServer("notexample.com", servers))
        assertNull(matchServer("com", servers))
    }

    @Test fun csvStopsFormulasAndQuotes() {
        listOf("=1", "+1", "-1", "@a").forEach { assertEquals("'$it", csvCell(it)) }
        assertEquals("\"'=A(\"\"x\"\",1)\"", csvCell("=A(\"x\",1)"))
        assertEquals("plain,,\"a\nb\"\r\n", csvLine(listOf("plain", null, "a\nb")))
    }

    @Test fun likeSearchTreatsWildcardsAsText() = assertEquals("%50\\%\\_\\\\%", likeContains("50%_\\"))

    @Test fun riskFromTrafficAndScannerTrackers() {
        fun risk(country: String, blocked: Boolean = false, unencrypted: Int = 0, libraries: String = ""): Risk {
            val uses = listOf(Use("a", country, "Ads", blocked, 1, if (blocked) 0 else 5, 5, unencrypted))
            val trackers = mergeTrackers(uses, listOf(RiskReason(RiskReason.Kind.TRACKER, "Trackers", libraries)))
            return riskOf(trafficReasons(uses, trackers, { it == "CN" }, { it }, { "$it B" }))
        }
        assertEquals(Risk.HIGH, risk("CN"))
        assertEquals(Risk.NONE, risk("CN", blocked = true))
        assertEquals(Risk.WATCH, risk("US", unencrypted = 1))
        assertEquals(Risk.NONE, risk("US", libraries = "ads, B"))
        assertEquals(Risk.WATCH, risk("US", libraries = "B, C"))
    }
}
