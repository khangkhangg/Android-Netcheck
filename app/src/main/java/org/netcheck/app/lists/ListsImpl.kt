package org.netcheck.app.lists

import android.content.Context
import android.content.SharedPreferences
import android.telephony.TelephonyManager
import androidx.core.content.edit
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.netcheck.app.core.Graph
import org.netcheck.app.core.Lists
import org.netcheck.app.core.SpamInfo
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale
import java.util.concurrent.TimeUnit

class ListsImpl : Lists {
    override val sources = MutableStateFlow(SOURCES.map { it.info })
    override val updating = MutableStateFlow(false)

    /** Replaced as a whole, so the packet thread reads it without a lock. */
    @Volatile
    internal var tables: Map<String, Table> = emptyMap()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val loaded = CompletableDeferred<Unit>()
    private val refreshing = Mutex()
    private lateinit var folder: File
    private lateinit var temp: File
    private lateinit var state: SharedPreferences
    private lateinit var userAgent: String

    override fun start(context: Context) {
        val app = context.applicationContext
        phone = app.getSystemService(TelephonyManager::class.java)
        scope.launch {
            folder = File(app.filesDir, "lists").apply { mkdirs() }
            temp = File(app.cacheDir, "lists").apply { mkdirs() }
            state = app.getSharedPreferences("lists", Context.MODE_PRIVATE)
            userAgent = "Netcheck/" + app.packageManager.getPackageInfo(app.packageName, 0).versionName
            // An incoming call can start the app and waits only 2 seconds for the spam lists. FCC is last of them.
            for (source in SOURCES.sortedBy { if (it.info.id == SPAM) 1 else if (it.info.id in SPAM_LISTS) 0 else 2 }) load(source.info.id)
            loaded.complete(Unit)
            // Android stops the scheduled work when the network changes, as it does when the VPN starts.
            if (SOURCES.any { it.info.id !in tables } && !Graph.settings.state.value.updateOnWifiOnly) launch { refresh(force = false) }
            var policy = ExistingWorkPolicy.KEEP
            Graph.settings.state.map { it.updateOnWifiOnly }.distinctUntilChanged().collect { wifiOnly ->
                schedule(app, wifiOnly, policy)
                policy = ExistingWorkPolicy.REPLACE
            }
        }
    }

    private fun load(id: String) {
        val file = File(folder, id)
        if (file.exists()) {
            try {
                tables = tables + (id to Table.read(file))
            } catch (e: Throwable) { // A damaged size field can also ask for too much memory.
                file.delete()
            }
        }
        publish(id)
    }

    private fun publish(id: String) = sources.update { list ->
        list.map {
            if (it.id != id) it else it.copy(
                entries = tables[id]?.entries ?: 0,
                updated = if (id in tables) state.getLong("$id.updated", 0) else 0,
                error = state.getString("$id.error", null),
            )
        }
    }

    private fun schedule(context: Context, wifiOnly: Boolean, policy: ExistingWorkPolicy) {
        val network = Constraints.Builder()
            .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .build()
        val work = WorkManager.getInstance(context)
        work.enqueueUniquePeriodicWork(
            "lists-daily",
            ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<ListsWorker>(1, TimeUnit.DAYS)
                .setConstraints(network)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
                .build(),
        )
        if (SOURCES.any { it.info.id !in tables }) {
            work.enqueueUniqueWork(
                "lists-first",
                policy,
                OneTimeWorkRequestBuilder<ListsWorker>()
                    .setConstraints(network)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
                    .build(),
            )
        }
    }

    override suspend fun updateNow() {
        if (!updating.value) refresh(force = true)
    }

    /** Returns false when a list failed. Without [force] it skips lists that were checked lately. */
    internal suspend fun refresh(force: Boolean): Boolean = withContext(Dispatchers.IO) {
        loaded.await()
        refreshing.withLock {
            updating.value = true
            try {
                var ok = true
                // Countries matter most. Lists of many small files are the slowest.
                for (source in SOURCES.sortedBy { if (it.info.id == COUNTRY) 0 else if (it.linked) 2 else 1 }) {
                    ensureActive()
                    if (!refreshOne(source, force)) ok = false
                }
                ok
            } finally {
                updating.value = false
            }
        }
    }

