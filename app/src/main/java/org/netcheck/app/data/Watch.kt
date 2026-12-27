package org.netcheck.app.data

import androidx.core.database.sqlite.transaction
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.netcheck.app.core.WatchDay
import org.netcheck.app.core.WatchItem
import org.netcheck.app.core.WatchItem.Kind
import org.netcheck.app.core.WatchItem.State
import org.netcheck.app.core.Watched

internal const val WEEK = 7 * 86_400_000L

/** Uploads below this are never unusual. */
private const val SMALL_UPLOAD = 20_000_000L

private val SECOND_LEVEL = setOf("com", "net", "org", "gov", "edu", "co", "ac", "info", "biz", "name", "or", "ne", "go")

/** Anyone can get a name under these, so the whole name counts. */
private val SHARED_SITES = setOf(
    "amazonaws.com", "cloudfront.net", "herokuapp.com", "github.io", "pages.dev", "workers.dev", "web.app",
    "firebaseapp.com", "firebaseio.com", "netlify.app", "vercel.app", "ngrok.io", "duckdns.org", "ddns.net", "no-ip.org",
)

/** "img.shop.com.vn" becomes "shop.com.vn", because apps use many servers of one site. */
internal fun siteOf(host: String): String {
    val labels = host.lowercase().trimEnd('.').split('.')
    val size = if (labels.size > 2 && labels.last().length == 2 && labels[labels.size - 2] in SECOND_LEVEL) 3 else 2
    val site = labels.takeLast(size).joinToString(".")
    return if (site in SHARED_SITES) labels.joinToString(".") else site
}

/** One server that an app reached. [time] is the first contact. */
internal class Contact(val host: String?, val ip: String, val country: String, val owner: String?, val time: Long) {
    val name = host?.let(::siteOf) ?: owner?.let { "$it, no name" } ?: ip
}

/** Null when [sent] is normal for this app. [usual] is its largest normal day. */
internal fun uploadLimit(usual: Long, sent: Long): Long? = maxOf(3 * usual, SMALL_UPLOAD).takeIf { sent > it }

internal fun monthsAfter(time: Long, months: Int): Long =
    Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).plusMonths(months.toLong()).toInstant().toEpochMilli()

private fun dayOf(time: Long) = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay()

/** The profiles of watched apps. Only the writer of the store calls this, except [all]. */
internal class WatchList(private val db: Db) {
    val changes = MutableStateFlow(0)

    fun all(name: (String) -> String?): List<Watched> {
        val items = db.query("SELECT pkg, kind, value, time, state, note FROM watch_item ORDER BY time DESC, value") {
            it.getString(0) to WatchItem(
                Kind.valueOf(it.getString(1)), it.getString(2), it.getLong(3), State.valueOf(it.getString(4)), it.getString(5),
            )
        }.groupBy({ it.first }, { it.second })
        val days = db.query("SELECT pkg, day, sent, received, connections FROM watch_day ORDER BY day DESC") {
            it.getString(0) to WatchDay(it.getLong(1), it.getLong(2), it.getLong(3), it.getInt(4))
        }.groupBy({ it.first }, { it.second })
        return rows().mapNotNull { row ->
            Watched(
                row.pkg, name(row.pkg) ?: return@mapNotNull null, row.start, row.months, row.until,
                row.first?.plus(WEEK), items[row.pkg].orEmpty(), days[row.pkg].orEmpty(),
            )
        }
    }

    fun isTrusted(pkg: String) = db.exists("SELECT 1 FROM watch WHERE pkg=? AND until=0", pkg)

    /** Also changes the length of a running watch. A new watch keeps the profile that the app already has. */
    fun start(pkg: String, months: Int, now: Long) {
        val start = rows().find { it.pkg == pkg && it.until > now }?.start ?: now
        val until = monthsAfter(start, months).takeIf { it > now } ?: monthsAfter(now, months)
        val sql = db.writableDatabase
        sql.execSQL("INSERT OR IGNORE INTO watch(pkg, start, months, until) VALUES(?, 0, 0, 0)", arrayOf<Any>(pkg))
        sql.execSQL(
            "UPDATE watch SET start=?, months=?, until=?, ended=0 WHERE pkg=?", arrayOf<Any>(start, months, until, pkg),
        )
        changed()
    }

    /** The row stays, so that the app can come back when it gets risky access. */
    fun trust(pkg: String) {
        db.writableDatabase.execSQL("UPDATE watch SET until=0 WHERE pkg=?", arrayOf<Any>(pkg))
        changed()
    }

    fun markNormal(pkg: String) {
        db.writableDatabase.execSQL("UPDATE watch_item SET state='NORMAL' WHERE pkg=?", arrayOf<Any>(pkg))
        changed()
    }

    /** The profile lists servers, so it goes with the history. Learning starts again. */
    fun clear() {
        db.writableDatabase.transaction {
            execSQL("DELETE FROM watch_item")
            execSQL("DELETE FROM watch_day")
            execSQL("UPDATE watch SET first=NULL")
        }
        changed()
    }

    fun forget(isInstalled: (String) -> Boolean) = db.query("SELECT pkg FROM watch") { it.getString(0) }
        .filterNot(isInstalled).forEach { pkg ->
            listOf("watch", "watch_item", "watch_day").forEach { db.writableDatabase.delete(it, "pkg=?", arrayOf(pkg)) }
            changed()
        }

