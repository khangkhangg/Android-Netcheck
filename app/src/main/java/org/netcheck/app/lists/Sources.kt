package org.netcheck.app.lists

import org.netcheck.app.core.ListSource
import java.io.InputStream
import java.net.URLEncoder
import java.time.LocalDate
import java.time.format.DateTimeFormatter

internal const val COUNTRY = "country"
internal const val OWNER = "owner"
internal const val SPAM = "spam"
internal const val SPAM_US = "spam_us"
internal const val SPAM_DE = "spam_de"
internal const val SPAM_TR = "spam_tr"
internal const val SPAM_CL = "spam_cl"

/** Spam lists, best first, with the name shown for a match. Only counted US complaints may block a call. */
internal val SPAM_LISTS = mapOf(
    SPAM to "FCC complaints", SPAM_US to "FTC complaints", SPAM_DE to "German regulator",
    SPAM_TR to "Turkish spam list", SPAM_CL to "Chilean spam list",
)
internal const val TRACKERS = "trackers"
internal const val TRACKERS_VN = "trackers_vn"
internal const val TRACKER_NAMES = "tracker_names"
internal const val TRACKER_CODE = "tracker_code"
internal const val SPYWARE = "spyware"
internal const val SPYWARE_MVT = "spyware_mvt"
internal const val ANDRODR = "androdr"
internal const val ESET = "eset"
internal const val MALVORA = "malvora"
internal const val ANTIDOT = "antidot"
internal const val LOANS = "loans"
internal const val AGID = "agid"
internal const val LOOKOUT = "lookout"
internal const val VOLEXITY = "volexity"
internal const val TALOS = "talos"

/** Lists that name apps, best first. */
internal val APP_LISTS = listOf(SPYWARE, SPYWARE_MVT, ANDRODR, ESET, MALVORA, ANTIDOT, AGID, LOOKOUT, VOLEXITY, TALOS, LOANS)
internal const val SERVERS = "servers"
internal const val SERVERS_PL = "servers_pl"
internal const val SERVERS_TW = "servers_tw"
internal const val SERVERS_VN = "servers_vn"
internal const val NETWORKS = "networks"
internal const val ADDRESSES = "addresses"

/**
 * [urls] are tried in order when the site answers "not found". [monthly] files never change once published.
 * [linked] lists pull in more files, so an unchanged first file does not mean an unchanged list.
 * [days] is how often to check.
 */
internal class Source(
    val info: ListSource,
    maxMb: Int,
    val minEntries: Int,
    val urls: (LocalDate) -> List<String>,
    val monthly: Boolean = false,
    val linked: Boolean = false,
    val days: Int = 1,
    val parse: (input: InputStream, fetch: (String) -> InputStream?) -> Table,
) {
    val maxBytes = maxMb * 1_000_000L
}

private fun info(id: String, name: String, purpose: String, url: String, license: String) =
    ListSource(id = id, name = name, purpose = purpose, url = url, license = license, entries = 0, updated = 0L, error = null)

private fun raw(path: String): (LocalDate) -> List<String> = { listOf("https://raw.githubusercontent.com/$path") }

/** GitHub suspended this author's account in December 2026, and these are the author's own copies. */
private fun hagezi(path: String): (LocalDate) -> List<String> = {
    listOf("https://gitlab.com/hagezi/mirror/-/raw/main", "https://codeberg.org/hagezi/mirror2/raw/branch/main")
        .map { "$it/dns-blocklists/$path" }
}

private fun dbIp(kind: String): (LocalDate) -> List<String> = { today ->
    listOf(today, today.minusMonths(1)).map {
        "https://download.db-ip.com/free/dbip-$kind-lite-${it.format(DateTimeFormatter.ofPattern("yyyy-MM"))}.csv.gz"
    }
}

