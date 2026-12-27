package org.netcheck.app.lists

import com.google.i18n.phonenumbers.NumberParseException
import com.google.i18n.phonenumbers.PhoneNumberUtil
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.InputStream

internal const val UNKNOWN_COUNTRY = "??"

/** DB-IP rows: first address, last address, country code. */
internal fun parseCountries(input: InputStream) = parseRanges(input) { code ->
    when {
        code == "ZZ" -> UNKNOWN_COUNTRY
        code.length == 2 && code.all { it in 'A'..'Z' } -> code
        else -> null
    }
}

/** DB-IP rows: first address, last address, network number, owner name in quotes when needed. */
internal fun parseOwners(input: InputStream) = parseRanges(input) { rest ->
    rest.substringAfter(',', "").removeSurrounding("\"").replace("\"\"", "\"").clean()
}

private fun parseRanges(input: InputStream, name: (String) -> String?): Table {
    val v4 = RangesBuilder()
    val v6 = RangesBuilder()
    val ids = LinkedHashMap<String, Int>()
    var rows = 0
    input.bufferedReader().forEachLine { line ->
        val parts = line.split(',', limit = 3)
        if (parts.size < 3) return@forEachLine
        val from = parseIp(parts[0]) ?: return@forEachLine
        val to = parseIp(parts[1]) ?: return@forEachLine
        val label = name(parts[2]) ?: return@forEachLine
        if (from.v6 != to.v6) return@forEachLine
        val target = if (from.v6) v6 else v4
        target.add(from.value, to.value, ids.getOrPut(label) { ids.size })
        rows++
    }
    return Table(rows, v4.build(), v6.build(), ids.keys.toList())
}

/** FCC rows: number as people typed it, count of complaints, day of the last one. */
internal fun parseSpam(input: InputStream): Table {
    val phones = PhoneNumberUtil.getInstance()
    val map = HashMap<String, String>()
    for (row in JSONArray(input.text()).objects()) {
        val number = try {
            phones.parse(row.optString("caller_id_number"), "US")
        } catch (e: NumberParseException) {
            continue
        }
        if (number.countryCode != 1 || !phones.isValidNumber(number)) continue
        val count = row.optString("n").toIntOrNull() ?: continue
        val last = row.optString("last").take(10)
        // Two spellings can be one number. Rows come with the highest count first, so the first one stays.
        map.putIfAbsent(phones.format(number, PhoneNumberUtil.PhoneNumberFormat.E164), "$count $last")
    }
    return Table(map.size, map = map)
}

/** FTC mirror rows: number, count of complaints, 3 more columns, day of the last one. */
internal fun parseFtc(input: InputStream): Table {
    val map = HashMap<String, String>()
    input.bufferedReader().forEachLine { line ->
        val row = line.split(',', limit = 7)
        val count = row.getOrNull(1)?.toIntOrNull() ?: return@forEachLine
        if (count < 3 || row.size < 7) return@forEachLine
        map[spamNumber(row[0], "US") ?: return@forEachLine] = "$count ${row[5].take(10)}"
    }
    return Table(map.size, map = map)
}

/** One number per line, or in the first column. */
internal fun parseNumbers(input: InputStream, region: String): Table {
    val map = HashMap<String, String>()
    input.bufferedReader().forEachLine { line ->
        map[spamNumber(line.substringBefore(','), region) ?: return@forEachLine] = "0 "
    }
    return Table(map.size, map = map)
}

private val ROW = Regex("<tr[^>]*>(.*?)</tr>", RegexOption.DOT_MATCHES_ALL)
private val CELL = Regex("<td[^>]*>(.*?)</td>", RegexOption.DOT_MATCHES_ALL)
private val TAG = Regex("<[^>]+>")

/** These rows list numbers that victims dial, or fax and mail senders, not callers. */
private val NOT_CALLERS = setOf("Hacking", "Internet PopUp", "Spam-Fax", "Spam-E-Mail")

/** Bundesnetzagentur page of the last 6 months: date, numbers, kind of abuse, order. */
internal fun parseGermanSpam(input: InputStream): Table {
    val map = HashMap<String, String>()
    for (row in ROW.findAll(input.text())) {
        val cells = CELL.findAll(row.groupValues[1]).map { it.groupValues[1].replace(TAG, " ").trim() }.toList()
        if (cells.size < 4 || cells[2] in NOT_CALLERS) continue
        val day = cells[0].split('.').reversed().joinToString("-")
        for (part in cells[1].split(',')) map.putIfAbsent(spamNumber(part, "DE") ?: continue, "0 $day")
    }
    return Table(map.size, map = map)
}

/** Null for ranges such as `+5644*` and for numbers that cannot exist. */
private fun spamNumber(text: String, region: String): String? {
    val clean = text.trim()
    if (clean.length !in 6..20 || clean.any { it !in "+0123456789 -/()" }) return null
    val phones = PhoneNumberUtil.getInstance()
    return try {
        phones.parse(clean, region).takeIf(phones::isValidNumber)?.let { phones.format(it, PhoneNumberUtil.PhoneNumberFormat.E164) }
    } catch (e: NumberParseException) {
        null
    }
}