    private fun refreshOne(source: Source, force: Boolean): Boolean {
        val id = source.info.id
        val old = tables[id]
        val now = System.currentTimeMillis()
        val age = now - state.getLong("$id.checked", 0)
        // An app update can bring a new address for a list.
        val sameAddress = state.getString("$id.url", null) in source.urls(LocalDate.now(ZoneOffset.UTC))
        if (!force && old != null && sameAddress && age in 0 until TimeUnit.HOURS.toMillis(source.days * 24L - 4)) return true
        val file = File(temp, id)
        try {
            val fetched = fetch(source, file)
            if (fetched != null) {
                val fresh = openList(file, fetched.url, source.maxBytes).use { input ->
                    source.parse(input) { url -> fetchLinked(id, url, source.maxBytes) }
                }
                if (fresh.entries < source.minEntries || fresh.entries < (old?.entries ?: 0) / 2) {
                    throw BadList("The new file has only ${fresh.entries} entries, so it was not used.")
                }
                save(id, fresh)
            }
            state.edit {
                putLong("$id.checked", now)
                if (fetched != null || !source.monthly) putLong("$id.updated", now)
                if (fetched != null) {
                    putString("$id.url", fetched.url)
                    putString("$id.etag", fetched.validators.etag)
                    putString("$id.modified", fetched.validators.modified)
                }
                remove("$id.error")
            }
            temp.listFiles { f -> f.name.startsWith("$id-") }?.forEach { it.delete() }
            return true
        } catch (e: Throwable) { // Hostile files can also cause a stack overflow or fill the memory.
            state.edit { putString("$id.error", plainError(e)) }
            return false
        } finally {
            file.delete()
            publish(id)
        }
    }

    private class Fetched(val url: String, val validators: Validators)

    /** Returns null when the saved copy is still the newest. */
    private fun fetch(source: Source, to: File): Fetched? {
        val id = source.info.id
        val urls = source.urls(LocalDate.now(ZoneOffset.UTC))
        for (url in urls) {
            val saved = id in tables && url == state.getString("$id.url", null)
            if (saved && source.monthly) return null
            val old = if (saved && !source.linked) {
                Validators(state.getString("$id.etag", null), state.getString("$id.modified", null))
            } else {
                null
            }
            try {
                return Fetched(url, download(url, userAgent, source.maxBytes, old, to) ?: return null)
            } catch (e: HttpError) {
                if (e.code != 404 || url == urls.last()) throw e
            }
        }
        return null
    }