/** The FCC site refuses phones in Vietnam. .github/workflows/fcc.yml runs the same query every day. */
private fun fcc(today: LocalDate): List<String> {
    val query = listOf(
        "\$select" to "caller_id_number,count(*) as n,max(issue_date) as last",
        "\$where" to "issue_date > '${today.minusYears(2)}' and issue_date <= '$today' and caller_id_number is not null",
        "\$group" to "caller_id_number",
        "\$having" to "count(*) >= 3",
        "\$order" to "n DESC",
        "\$limit" to "50000",
    ).joinToString("&") { (k, v) -> URLEncoder.encode(k, "UTF-8") + "=" + URLEncoder.encode(v, "UTF-8") }
    return listOf(
        "https://raw.githubusercontent.com/khangkhangg/Android-Netcheck/data/fcc.json",
        "https://opendata.fcc.gov/resource/vakf-fz8e.json?$query",
    )
}

private const val ANDRODR_DATA = "android-sigma-rules/rules/main/ioc-data"
private const val ESET_DATA = "eset/malware-ioc/master"

/** The folders of ESET's research that cover Android. */
private val ESET_FOLDERS = listOf(
    "spyloan", "aridspy", "darkswordbroker_ghostbroker", "callphantom", "evilvideo", "ghostchat", "gravityrat", "gref", "kamran",
    "ngate", "promptspy", "prospytospy", "pwa_phishing", "scarcruft", "tzrat", "vajraspy", "thewizards", "virtual_invaders",
)

/** The Android files of Lookout that list SHA-256. The others only have SHA-1, which the scan does not compute. */
private const val LOOKOUT_DATA = "lookout/threat-intelligence/HEAD"
private val LOOKOUT_FILES = listOf(
    "2024/guardzoo_july_2024.csv", "2024/bonespy_dec_2024.csv", "2024/plaingnome_dec_2024.csv", "2025/kospy_march_2025.json",
)