/** One domain per line, or in the part of the line that [pick] returns. */
internal fun parseDomains(input: InputStream, pick: (String) -> String = { it }): Table {
    var hashes = LongArray(1024)
    var size = 0
    input.bufferedReader().forEachLine { line ->
        val domain = pick(line).trim().lowercase()
        if (!isDomain(domain)) return@forEachLine
        if (size == hashes.size) hashes = hashes.copyOf(size * 2)
        hashes[size] = hash64(domain)
        size++
    }
    val sorted = hashes.copyOf(size)
    sorted.sort()
    return Table(size, hashes = sorted)
}

/** One IPv4 address per line. */
internal fun parseAddresses(input: InputStream): Table {
    val ips = input.bufferedReader().readLines().mapNotNull { parseIp(it.trim())?.takeIf { ip -> !ip.v6 }?.value }.distinct().sorted()
    val v4 = RangesBuilder()
    for (ip in ips) v4.add(ip, ip, 0)
    return Table(ips.size, v4.build(), names = listOf("HaGeZi"))
}

/** Spamhaus DROP: one JSON object per line, and a last line about the file itself. */
internal fun parseDrop(input: InputStream): Table {
    val ranges = input.jsonLines().mapNotNull { parseCidr(it.optString("cidr")) }.sortedBy { it.first }
    // The real list covers far less than 1/16 of all addresses. A bad one could block the whole internet.
    if (ranges.sumOf { it.last - it.first + 1 } > 1L shl 28) throw BadList("The new file blocks too many addresses, so it was not used.")
    val v4 = RangesBuilder()
    for (r in ranges) v4.add(r.first, r.last, 0)
    return Table(ranges.size, v4.build(), names = listOf("Spamhaus DROP"))
}

/** AdGuard companies: domain to the name of the service behind it. */
internal fun parseTrackerNames(input: InputStream): Table {
    val json = JSONObject(input.text())
    val trackers = json.getJSONObject("trackers")
    val domains = json.getJSONObject("trackerDomains")
    val map = HashMap<String, String>()
    for (domain in domains.keys()) {
        val name = trackers.optJSONObject(domains.optString(domain))?.optString("name")?.clean() ?: continue
        map["d:" + domain.lowercase()] = name
    }
    return Table(map.size, map = map)
}

/** IzzyOnDroid: one library per line, with its path inside the app. */
internal fun parseLibraries(input: InputStream): Table {
    val map = HashMap<String, String>()
    for (row in input.jsonLines()) {
        if (row.optString("type") != "Advertisement" && row.optString("type") != "Mobile Analytics") continue
        val name = row.optString("name").clean() ?: continue
        val path = row.optString("path").trim('/').replace('/', '.')
        if (path.isNotEmpty()) map["l:$path"] = name
    }
    return Table(map.size, map = map)
}

private val PATTERN = Regex("""\[([a-z0-9:.-]+) ?= ?'([^']+)'\]""")

// Sites of many owners share these Cloudflare addresses, so a match there means nothing.
private val SHARED = listOf("104.16.0.0/12", "172.64.0.0/13").mapNotNull(::parseCidr)

/** STIX 2 files: links each package, certificate, file hash and server to the spyware it belongs to. */
internal fun parseStix(input: InputStream): Map<String, String> {
    val objects = JSONObject(input.text()).getJSONArray("objects").objects()
    val names = HashMap<String, String>()
    val keys = HashMap<String, String>()
    for (o in objects) {
        val id = o.optString("id")
        when (o.optString("type")) {
            "malware" -> {
                val name = o.optString("name").clean() ?: continue
                names[id] = if (o.optString("description").startsWith("Watchware")) "$name (watchware)" else name
            }
            "indicator" -> {
                val (kind, value) = PATTERN.matchEntire(o.optString("pattern"))?.destructured ?: continue
                keys[id] = indicatorKey(kind, value.trim()) ?: continue
            }
        }
    }
    val map = HashMap<String, String>()
    for (o in objects) {
        if (o.optString("type") != "relationship") continue
        val key = keys[o.optString("source_ref")] ?: continue
        val name = names[o.optString("target_ref")] ?: continue
        map.putIfAbsent(key, name)
    }
    return map
}

private fun indicatorKey(kind: String, value: String): String? = when (kind) {
    "app:id" -> "p:$value"
    "app:cert.sha1", "app:cert.sha256" -> "c:" + value.uppercase()
    "file:hashes.sha256" -> "f:" + value.uppercase()
    "domain-name:value", "ipv4-addr:value" -> {
        val ip = parseIp(value)
        val domain = value.lowercase()
        when {
            ip == null -> if (isDomain(domain)) "d:$domain" else null
            ip.v6 || SHARED.any { ip.value in it } -> null
            else -> "i:${ip.value}"
        }
    }
    else -> null
}