    /** Returns null when the linked file is gone. Files stay until the whole list works, so a retry only gets the rest. */
    private fun fetchLinked(id: String, url: String, maxBytes: Long): InputStream? {
        val file = File(temp, "$id-${hash64(url)}")
        if (System.currentTimeMillis() - file.lastModified() > TimeUnit.HOURS.toMillis(20)) {
            val part = File(temp, "linked")
            try {
                download(url, userAgent, maxBytes, null, part)
            } catch (e: HttpError) {
                if (e.code == 404) return null
                throw e
            }
            Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        return openList(file, url, maxBytes)
    }

    private fun save(id: String, table: Table) {
        val ready = File(folder, "$id.new")
        table.write(ready)
        Files.move(ready.toPath(), File(folder, id).toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        tables = tables + (id to table)
    }

    override fun country(ip: String): String {
        val address = parseIp(ip) ?: return UNKNOWN_COUNTRY
        if (!address.v6 && address.value in NORTH_KOREA) return "KP"
        return tables[COUNTRY]?.rangeName(address) ?: UNKNOWN_COUNTRY
    }

    override fun owner(ip: String): String? = parseIp(ip)?.let { tables[OWNER]?.rangeName(it) }

    override fun tracker(host: String): String? {
        val lists = listOfNotNull(tables[TRACKERS], tables[TRACKERS_VN])
        val name = host.lowercase().trimEnd('.')
        val match = domains(name).firstOrNull { it !in NEVER_FLAG && (it in EXTRA_ADS || lists.any { list -> list.hasDomain(it) }) } ?: return null
        val companies = tables[TRACKER_NAMES]?.map ?: return match
        return domains(name).firstNotNullOfOrNull { companies["d:$it"] } ?: match
    }

    override fun badServer(hostOrIp: String): String? {
        val ip = parseIp(hostOrIp)
        if (ip != null) {
            if (ip.v6) return null
            spyware("i:${ip.value}")?.let { return "Suspicious server linked to $it" }
            return tables[NETWORKS]?.rangeName(ip)?.let { "Suspicious network on the $it list" }
        }
        for (domain in domains(hostOrIp.lowercase().trimEnd('.'))) {
            if (domain in NEVER_FLAG) continue
            spyware("d:$domain")?.let { return "Suspicious server linked to $it" }
            if (tables[SERVERS]?.hasDomain(domain) == true) return "Suspicious server on the HaGeZi threat list"
        }
        // The Polish list also names single pages on shared hosts, so parent domains do not count.
        val host = hostOrIp.lowercase().trimEnd('.')
        if (host !in NEVER_FLAG && tables[SERVERS_PL]?.hasDomain(host) == true) {
            return "Scam site on the CERT Polska list"
        }
        if (host !in NEVER_FLAG && tables[SERVERS_TW]?.hasDomain(host) == true) return "Scam site on the Taiwan police list"
        if (host !in NEVER_FLAG && tables[SERVERS_VN]?.hasDomain(host) == true) return "Scam or malware site on the hostsVN list"
        return null
    }

    override fun listsWith(host: String): List<String> {
        val names = domains(host.lowercase().trimEnd('.')).filter { it !in NEVER_FLAG }.toList()
        val ids = listOf(TRACKERS, TRACKERS_VN, SERVERS).filter { id -> names.any { tables[id]?.hasDomain(it) == true } } +
            listOf(SERVERS_PL, SERVERS_TW, SERVERS_VN).filter { id -> names.firstOrNull()?.let { tables[id]?.hasDomain(it) } == true }
        return sources.value.filter { it.id in ids }.map { it.name } +
            listOfNotNull("Netcheck".takeIf { names.any(EXTRA_ADS::contains) })
    }

    override fun riskyAddress(ip: String) = parseIp(ip)?.takeIf { !it.v6 }?.let { tables[ADDRESSES]?.rangeName(it) } != null

    /** The country of the phone does not count, because most apps use servers close by. */
    override fun isNotFree(country: String) = country in NOT_FREE && country !in ownCountries()

    private var phone: TelephonyManager? = null
    @Volatile private var own = emptySet<String>()
    @Volatile private var ownAt = 0L

    /** Kept for 10 minutes, because this is asked for every connection. */
    private fun ownCountries(): Set<String> {
        val phone = phone ?: return own
        val now = System.currentTimeMillis()
        if (now - ownAt !in 0..600_000) {
            ownAt = now
            own = setOf(phone.simCountryIso, phone.networkCountryIso).map { it.orEmpty().uppercase() }.toSet()
        }
        return own
    }

    override fun countryName(country: String): String =
        if (country == UNKNOWN_COUNTRY) "Unknown" else Locale("", country).displayCountry.ifEmpty { country }

    override fun spywareApp(pkg: String, certificates: List<String>): String? =
        certificates.firstNotNullOfOrNull { spyware("c:" + it.uppercase()) }
            ?: spyware("p:$pkg")?.let { "$it (name match only)" }

    override fun malwareFile(sha256: String): String? = spyware("f:" + sha256.uppercase())

    override fun trackerLibrary(className: String): String? {
        val libraries = tables[TRACKER_CODE]?.map ?: return null
        return generateSequence(className) { it.substringBeforeLast('.', "").ifEmpty { null } }
            .firstNotNullOfOrNull { libraries["l:$it"] }
    }

    override fun spam(e164: String): SpamInfo? {
        for ((id, name) in SPAM_LISTS) {
            val (count, last) = tables[id]?.map?.get(e164)?.split(' ') ?: continue
            return SpamInfo(count.toInt(), last, name, warnOnly = id != SPAM && id != SPAM_US)
        }
        return null
    }

    private fun spyware(key: String): String? = APP_LISTS.firstNotNullOfOrNull { tables[it]?.map?.get(key) }

    /** The host, then each parent domain: a.b.com, b.com, com. */
    private fun domains(host: String): Sequence<String> = generateSequence(host, ::parentDomain)

    private companion object {
        /** APNIC assigns this network to North Korea, but DB-IP marks half of it as Germany. */
        val NORTH_KOREA = parseCidr("175.45.176.0/22")!!
    }
}