internal val SOURCES = listOf(
    Source(
        info(SPYWARE, "Echap stalkerware indicators", "Finds spyware apps", "https://github.com/AssoEchap/stalkerware-indicators", "CC BY 4.0"),
        maxMb = 15, minEntries = 1000, urls = raw("AssoEchap/stalkerware-indicators/master/generated/stalkerware.stix2"),
    ) { input, _ ->
        val map = parseStix(input)
        Table(map.size, map = map)
    },
    Source(
        info(SPYWARE_MVT, "MVT indicators", "Finds government spyware", "https://github.com/mvt-project/mvt-indicators", "MIT, Amnesty files CC BY 2.0"),
        maxMb = 15, minEntries = 1000, urls = raw("mvt-project/mvt-indicators/main/indicators.yaml"), linked = true,
    ) { input, fetch ->
        val map = HashMap<String, String>()
        for (url in parseMvtIndex(input)) {
            fetch(url)?.use { file -> for ((k, v) in parseStix(file)) map.putIfAbsent(k, v) }
        }
        Table(map.size, map = map)
    },
    Source(
        info(ANDRODR, "AndroDR rules", "Finds spyware and malware apps", "https://github.com/android-sigma-rules/rules", "CC BY 4.0"),
        maxMb = 10, minEntries = 200, urls = raw("$ANDRODR_DATA/package-names.yml"), linked = true,
    ) { input, fetch ->
        val map = HashMap<String, String>()
        parseAndroDr(input, "p:", map)
        for ((file, kind) in listOf("cert-hashes" to "c:", "malware-hashes" to "f:")) {
            fetch("https://raw.githubusercontent.com/$ANDRODR_DATA/$file.yml")?.use { parseAndroDr(it, kind, map) }
        }
        Table(map.size, map = map)
    },
    Source(
        info(ESET, "ESET research", "Finds malware and bad loan apps", "https://github.com/eset/malware-ioc", "BSD-2-Clause"),
        maxMb = 5, minEntries = 50, urls = raw("$ESET_DATA/${ESET_FOLDERS[0]}/samples.sha256"), linked = true,
    ) { input, fetch ->
        val map = HashMap<String, String>()
        parseHashes(input, "malware found by ESET", map)
        for (folder in ESET_FOLDERS.drop(1)) {
            fetch("https://raw.githubusercontent.com/$ESET_DATA/$folder/samples.sha256")?.use { parseHashes(it, "malware found by ESET", map) }
        }
        Table(map.size, map = map)
    },
    Source(
        info(MALVORA, "MALVORA", "Finds Persian language malware", "https://github.com/hregy/malvora", "CC BY 4.0"),
        maxMb = 5, minEntries = 50, urls = raw("hregy/malvora/main/iocs/samples_sha256.csv"),
    ) { input, _ -> HashMap<String, String>().let { parseHashes(input, "Persian malware", it); Table(it.size, map = it) } },
    Source(
        info(ANTIDOT, "PRODAFT AntiDot", "Finds AntiDot bank malware", "https://github.com/prodaft/malware-ioc", "MIT"),
        maxMb = 5, minEntries = 50, urls = raw("prodaft/malware-ioc/master/AntiDot/README.md"),
    ) { input, _ -> HashMap<String, String>().let { parseHashes(input, "AntiDot", it); Table(it.size, map = it) } },
    Source(
        info(LOANS, "LoanWatch", "Finds loan apps reported to a regulator", "https://github.com/marshalwahlexyz1/-The-Cost-of-Convenience-Identifying-Analyzing-and-Mitigating-Predatory-Loan-Applications-on-Android", "MIT"),
        maxMb = 5, minEntries = 50,
        urls = raw("marshalwahlexyz1/-The-Cost-of-Convenience-Identifying-Analyzing-and-Mitigating-Predatory-Loan-Applications-on-Android/HEAD/loanwatch/data/registries.json"),
    ) { input, _ -> parseLoans(input) },
    Source(
        info(AGID, "CERT-AGID", "Finds malware seen in Italy", "https://cert-agid.gov.it", "CC BY 4.0"),
        maxMb = 5, minEntries = 5, linked = true, days = 7,
        urls = { listOf("https://cert-agid.gov.it/wp-json/wp/v2/media?search=json&per_page=100&orderby=date") },
    ) { input, fetch ->
        val map = HashMap<String, String>()
        for (url in parseAgidIndex(input)) fetch(url)?.use { parseAgid(it, map) }
        Table(map.size, map = map)
    },
    Source(
        info(LOOKOUT, "Lookout", "Finds government spyware", "https://github.com/lookout/threat-intelligence", "Apache-2.0"),
        maxMb = 5, minEntries = 40, urls = raw("$LOOKOUT_DATA/${LOOKOUT_FILES[0]}"), linked = true, days = 7,
    ) { input, fetch ->
        val map = HashMap<String, String>()
        parseHashes(input, "spyware found by Lookout", map)
        for (file in LOOKOUT_FILES.drop(1)) {
            fetch("https://raw.githubusercontent.com/$LOOKOUT_DATA/$file")?.use { parseHashes(it, "spyware found by Lookout", map) }
        }
        Table(map.size, map = map)
    },
    Source(
        info(VOLEXITY, "Volexity", "Finds spyware aimed at Uyghurs and Tibetans", "https://github.com/volexity/threat-intel", "BSD-2-Clause"),
        maxMb = 5, minEntries = 100, urls = raw("volexity/threat-intel/HEAD/2023/2023-09-22%20EvilBamboo/indicators/iocs.csv"),
    ) { input, _ -> HashMap<String, String>().let { parseHashes(input, "EvilBamboo spyware", it); Table(it.size, map = it) } },
    Source(
        info(TALOS, "Cisco Talos", "Finds Arid Viper spyware", "https://github.com/Cisco-Talos/IOCs", "CC0"),
        maxMb = 5, minEntries = 10, urls = raw("Cisco-Talos/IOCs/HEAD/2023/10/arid-viper-mobile-spyware.txt"),
    ) { input, _ -> HashMap<String, String>().let { parseHashes(input, "Arid Viper spyware", it); Table(it.size, map = it) } },
    Source(
        info(COUNTRY, "DB-IP country", "Shows the country of each server", "https://db-ip.com", "CC BY 4.0"),
        maxMb = 100, minEntries = 300_000, urls = dbIp("country"), monthly = true,
    ) { input, _ -> parseCountries(input) },
    Source(
        info(OWNER, "DB-IP network owner", "Shows who runs each server", "https://db-ip.com", "CC BY 4.0"),
        maxMb = 100, minEntries = 200_000, urls = dbIp("asn"), monthly = true,
    ) { input, _ -> parseOwners(input) },
    Source(
        info(TRACKERS, "HaGeZi pro", "Finds ad and tracker servers", "https://gitlab.com/hagezi/mirror", "GPL-3.0"),
        maxMb = 15, minEntries = 20_000, urls = hagezi("wildcard/pro-onlydomains.txt"),
    ) { input, _ -> parseDomains(input) },
    Source(
        info(TRACKERS_VN, "hostsVN", "Finds ad servers in Vietnam", "https://github.com/bigdargon/hostsVN", "MIT"),
        maxMb = 5, minEntries = 500, urls = raw("bigdargon/hostsVN/master/option/hosts-VN"),
    ) { input, _ -> parseDomains(input) { it.removePrefix("0.0.0.0 ") } },
    Source(
        info(TRACKER_NAMES, "AdGuard companies", "Names the company behind a tracker", "https://github.com/AdguardTeam/companiesdb", "CC BY-SA 4.0"),
        maxMb = 5, minEntries = 1000, urls = raw("AdguardTeam/companiesdb/main/dist/trackers.json"),
    ) { input, _ -> parseTrackerNames(input) },
    Source(
        info(TRACKER_CODE, "IzzyOnDroid libraries", "Finds trackers inside apps", "https://gitlab.com/IzzyOnDroid/repo", "GPL-2.0 or later"),
        maxMb = 5, minEntries = 80, urls = { listOf("https://gitlab.com/IzzyOnDroid/repo/-/raw/master/lib/libsmali.jsonl") },
    ) { input, _ -> parseLibraries(input) },
    Source(
        info(SERVERS, "HaGeZi threat feed", "Finds suspicious servers", "https://gitlab.com/hagezi/mirror", "GPL-3.0"),
        maxMb = 30, minEntries = 50_000, urls = hagezi("wildcard/tif.medium-onlydomains.txt"),
    ) { input, _ -> parseDomains(input) },
    Source(
        info(SERVERS_PL, "CERT Polska", "Finds scam sites", "https://cert.pl/en/warning-list/", "Free for any use"),
        maxMb = 20, minEntries = 20_000, urls = { listOf("https://hole.cert.pl/domains/v2/domains.txt") },
    ) { input, _ -> parseDomains(input) },
    Source(
        info(SERVERS_TW, "Taiwan police", "Finds scam sites", "https://data.gov.tw/en/datasets/176455", "Open Government Data License, Taiwan"),
        maxMb = 30, minEntries = 50_000, days = 7,
        urls = { listOf("https://opdadm.moi.gov.tw/api/v1/no-auth/resource/api/dataset/29E8E643-88ED-4952-B21E-BD42A3B7108C/resource/0DF5484C-F095-4E6E-BC4A-7978C45C9A88/download") },
    ) { input, _ -> parseDomains(input) { it.split(',', limit = 3).getOrElse(1) { "" } } },
    Source(
        info(SERVERS_VN, "hostsVN threat", "Finds scam and malware sites in Vietnam", "https://github.com/bigdargon/hostsVN", "MIT"),
        maxMb = 5, minEntries = 1000, urls = raw("bigdargon/hostsVN/master/extensions/threat/hosts"),
    ) { input, _ -> parseDomains(input) { it.removePrefix("0.0.0.0 ") } },
    Source(
        info(ADDRESSES, "HaGeZi threat addresses", "Asks about dangerous addresses", "https://gitlab.com/hagezi/mirror", "GPL-3.0"),
        maxMb = 5, minEntries = 5000, urls = hagezi("ips/tif.txt"),
    ) { input, _ -> parseAddresses(input) },
    Source(
        info(NETWORKS, "Spamhaus DROP", "Finds networks run by criminals", "https://www.spamhaus.org/drop/terms/", "Free with credit, (c) The Spamhaus Project"),
        maxMb = 2, minEntries = 300, urls = { listOf("https://www.spamhaus.org/drop/drop_v4.json") },
    ) { input, _ -> parseDrop(input) },
    Source(
        info(SPAM, "FCC complaints", "Finds spam callers", "https://opendata.fcc.gov/d/vakf-fz8e", "US government work"),
        maxMb = 10, minEntries = 100, urls = ::fcc,
    ) { input, _ -> parseSpam(input) },
    Source(
        info(SPAM_US, "FTC complaints", "Finds spam callers in the US", "https://github.com/usacallerlookup/ftc-robocall-dataset", "CC0"),
        maxMb = 60, minEntries = 1000, urls = raw("usacallerlookup/ftc-robocall-dataset/main/data/ftc-complaints-by-number.csv.gz"),
    ) { input, _ -> parseFtc(input) },
    Source(
        info(SPAM_DE, "Bundesnetzagentur", "Finds spam callers in Germany", "https://www.bundesnetzagentur.de/DE/Vportal/TK/Aerger/Aktuelles/Ma%C3%9Fnahmen/start_RM.html", "CC BY-ND 4.0"),
        maxMb = 5, minEntries = 50, urls = { listOf("https://www.bundesnetzagentur.de/DE/Vportal/TK/Aerger/Aktuelles/Ma%C3%9Fnahmen/start_RM.html") },
    ) { input, _ -> parseGermanSpam(input) },
    Source(
        info(SPAM_TR, "Turkish Spam Numbers", "Finds spam callers in Turkey", "https://github.com/symbuzzer/Turkish-Spam-Numbers", "GPL-3.0"),
        maxMb = 2, minEntries = 50, urls = raw("symbuzzer/Turkish-Spam-Numbers/main/numbers"),
    ) { input, _ -> parseNumbers(input, "TR") },
    Source(
        info(SPAM_CL, "SpamChile", "Finds spam callers in Chile", "https://github.com/racuna/SpamChile", "GPL-2.0"),
        maxMb = 2, minEntries = 100, urls = raw("racuna/SpamChile/main/ChileSpam.csv"),
    ) { input, _ -> parseNumbers(input, "CL") },
)