/** AndroDR copied these from sources whose terms do not allow this app. */
private val NOT_OURS = listOf("zimperium", "malwarebazaar", "threatfox")
private val YAML = Regex("""^\s*(?:- )?(indicator|family|source|reference):\s*"?([^"]*)"?\s*$""")

/** AndroDR rules: a YAML list where every entry starts with its indicator. */
internal fun parseAndroDr(input: InputStream, kind: String, map: MutableMap<String, String>) {
    val entry = HashMap<String, String>()
    fun save() {
        val value = entry["indicator"] ?: return
        val origin = (entry["source"] + " " + entry["reference"]).lowercase()
        val name = entry["family"]?.clean() ?: "malware"
        if (NOT_OURS.none { it in origin }) map.putIfAbsent(kind + if (kind == "p:") value else value.uppercase(), name)
    }
    input.bufferedReader().forEachLine { line ->
        val (key, value) = YAML.matchEntire(line)?.destructured ?: return@forEachLine
        if (key == "indicator") {
            save()
            entry.clear()
        }
        entry[key] = value.trim()
    }
    save()
}

private val SHA256 = Regex("""(?<![0-9a-fA-F])[0-9a-fA-F]{64}(?![0-9a-fA-F])""")

/** Every SHA-256 of an app file in the text. */
internal fun parseHashes(input: InputStream, name: String, map: MutableMap<String, String>) {
    input.bufferedReader().forEachLine { line ->
        for (hash in SHA256.findAll(line)) map.putIfAbsent("f:" + hash.value.uppercase(), name)
    }
}

/** Only files on the same site, without the many reports about fake sites. */
internal fun parseAgidIndex(input: InputStream): List<String> = JSONArray(input.text()).objects().map { it.optString("source_url") }.filter {
    it.startsWith("https://cert-agid.gov.it/wp-content/uploads/") && it.endsWith(".json") && "phish" !in it.lowercase()
}

/** CERT-AGID also covers Windows, so only reports with an APK count. */
internal fun parseAgid(input: InputStream, map: MutableMap<String, String>) {
    val report = try {
        JSONObject(input.text())
    } catch (_: JSONException) {
        return // a few old files are damaged
    }
    for (event in report.keys().asSequence().mapNotNull(report::optJSONObject)) {
        if ("apk" !in event.optString("file_type").lowercase()) continue
        val name = event.optString("malware").clean() ?: "malware"
        val hashes = event.optJSONObject("ioc_list")?.optString("sha256") ?: continue
        parseHashes(hashes.byteInputStream(), name, map)
    }
}

/** LoanWatch also lists approved lenders, so only reported apps count. */
internal fun parseLoans(input: InputStream): Table {
    val packages = JSONObject(input.text()).getJSONObject("packages")
    val map = HashMap<String, String>()
    for (pkg in packages.keys()) {
        if (packages.getJSONArray(pkg).objects().any { it.optString("status") == "reported" }) map["p:$pkg"] = LOAN_APP
    }
    return Table(map.size, map = map)
}

internal const val LOAN_APP = "Loan app reported to a regulator"

private val SAFE_PATH = Regex("[A-Za-z0-9._/-]+")
private val INDEX_FIELDS = listOf("owner", "repo", "branch", "path")

/** MVT index. The app builds each address itself, so the index cannot point it at another site. */
internal fun parseMvtIndex(input: InputStream): List<String> {
    val urls = ArrayList<String>()
    val fields = HashMap<String, String>()
    input.bufferedReader().forEachLine { line ->
        val key = line.substringBefore(':').trim(' ', '-')
        if (key !in INDEX_FIELDS) return@forEachLine
        fields[key] = line.substringAfter(':').trim(' ', '"', '\'')
        if (key != "path") return@forEachLine
        val path = INDEX_FIELDS.joinToString("/") { fields[it].orEmpty() }
        // Echap is already a list of its own.
        if (fields.size == 4 && SAFE_PATH.matches(path) && ".." !in path && !path.startsWith("AssoEchap/")) {
            urls += "https://raw.githubusercontent.com/$path"
        }
        fields.clear()
    }
    return urls.take(60)
}

private fun isDomain(s: String) =
    s.length in 4..253 && '.' in s && s.all { it in 'a'..'z' || it in '0'..'9' || it == '.' || it == '-' || it == '_' }

private fun InputStream.text() = readBytes().decodeToString()

private fun InputStream.jsonLines(): List<JSONObject> = bufferedReader().readLines().mapNotNull {
    try {
        JSONObject(it)
    } catch (e: JSONException) {
        null
    }
}

private fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }

private fun String.clean(): String? = filterNot { it.isISOControl() }.trim().take(100).ifEmpty { null }