    /** Apps whose time is over and whose user was not told yet. */
    fun ended(now: Long): List<String> = rows().filter { it.until < now && !it.ended }.map { it.pkg }.onEach {
        db.writableDatabase.execSQL("UPDATE watch SET ended=1 WHERE pkg=?", arrayOf<Any>(it))
    }

    /**
     * Adds what [pkg] did after [since] to its profile and returns the unusual part.
     * [extra] is its access, source and version now.
     */
    fun check(
        pkg: String, since: Long, now: Long, extra: List<WatchItem>, size: (Long) -> String, judge: (Contact) -> Pair<State, String>,
    ): List<WatchItem> {
        val row = rows().find { it.pkg == pkg } ?: return emptyList()
        val contacts = db.query(
            """SELECT host, daddr, country, owner, MIN(time) FROM conn
               WHERE pkg=? AND time>=? AND status<>'BLOCKED' AND dport NOT IN (53, 123, 853) GROUP BY host, daddr""",
            pkg, maxOf(since, row.start),
        ) { Contact(it.getString(0), it.getString(1), it.getString(2), it.getString(3), it.getLong(4)) }
            .filterNot { isLocal(it.ip) }.sortedBy { it.time }
        // The week starts with the first connection, because an unused app shows nothing to learn.
        val first = row.first ?: contacts.firstOrNull()?.time?.also {
            db.writableDatabase.execSQL("UPDATE watch SET first=? WHERE pkg=?", arrayOf<Any>(it, pkg))
        }
        val learned = first?.plus(WEEK) ?: Long.MAX_VALUE
        val known = db.query("SELECT kind, value FROM watch_item WHERE pkg=?", pkg) { it.getString(0) to it.getString(1) }.toHashSet()
        val found = ArrayList<WatchItem>()
        fun add(item: WatchItem) {
            if (!known.add(item.kind.name to item.value)) return
            val saved = if (item.time < learned) item.copy(state = State.NORMAL) else item
            db.writableDatabase.execSQL(
                "INSERT INTO watch_item(pkg, kind, value, time, state, note) VALUES(?, ?, ?, ?, ?, ?)",
                arrayOf<Any>(pkg, saved.kind.name, saved.value, saved.time, saved.state.name, saved.note),
            )
            found += saved
        }
        contacts.forEach { c ->
            // A site with one bad server is bad, whatever its first server was.
            val (state, note) = contacts.filter { it.name == c.name }.map(judge).let { all -> all.find { it.first == State.RISKY } ?: all.first() }
            add(WatchItem(Kind.SERVER, c.name, c.time, state, note))
        }
        extra.forEach(::add)
        saveDays(pkg, row.start, now)
        if (first != null) unusualDays(pkg, learned, now, size).forEach(::add)
        if (found.isNotEmpty() || contacts.isNotEmpty()) changed()
        return found.filter { it.state != State.NORMAL }
    }

    private fun saveDays(pkg: String, start: Long, now: Long) {
        val yesterday = LocalDate.ofEpochDay(dayOf(now) - 1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        db.query("SELECT time, sent, received FROM conn WHERE pkg=? AND time>=?", pkg, maxOf(yesterday, start)) {
            Triple(dayOf(it.getLong(0)), it.getLong(1), it.getLong(2))
        }.groupBy { it.first }.forEach { (day, all) ->
            val sql = db.writableDatabase
            sql.execSQL("INSERT OR IGNORE INTO watch_day(pkg, day) VALUES(?, ?)", arrayOf<Any>(pkg, day))
            // Old connections get deleted during the day, so a total never goes down.
            sql.execSQL(
                "UPDATE watch_day SET sent=MAX(sent, ?), received=MAX(received, ?), connections=MAX(connections, ?) WHERE pkg=? AND day=?",
                arrayOf<Any>(all.sumOf { it.second }, all.sumOf { it.third }, all.size, pkg, day),
            )
        }
    }

    private fun unusualDays(pkg: String, learned: Long, now: Long, size: (Long) -> String): List<WatchItem> {
        val normal = db.query("SELECT value FROM watch_item WHERE pkg=? AND kind='DATA' AND state='NORMAL'", pkg) { it.getString(0) }
        val (usual, later) = db.query("SELECT day, sent FROM watch_day WHERE pkg=?", pkg) { it.getLong(0) to it.getLong(1) }
            .partition { (day, _) -> day <= dayOf(learned) || LocalDate.ofEpochDay(day).toString() in normal }
        val most = usual.maxOfOrNull { it.second } ?: 0
        return later.filter { (_, sent) -> uploadLimit(most, sent) != null }.map { (day, sent) ->
            val date = LocalDate.ofEpochDay(day)
            WatchItem(
                Kind.DATA, date.toString(), date.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli().coerceIn(learned, now),
                State.RISKY, "Sent ${size(sent)} in one day. Its highest normal day was ${size(most)}",
            )
        }
    }

    private class Row(val pkg: String, val start: Long, val months: Int, val until: Long, val first: Long?, val ended: Boolean)

    private fun rows() = db.query("SELECT pkg, start, months, until, first, ended FROM watch WHERE until>0 ORDER BY start DESC") {
        Row(it.getString(0), it.getLong(1), it.getInt(2), it.getLong(3), if (it.isNull(4)) null else it.getLong(4), it.getInt(5) != 0)
    }

    private fun changed() = changes.update { it + 1 }
}