/** Ad servers that the public lists missed on top websites in December 2026. docs/SOURCES.md tells how they were chosen. */
internal val EXTRA_ADS = setOf(
    // Betting sites and link shorteners behind the banners on guphim.cfd.
    "123gov22.com",
    "8e15.com",
    "8i17.com",
    "8m10.com",
    "bitlyvnm.com",
    "bittyvn.com",
    "bityvnn.com",
    "llvn07.com",
    "tinyurlvi.com",
    // Ad and tracking servers.
    "ads.tiktokw.eu",
    "analytics.tiktokw.eu",
    "auto-cdn.likr.com.tw",
    "bannervietlott.giaminhmedia.vn",
    "c.amazon-adsystem.com",
    "capi.connatix.com",
    "casale-match.dotomi.com",
    "cdn-magiclinks.trackonomics.net",
    "cdn.fusion-platform.com",
    "cookies.nextmillmedia.com",
    "d2r1yp2w7bby2u.cloudfront.net",
    "dsp.orangeclickmedia.com",
    "dt.adsafeprotected.com",
    "ezojs.com",
    "g.ezoic.net",
    "googletagservices.com",
    "log.quora.com",
    "maestro-ae1.tps.dv.tech",
    "match.sync.ad.cpe.dotomi.com",
    "micro.rubiconproject.com",
    "omnitagjs.com",
    "p16-ttam-sg.ibyteimg.com",
    "p16-ttam-va.ibyteimg.com",
    "p16-ttam-va.tiktokcdn.com",
    "p16-ttam.tiktokcdn-us.com",
    "p19-ttam-sg.ibyteimg.com",
    "p19-ttam-va.ibyteimg.com",
    "p19-ttam-va.tiktokcdn.com",
    "p19-ttam.tiktokcdn-us.com",
    "pool.liftdsp.com",
    "proc.ad.cpe.dotomi.com",
    "pub.doubleverify.com",
    "server.adservingz.com",
    "sync.pmbmonetize.live",
    "text.giaminhmedia.vn",
    "trx-hub.com",
    "ugattribution-i18n.tiktokv.com",
    "ugattribution-ru.tiktokv.com",
    "ugattribution-sg.tiktokv.com",
    "ups.im-apps.net",
    "y.one.impact-ad.jp",
    "za.zdn.vn",
)

private val ESSENTIAL = listOf(
    "connectivitycheck.gstatic.com", "connectivitycheck.android.com", "clients3.google.com", "www.google.com",
    "android.clients.google.com", "play.googleapis.com", "mtalk.google.com", "time.android.com", "dns.google",
    "download.db-ip.com", "opendata.fcc.gov", "raw.githubusercontent.com", "gitlab.com", "codeberg.org", "www.spamhaus.org",
)

/** List entries for an essential host, or for a parent of one such as google.com, are ignored. */
internal val NEVER_FLAG: Set<String> = ESSENTIAL.flatMap { host -> generateSequence(host, ::parentDomain).toList() }.toHashSet()

internal fun parentDomain(host: String): String? = host.substringAfter('.', "").ifEmpty { null }

/** Sign-in, payment, message and phone services. The engine never asks about these or their subdomains. */
internal val PROTECTED = setOf(
    // Sign-in and phone services
    "google.com", "googleapis.com", "gstatic.com", "android.com", "gvt1.com", "gvt2.com", "apple.com", "icloud.com",
    "microsoft.com", "microsoftonline.com", "live.com", "office.com", "office365.com", "outlook.com", "windows.net",
    "okta.com", "auth0.com", "amazon.com", "a2z.com", "amazonaws.com", "github.com", "samsung.com", "lge.com",
    "lgthinq.com", "lgeapi.com", "tailscale.com", "facebook.com", "instagram.com", "vneid.gov.vn", "gov.vn",
    // Payments and banks
    "paypal.com", "stripe.com", "stripe.network", "visa.com", "mastercard.com", "braintreegateway.com", "adyen.com",
    "momo.vn", "vnpay.vn", "vnpayment.vn", "zalopay.vn", "viettelpay.vn", "shopeepay.vn", "napas.com.vn",
    "vietcombank.com.vn", "techcombank.com.vn", "bidv.com.vn", "vietinbank.vn", "agribank.com.vn", "mbbank.com.vn",
    "acb.com.vn", "vpbank.com.vn", "tpb.vn", "sacombank.com.vn", "vib.com.vn", "hdbank.com.vn", "ocb.com.vn",
    // Messages and calls
    "whatsapp.com", "whatsapp.net", "messenger.com", "telegram.org", "t.me", "signal.org", "zalo.me", "zaloapp.com",
    "zadn.vn", "viber.com", "line.me", "naver.jp", "line-apps.com", "wechat.com", "discord.com", "discord.gg", "discordapp.com",
    "discord.media", "skype.com", "zoom.us", "slack.com", "slack-msgs.com",
)

/** Freedom House 2025 "Not free", plus Hong Kong and Macao. */
internal val NOT_FREE = (
    "AF DZ AO AZ BH BY BN BF BI KH CM CF TD CN CG CU CD DJ EG GQ ER SZ ET GA GN HT IR IQ KZ KW KG LA LY ML MM NI NE KP " +
        "OM QA RU RW SA SO SS SD SY TJ TZ TH TR TM UG AE UZ VE VN EH YE ZW HK MO"
    ).split(' ').toHashSet()
