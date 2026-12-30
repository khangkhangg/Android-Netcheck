package org.netcheck.app.data

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.database.SQLException
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.PowerManager
import android.text.format.Formatter
import android.util.Log
import androidx.core.content.FileProvider
import androidx.core.content.contentValuesOf
import androidx.core.database.getStringOrNull
import androidx.core.database.sqlite.transaction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.netcheck.app.core.AdBlocking
import org.netcheck.app.core.Alert
import org.netcheck.app.core.BlockedServer
import org.netcheck.app.core.Bucket
import org.netcheck.app.core.Clues
import org.netcheck.app.core.Conn
import org.netcheck.app.core.ConnFilter
import org.netcheck.app.core.ConnKey
import org.netcheck.app.core.ConnStatus
import org.netcheck.app.core.CountryUse
import org.netcheck.app.core.Decision
import org.netcheck.app.core.Graph
import org.netcheck.app.core.Guess
import org.netcheck.app.core.Risk
import org.netcheck.app.core.RiskReason
import org.netcheck.app.core.RuleKind
import org.netcheck.app.core.Severity
import org.netcheck.app.core.Store
import org.netcheck.app.core.Totals
import org.netcheck.app.core.WatchItem
import org.netcheck.app.core.answerKey
import org.netcheck.app.scan.PRIVATE_DATA
import org.netcheck.app.scan.STORES
import org.netcheck.app.scan.granted
import org.netcheck.app.scan.installer
import org.netcheck.app.scan.isListMatch
import java.io.File
import java.io.StringWriter
import java.io.Writer
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

private const val DAY = 86_400_000L
private const val SLOT = 300_000L
private const val MINUTE = 60_000L
private const val HOUR = 3_600_000L
private const val MAX_QUESTIONS = 3
private const val BLOCKED_SERVER = "Blocked a known bad server"
private const val CHANNEL = "alerts"

/** Late packets can still belong to a connection this long after it closed. */
private const val LINGER = 10_000L

/** How long after the screen turns off an upload counts as unseen, because the user may have started it. */
private const val SCREEN_GRACE = 60_000L
private const val BEHAVIOR_EVERY = 300_000L

/** Apps retry a blocked server many times a second, which counts as one attempt for this long. */
private const val RETRY = 60_000L

/** The engine drops idle sessions sooner than this. */
private const val IDLE = 7_200_000L

class StoreImpl(private val context: Context) : Store {
    private val db = Db(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** One task at a time. Everything below marked "writer" is only used on it. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val writer = Dispatchers.IO.limitedParallelism(1)
    private val queue = Channel<() -> Unit>(Channel.UNLIMITED)

    // Loaded before the first packet, so that no blocked app gets through at start.
    internal val config = MutableStateFlow(db.config())
    internal val index = MutableStateFlow<Index?>(null)
    private val scan = MutableStateFlow<Map<String, List<RiskReason>>>(emptyMap())
    private val behavior = MutableStateFlow<Reasons>(emptyMap())
    /** Apps from outside a store that may install other apps: uid to the servers used before. */
    internal val installers = MutableStateFlow<Map<Int, Set<String>>>(emptyMap())
    private val traffic = MutableStateFlow(0)
    private val alertChanges = MutableStateFlow(0)

    // Writer.
    private val live = HashMap<ConnKey, Live>()
    private val dirty = LinkedHashSet<Live>()
    private val attempts = HashMap<Attempt, Long>()
    private val seen = HashSet<String>()
    private val notifications = ArrayList<Alert>()
    private var newAlerts = false
    private var newRules = false
    /** New apps without internet that wait for their first scan, with their alert. */
    private val held = HashMap<String, Long>()
    private val expected = HashMap<String, Pair<Boolean, Long>>()
    private val watchList = WatchList(db)
    private var slot = Slot()
    private var trimmed = 0L
    private var behaviorChecked = 0L
    private var screenOffSince: Long? = null
    private var watchingEngine = false

    private data class Attempt(val uid: Int, val daddr: String, val dport: Int)

    private class Live(
        val key: ConnKey, val uid: Int, val pkg: String, val app: String, val time: Long, val country: String,
        val notFree: Boolean, val owner: String?, var reason: String?, var status: ConnStatus,
        val askedBy: String?,
    ) {
        var id = 0L
        var host: String? = null
        var tracker: String? = null
        var ended: Long? = null
        var sent = 0L
        var received = 0L
        var sentOff = 0L
        var receivedOff = 0L
        var encrypted: Boolean? = null
        var preview: String? = null
        var touched = time
        var warnedUnencrypted = false
        var warnedServer = false
        var riskyAddress = false
    }

    private class Slot {
        var sent = 0L
        var received = 0L
        var flagged = 0L
        var connections = 0
        var blocked = 0
    }

    init {
        context.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Alerts", NotificationManager.IMPORTANCE_DEFAULT))
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                val pkg = intent.data?.schemeSpecificPart ?: return
                val isNew = intent.action == Intent.ACTION_PACKAGE_ADDED && !intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)
                scope.launch(writer) {
                    if (isNew) appInstalled(pkg)
                    index.value = loadIndex(context)
                    findInstallers()
                }
            }
        }
        context.registerReceiver(receiver, filter)
        if (!context.getSystemService(PowerManager::class.java).isInteractive) screenOffSince = System.currentTimeMillis()
        val screen = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                val off = if (intent.action == Intent.ACTION_SCREEN_OFF) System.currentTimeMillis() else null
                enqueue { screenOffSince = off }
            }
        }
        context.registerReceiver(screen, IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_SCREEN_ON) })
        scope.launch(writer) {
            db.writableDatabase.execSQL("UPDATE conn SET status='CLOSED', ended=COALESCE(ended, time) WHERE status='OPEN'")
            scan.value = db.query("SELECT pkg, kind, title, detail FROM scan") {
                it.getString(0) to RiskReason(RiskReason.Kind.valueOf(it.getString(1)), it.getString(2), it.getString(3))
            }.groupBy({ it.first }, { it.second })
            trim()
            index.value = loadIndex(context)
            checkBehavior(System.currentTimeMillis())
            postNotifications()
            for (work in queue) {
                delay(1000)
                flush(work)
            }
        }
    }

    // Packet thread. These only queue work.

    override fun opened(
        key: ConnKey, uid: Int, time: Long, host: String?, decision: Decision, askers: Set<Int>,
    ) = enqueue {
        val old = live[key]
        if (old?.status == ConnStatus.OPEN) {
            if (!decision.allow) stop(old, time, host, decision.reason)
            return@enqueue
        }
        if (!decision.allow) {
            val attempt = Attempt(uid, key.daddr.ifEmpty { host.orEmpty() }, key.dport)
            if (time - (attempts[attempt] ?: 0L) < RETRY) return@enqueue
            attempts[attempt] = time
        }
        val app = appFor(uid)
        val country = if (key.daddr.isEmpty() || isLocal(key.daddr)) UNKNOWN_COUNTRY else Graph.lists.country(key.daddr)
        val conn = Live(
            key, uid, app.pkg, app.name, time, country, country != UNKNOWN_COUNTRY && Graph.lists.isNotFree(country),
            Graph.lists.owner(key.daddr), decision.reason, if (decision.allow) ConnStatus.OPEN else ConnStatus.BLOCKED,
            askerNames(askers),
        )
        conn.host = host
        conn.tracker = host?.let { Graph.lists.tracker(it) }
        slot.connections++
        if (!decision.allow) {
            conn.ended = time
            slot.blocked++
        }
        conn.riskyAddress = decision.allow && Graph.settings.state.value.blockMalware && !isLocal(key.daddr) &&
            Graph.lists.riskyAddress(key.daddr) && !isAnswered(app.pkg, key.daddr)
        live[key] = conn
        dirty.add(conn)
    }

    override fun resolved(key: ConnKey, host: String) = change(key) {
        it.host = host
        it.tracker = Graph.lists.tracker(host)
    }

    override fun payload(key: ConnKey, encrypted: Boolean, preview: String?) = change(key) {
        it.encrypted = encrypted
        it.preview = preview
    }

    override fun usage(key: ConnKey, sent: Long, received: Long, closed: Boolean) = change(key) {
        val moreSent = (sent - it.sent).coerceAtLeast(0)
        val moreReceived = (received - it.received).coerceAtLeast(0)
        it.sent += moreSent
        it.received += moreReceived
        slot.sent += moreSent
        slot.received += moreReceived
        if (screenOffSince.let { off -> off != null && System.currentTimeMillis() - off > SCREEN_GRACE } && !isLocal(key.daddr)) {
            it.sentOff += moreSent
            it.receivedOff += moreReceived
        }
        if (it.notFree) slot.flagged += moreSent + moreReceived
        if (closed) close(it, System.currentTimeMillis())
    }

    /** The app never got an address, so the record has none. */
    internal fun nameBlocked(name: String, uid: Int, decision: Decision) {
        opened(ConnKey(17, 0, "", 53), uid, System.currentTimeMillis(), name, decision)
        val list = decision.reason.orEmpty().substringAfter("$BAD_SERVER: ", "").ifEmpty { return }
        enqueue {
            val app = if (uid < 0 || uidKey(uid) == SYSTEM_UID) null else appFor(uid)
            alert(Severity.HIGH, RiskReason.Kind.MALWARE, BLOCKED_SERVER, serverDetail(app?.name, name, list), app?.pkg, null, ask = name)
        }
    }

    private fun serverDetail(app: String?, server: String, why: String) = "$server for ${app ?: "an app"}. $why"

    private fun isAnswered(pkg: String, server: String) = config.value.rules.any {
        it.kind == RuleKind.ALLOW && (it.value == answerKey(pkg, server) || it.value == answerKey(null, server))
    }

    private fun enqueue(work: () -> Unit) {
        queue.trySend(work)
    }

    private fun change(key: ConnKey, update: (Live) -> Unit) = enqueue {
        val conn = live[key]
        if (conn != null) {
            update(conn)
            conn.touched = System.currentTimeMillis()
            dirty.add(conn)
        }
    }

    // Writer.

    /** A rule or the server name ended a connection that was already open. */
    private fun stop(conn: Live, time: Long, host: String?, reason: String?) {
        conn.status = ConnStatus.BLOCKED
        conn.reason = reason
        conn.ended = time
        conn.touched = time
        if (host != null) {
            conn.host = host
            conn.tracker = Graph.lists.tracker(host)
        }
        attempts[Attempt(conn.uid, conn.key.daddr, conn.key.dport)] = time
        slot.blocked++
        dirty.add(conn)
    }

    private fun close(conn: Live, time: Long) {
        if (conn.status != ConnStatus.OPEN) return
        conn.status = ConnStatus.CLOSED
        conn.ended = time
        dirty.add(conn)
    }

    private fun flush(oldest: () -> Unit) {
        watchEngine()
        val now = System.currentTimeMillis()
        try {
            db.writableDatabase.transaction {
                var work: (() -> Unit)? = oldest
                while (work != null) {
                    work()
                    work = queue.tryReceive().getOrNull()
                }
                // Some sessions end without a last report from the engine.
                live.values.forEach { if (now - it.touched > IDLE) close(it, it.touched) }
                dirty.forEach { save(this, it) }
                saveSlot(this, now / SLOT)
            }
            live.values.removeIf { it.status != ConnStatus.OPEN && now - it.touched > LINGER }
            attempts.values.removeIf { now - it > RETRY }
            if (now - trimmed > DAY) trim()
            if (now - behaviorChecked > BEHAVIOR_EVERY) checkBehavior(now)
        } catch (e: SQLException) {
            Log.e("Netcheck", "Could not save connections", e)
            live.clear()
            attempts.clear()
            notifications.clear()
        }
        dirty.clear()
        slot = Slot()
        if (newRules) {
            newRules = false
            config.value = db.config()
        }
        postNotifications()
        traffic.update { it + 1 }
    }

    private fun save(sql: SQLiteDatabase, c: Live) {
        val values = contentValuesOf(
            "host" to c.host, "tracker" to c.tracker, "ended" to c.ended, "sent" to c.sent, "received" to c.received,
            "status" to c.status.name, "reason" to c.reason, "encrypted" to c.encrypted, "preview" to c.preview,
            "sent_off" to c.sentOff, "received_off" to c.receivedOff,
        )
        if (c.id != 0L) {
            sql.update("conn", values, "id=?", arrayOf(c.id.toString()))
        } else {
            values.putAll(
                contentValuesOf(
                    "uid" to c.uid, "pkg" to c.pkg, "app" to c.app, "time" to c.time, "protocol" to c.key.protocol,
                    "sport" to c.key.sport, "daddr" to c.key.daddr, "dport" to c.key.dport, "country" to c.country,
                    "owner" to c.owner, "not_free" to c.notFree, "asked_by" to c.askedBy,
                ),
            )
            c.id = sql.insertOrThrow("conn", null, values)
            if (c.status != ConnStatus.BLOCKED) alertFirstContact(c)
        }
        if (c.reason?.startsWith(BAD_SERVER) == true && !c.warnedServer && c.key.daddr.isNotEmpty()) {
            c.warnedServer = true
            val server = c.host ?: c.key.daddr
            val why = c.reason.orEmpty().removePrefix("$BAD_SERVER: ")
            alert(Severity.HIGH, RiskReason.Kind.MALWARE, BLOCKED_SERVER, serverDetail(c.app, server, why), c.pkg, c.id, ask = server)
        }
        if (c.reason?.startsWith(DOWNLOAD) == true && !c.warnedServer) {
            c.warnedServer = true
            val server = c.host ?: c.key.daddr
            // Blocks the next try too, until the user allows the server.
            putRule(RuleKind.ALLOW, answerKey(c.pkg, server), c.app, enabled = false)
            newRules = true
            val why = c.reason.orEmpty().removePrefix("$DOWNLOAD: ").replaceFirstChar(Char::uppercase)
            alert(Severity.HIGH, RiskReason.Kind.MALWARE, "Stopped a download by ${c.app}", "From $server. $why", c.pkg, c.id, ask = server)
        }
        if (c.riskyAddress && c.status != ConnStatus.BLOCKED) {
            c.riskyAddress = false
            val title = "${c.app} contacted a dangerous address"
            // One question per app and day, because some apps contact many addresses.
            if (!db.exists("SELECT 1 FROM alert WHERE time>=? AND title=? LIMIT 1", today(), title)) alert(
                Severity.WATCH, RiskReason.Kind.MALWARE, title,
                "${c.key.daddr} is on the HaGeZi list. Not blocked yet",
                c.pkg, c.id, Graph.settings.state.value.notifyHighRisk, c.key.daddr,
            )
        }
        if (c.encrypted == false && c.uid != HOTSPOT_UID && c.notFree && !c.warnedUnencrypted) {
            c.warnedUnencrypted = true
            alert(
                Severity.HIGH, RiskReason.Kind.UNENCRYPTED, "${c.app} sent unencrypted data",
                "To ${c.host ?: c.key.daddr} in ${Graph.lists.countryName(c.country)}", c.pkg, c.id,
            )
        }
    }

    private fun alertFirstContact(c: Live) {
        // The sites that guests visit are not a risk of this phone.
        if (c.uid == HOTSPOT_UID || c.country == UNKNOWN_COUNTRY || !seen.add("${c.pkg} ${c.country}")) return
        if (db.exists("SELECT 1 FROM conn WHERE pkg=? AND country=? AND status<>'BLOCKED' AND id<? LIMIT 1", c.pkg, c.country, c.id)) return
        val name = Graph.lists.countryName(c.country)
        if (c.notFree) {
            alert(Severity.HIGH, RiskReason.Kind.COUNTRY, "${c.app} reached $name", "First time. $name is rated not free", c.pkg, c.id)
        } else if (db.exists("SELECT 1 FROM conn WHERE pkg=? AND time<? LIMIT 1", c.pkg, c.time - DAY)) {
            // Without a day of history every country would be new.
            alert(Severity.WATCH, RiskReason.Kind.COUNTRY, "${c.app} reached a new country", "$name, first time", c.pkg, c.id)
        }
    }

    private fun checkBehavior(now: Long) {
        checkWatched(now, if (behaviorChecked == 0L) now - DAY else behaviorChecked - 2 * BEHAVIOR_EVERY)
        behaviorChecked = now
        val unseen = db.query(
            """SELECT pkg, SUM(sent_off), SUM(received_off) FROM conn
               WHERE sent_off + received_off > 0 GROUP BY pkg, time / $DAY""",
        ) { Unseen(it.getString(0), it.getLong(1), it.getLong(2)) }
        // Name lookups and clock sync repeat in every app.
        val contacts = db.query(
            """SELECT pkg, COALESCE(host, daddr), host IS NOT NULL, GROUP_CONCAT(time), MIN(daddr) FROM conn
               WHERE time>? AND status<>'BLOCKED' AND dport NOT IN (53, 123, 853)
               GROUP BY pkg, COALESCE(host, daddr) HAVING COUNT(*) BETWEEN 10 AND 5000""",
            now - DAY,
        ) { c ->
            Contacts(c.getString(0), c.getString(1), c.getInt(2) != 0, c.getString(3).split(',').map { it.toLong() })
                .takeIf { !isLocal(c.getString(4)) }
        }.filterNotNull()
        val found = behaviorReasons(unseen, contacts, scan.value) { Formatter.formatShortFileSize(context, it) }
            .filterKeys { index.value?.byPkg?.get(it)?.system == false }
        val before = merge(scan.value, behavior.value)
        behavior.value = found
        findInstallers()
        warn(before, merge(scan.value, found))
        checkServers(now)
    }

    /** Looks for bad servers that are on no list. It only asks, because these signs are not proof. */
    private fun checkServers(now: Long) {
        val prefs = Graph.settings.state.value
        if (!prefs.smartEngine) return
        if (prefs.engineSince == 0L) Graph.settings.update { it.copy(engineSince = now) }
        val servers = db.query(
            """SELECT pkg, COALESCE(host, daddr), host IS NOT NULL, GROUP_CONCAT(time), SUM(sent_off), SUM(received_off),
               MAX(not_free), MIN(encrypted), MIN(daddr) FROM conn
               WHERE time>? AND status<>'BLOCKED' AND dport NOT IN (53, 123, 853)
               GROUP BY pkg, COALESCE(host, daddr) HAVING COUNT(*)<=5000""",
            now - DAY,
        ) { c ->
            ServerUse(
                Contacts(c.getString(0), c.getString(1), c.getInt(2) != 0, c.getString(3).split(',').map { it.toLong() }),
                Unseen(c.getString(0), c.getLong(4), c.getLong(5)), c.getInt(6) != 0,
                !c.isNull(7) && c.getInt(7) == 0, Graph.lists.riskyAddress(c.getString(8)),
            ).takeIf { !isLocal(c.getString(8)) }
        }.filterNotNull()
        val found = servers.mapNotNull { use ->
            val (pkg, server) = use.contacts.pkg to use.contacts.server
            val app = index.value?.byPkg?.get(pkg)?.takeIf { !it.system } ?: return@mapNotNull null
            if (config.value.apps[pkg]?.kept == true || isAnswered(pkg, server) || Graph.lists.tracker(server) != null) return@mapNotNull null
            guess(use, app.name, now, scan.value[pkg].orEmpty().any { it.isSuspicious })
        }
        if (found.isEmpty()) return
        found.forEach { g ->
            db.writableDatabase.execSQL(
                """INSERT OR REPLACE INTO guess(pkg, app, server, time, points, why, asked)
                   VALUES(?, ?, ?, ?, ?, ?, COALESCE((SELECT asked FROM guess WHERE pkg=? AND server=?), 0))""",
                arrayOf<Any>(g.pkg, g.app, g.server, g.time, g.points, g.why, g.pkg, g.server),
            )
        }
        alertChanges.update { it + 1 }
        if (engineLearns(Graph.settings.state.value.engineSince, now)) return
        val left = MAX_QUESTIONS - db.query("SELECT 1 FROM guess WHERE asked>=?", today()) { 1 }.size
        found.sortedByDescending { it.points }
            .filter { !db.exists("SELECT 1 FROM guess WHERE pkg=? AND server=? AND asked>0", it.pkg, it.server) }
            .take(left.coerceAtLeast(0)).forEach { g ->
                alert(
                    Severity.WATCH, RiskReason.Kind.TRAFFIC, "${g.app} uses a suspicious server",
                    "${g.server}. ${g.why}. Not blocked yet", g.pkg, null, prefs.notifyHighRisk, g.server,
                )
                db.writableDatabase.execSQL("UPDATE guess SET asked=? WHERE pkg=? AND server=?", arrayOf<Any>(now, g.pkg, g.server))
            }
    }

    private fun checkWatched(now: Long, since: Long) {
        val apps = index.value?.byPkg ?: return
        watchList.forget { it in apps }
        val watched = watchList.all { apps[it]?.name }
        if (watched.isEmpty()) return
        val notify = Graph.settings.state.value.notifyHighRisk
        watched.forEach { app ->
            val found = watchList.check(
                app.pkg, since, now, appState(app.pkg, now), { Formatter.formatShortFileSize(context, it) }, ::judge,
            )
            // New access to the screen, notifications or phone controls has its own alert for every app.
            val (risky, checked) = found.filterNot { it.kind == WatchItem.Kind.ACCESS && it.note.isEmpty() }
                .partition { it.state == WatchItem.State.RISKY }
            if (risky.isNotEmpty()) alert(
                Severity.WATCH, RiskReason.Kind.TRAFFIC, "${app.name} did something unusual", watchText(risky),
                app.pkg, null, notify, repeats = true,
            )
            if (checked.isNotEmpty()) alert(
                Severity.WATCH, RiskReason.Kind.TRAFFIC, "${app.name} has new activity", watchText(checked), app.pkg, null, notify,
            )
        }
        watchList.ended(now).forEach { pkg ->
            val app = watched.first { it.pkg == pkg }
            alert(
                Severity.WATCH, RiskReason.Kind.TRAFFIC, "The watch time of ${app.name} is over",
                "${app.unusual.size} unusual. Open the Watch list to keep watching, trust or uninstall it", pkg, null, notify,
            )
        }
        val last = Graph.settings.state.value.watchSummary
        if (now - last < WEEK) return
        Graph.settings.update { it.copy(watchSummary = now) }
        if (last == 0L) return
        val names = watched.filter { app -> app.unusual.any { it.time > now - WEEK } }.map { it.name }
        alert(
            Severity.WATCH, RiskReason.Kind.TRAFFIC, "Your watch list this week",
            "Apps watched: ${watched.size}. " + if (names.isEmpty()) "Nothing unusual" else "Unusual: ${names.joinToString()}",
            null, null, notify,
        )
    }

    private fun watchText(items: List<WatchItem>) = items.take(3).joinToString("\n") {
        if (it.kind == WatchItem.Kind.DATA) it.note else "${it.value}. ${it.note}"
    } + if (items.size > 3) "\nand ${items.size - 3} more in the Watch list" else ""

    /** What Netcheck knows about a server that is new for a watched app. */
    private fun judge(c: Contact): Pair<WatchItem.State, String> {
        val lists = Graph.lists
        val place = if (c.country == UNKNOWN_COUNTRY) "" else " in ${lists.countryName(c.country)}"
        val bad = lists.badServer(c.host ?: c.ip)
        return when {
            bad != null -> WatchItem.State.RISKY to "$bad$place"
            lists.riskyAddress(c.ip) -> WatchItem.State.RISKY to "Its address is on the HaGeZi threat list$place"
            c.country != UNKNOWN_COUNTRY && lists.isNotFree(c.country) -> WatchItem.State.RISKY to "A server$place, which is rated not free"
            c.host?.let(lists::tracker) != null -> WatchItem.State.CHECKED to "Ads or tracking$place, on no threat list"
            else -> WatchItem.State.CHECKED to "A server$place, on no threat list"
        }
    }

    private fun appState(pkg: String, now: Long): List<WatchItem> {
        val pm = context.packageManager
        val info = try {
            pm.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS)
        } catch (_: PackageManager.NameNotFoundException) {
            return emptyList()
        }
        val source = installer(pm, pkg)?.let { loadApp(context, it)?.name ?: it } ?: "an unknown source"
        return granted(info).mapNotNull(PRIVATE_DATA::get).distinct().map {
            WatchItem(WatchItem.Kind.ACCESS, "Can use your $it", now, WatchItem.State.RISKY, "Turn it off in Android settings if you did not allow it")
        } + scan.value[pkg].orEmpty().filter { it.isAccess }.map {
            WatchItem(WatchItem.Kind.ACCESS, it.title, now, WatchItem.State.RISKY, "")
        } + WatchItem(WatchItem.Kind.SOURCE, "Installed by $source", now, WatchItem.State.RISKY, "Its last update came from somewhere else") +
            WatchItem(WatchItem.Kind.VERSION, "Version ${info.versionName}", info.lastUpdateTime, WatchItem.State.NORMAL, "")
    }

    /** Warns about new behavior, and about apps whose signs together have become a high risk. */
    private fun warn(before: Reasons, after: Reasons) = after.forEach { (pkg, all) ->
        if (config.value.apps[pkg]?.kept == true) return@forEach
        val name = index.value?.byPkg?.get(pkg)?.name ?: return@forEach
        // The app list counts trackers in its own way.
        val reasons = all.filter { it.kind != RiskReason.Kind.TRACKER }
        val old = before[pkg].orEmpty().filter { it.kind != RiskReason.Kind.TRACKER }
        reasons.filter { it.kind == RiskReason.Kind.TRAFFIC && old.none { o -> o.title == it.title } }.forEach {
            alertOnce(Severity.WATCH, it.kind, "$name ${it.title.replaceFirstChar(Char::lowercase)}", it.detail, pkg)
        }
        // List matches have their own alert.
        val isHigh = riskOf(reasons) == Risk.HIGH && riskOf(old) != Risk.HIGH && reasons.none { it.isListMatch }
        if (isHigh) {
            alertOnce(
                Severity.HIGH, reasons.maxBy { it.kind.points }.kind, "$name has several warning signs",
                reasons.joinToString(". ") { it.title }, pkg,
            )
        }
    }

    /** [alert] repeats each day. This one stays quiet as long as the first alert is kept. */
    private fun alertOnce(severity: Severity, kind: RiskReason.Kind, title: String, detail: String, pkg: String) {
        if (!db.exists("SELECT 1 FROM alert WHERE title=? AND pkg=? LIMIT 1", title, pkg)) alert(severity, kind, title, detail, pkg, null)
    }

    private fun findInstallers() {
        val apps = index.value ?: return
        val pm = context.packageManager
        val before = System.currentTimeMillis() - HOUR
        installers.value = pm.getInstalledPackages(PackageManager.GET_PERMISSIONS).filter {
            val pkg = it.packageName
            Manifest.permission.REQUEST_INSTALL_PACKAGES in it.requestedPermissions.orEmpty() && pkg !in STORES &&
                apps.byPkg[pkg]?.system == false && config.value.apps[pkg]?.kept != true && installer(pm, pkg) !in STORES
        }.mapNotNull { apps.byPkg[it.packageName]?.uid }.associateWith { uid ->
            db.query(
                "SELECT DISTINCT COALESCE(host, daddr) FROM conn WHERE uid=? AND status<>'BLOCKED' AND time<?", uid, before,
            ) { it.getString(0) }.toSet()
        }
    }

    private fun saveSlot(sql: SQLiteDatabase, id: Long) {
        sql.execSQL("INSERT OR IGNORE INTO slot(slot) VALUES(?)", arrayOf<Any>(id))
        sql.execSQL(
            "UPDATE slot SET sent=sent+?, received=received+?, flagged=flagged+?, connections=connections+?, blocked=blocked+? WHERE slot=?",
            arrayOf<Any>(slot.sent, slot.received, slot.flagged, slot.connections, slot.blocked, id),
        )
    }

    private fun trim() {
        trimmed = System.currentTimeMillis()
        val oldest = trimmed - Graph.settings.state.value.keepDays * DAY
        db.writableDatabase.transaction {
            execSQL("DELETE FROM conn WHERE time<?", arrayOf<Any>(oldest))
            execSQL("DELETE FROM alert WHERE time<?", arrayOf<Any>(oldest))
            execSQL("DELETE FROM slot WHERE slot<?", arrayOf<Any>(oldest / SLOT))
            execSQL("DELETE FROM guess WHERE time<?", arrayOf<Any>(trimmed - 30 * DAY))
        }
    }

    /** Started late because the engine is created after the store. */
    private fun watchEngine() {
        if (watchingEngine) return
        watchingEngine = true
        scope.launch {
            Graph.engine.running.drop(1).collect { running ->
                if (!running) enqueue { live.values.forEach { close(it, System.currentTimeMillis()) } }
            }
        }
    }

    private fun appFor(uid: Int): Installed = when (val key = uidKey(uid)) {
        -1 -> Installed(UNKNOWN_PKG, -1, "Unknown app", false)
        HOTSPOT_UID -> Installed(HOTSPOT_PKG, HOTSPOT_UID, "Hotspot devices", false)
        SYSTEM_UID -> Installed(SYSTEM_PKG, SYSTEM_UID, "Android system", true)
        else -> index.value?.byUid?.get(key)
            ?: context.packageManager.getPackagesForUid(key)?.minOrNull()?.let { loadApp(context, it) }
            ?: Installed("uid:$uid", uid, "Uninstalled app $uid", false)
    }

    /** More than 3 apps say nothing about which one it was. */
    private fun askerNames(uids: Set<Int>): String? = uids.map { appFor(it).name }.distinct()
        .takeIf { it.size in 1..3 }?.joinToString(" or ")

    private fun appInstalled(pkg: String) {
        val app = loadApp(context, pkg) ?: return
        val name = app.name
        val prefs = Graph.settings.state.value
        val outside = installer(context.packageManager, pkg) !in STORES
        val now = System.currentTimeMillis()
        // The user may cancel an installation, so a choice counts for a short time.
        val internet = expected.remove(pkg)?.takeIf { now - it.second < 10 * MINUTE }?.first
        val hold = if (internet != null) !internet else prefs.blockNewApps || prefs.holdSideloaded && outside
        if (prefs.watchNewApps && !app.system) watchList.start(pkg, 1, now)
        if (hold) {
            putRule(RuleKind.APP, pkg, name)
            config.value = db.config()
        }
        // shortcut: no alert kind exists for new apps, replace SIDELOADED when Models.kt gets one.
        val id = alert(
            Severity.WATCH, RiskReason.Kind.SIDELOADED, "New app installed: $name",
            when {
                !hold -> "Not blocked"
                outside -> "Not from a known app store. No internet until you allow it"
                else -> "No internet until you allow it"
            },
            pkg, null, prefs.notifyNewApps, if (hold) "" else null, repeats = true,
        )
        if (hold && id != null) held[pkg] = id
        postNotifications()
    }

    private fun mayNotify(severity: Severity, kind: RiskReason.Kind): Boolean {
        val prefs = Graph.settings.state.value
        return severity == Severity.HIGH && if (kind == RiskReason.Kind.COUNTRY) prefs.notifyCountries else prefs.notifyHighRisk
    }

    /** At most one per app and cause per day. The title is the cause. */
    private fun alert(
        severity: Severity, kind: RiskReason.Kind, title: String, detail: String, pkg: String?, connId: Long?,
        notify: Boolean = mayNotify(severity, kind), ask: String? = null, repeats: Boolean = false,
    ): Long? {
        val repeat = db.exists(
            "SELECT 1 FROM alert WHERE time>=? AND kind=? AND title=? AND COALESCE(pkg, detail)=? AND COALESCE(ask, '')=? LIMIT 1",
            today(), kind.name, title, pkg ?: detail, ask.orEmpty(),
        )
        if (repeat && !repeats) return null
        val now = System.currentTimeMillis()
        val id = db.writableDatabase.insertOrThrow(
            "alert", null,
            contentValuesOf(
                "time" to now, "severity" to severity.name, "kind" to kind.name, "title" to title, "detail" to detail,
                "pkg" to pkg, "conn" to connId, "ask" to ask,
            ),
        )
        if (notify) notifications.add(Alert(id, now, severity, kind, title, detail, pkg, connId, ask))
        newAlerts = true
        return id
    }

    /** Call after the transaction, because readers only see saved alerts. */
    private fun postNotifications() {
        if (newAlerts) {
            newAlerts = false
            alertChanges.update { it + 1 }
        }
        val manager = context.getSystemService(NotificationManager::class.java)
        if (notifications.isNotEmpty() && manager.areNotificationsEnabled()) {
            val open = context.packageManager.getLaunchIntentForPackage(context.packageName)
                ?.let { PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE) }
            notifications.forEach {
                manager.notify(
                    CHANNEL, it.id.toInt(),
                    Notification.Builder(context, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_warning)
                        .setContentTitle(it.title).setContentText(it.detail).setContentIntent(open).setAutoCancel(true).setOnlyAlertOnce(true)
                        .setStyle(Notification.BigTextStyle().bigText(it.detail))
                        .apply { alertActions(context, it, it.pkg in config.value.blockedApps).forEach(::addAction) }.build(),
                )
            }
        }
        notifications.clear()
    }

    private fun putRule(kind: RuleKind, value: String, label: String, enabled: Boolean = true) {
        db.writableDatabase.insertWithOnConflict(
            "rule", null, contentValuesOf("kind" to kind.name, "value" to value, "label" to label, "enabled" to enabled),
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    // Reads. Traffic refreshes at most once a second because flush waits that long.

    private val uses = traffic.map {
        db.query(
            """SELECT pkg, country, tracker, status, COUNT(*), SUM(sent), SUM(received), SUM(encrypted=0)
               FROM conn GROUP BY pkg, country, tracker, status""",
        ) {
            Use(
                it.getString(0), it.getString(1), it.getStringOrNull(2), it.getString(3) == ConnStatus.BLOCKED.name,
                it.getInt(4), it.getLong(5), it.getLong(6), it.getInt(7),
            )
        }
    }.shared()

    override val totals: Flow<Totals> = traffic.map {
        val now = System.currentTimeMillis() / SLOT
        val day = db.query("SELECT SUM(sent), SUM(received), SUM(connections), SUM(blocked) FROM slot WHERE slot>=?", today() / SLOT) {
            longArrayOf(it.getLong(0), it.getLong(1), it.getLong(2), it.getLong(3))
        }.first()
        val buckets = db.query("SELECT slot, sent+received, flagged FROM slot WHERE slot>?", now - 24) {
            it.getLong(0) to Bucket(it.getLong(1), it.getLong(2))
        }.toMap()
        Totals(day[0], day[1], day[2].toInt(), day[3].toInt(), (now - 23..now).map { buckets[it] ?: Bucket(0, 0) })
    }.shared()

    override val apps = combine(
        uses, config, combine(scan, behavior, ::merge), index.filterNotNull(), Graph.settings.state.map { it.adBlocking }.distinctUntilChanged(),
    ) { uses, config, scan, index, adBlocking ->
        buildApps(
            uses, config, adBlocking, scan, index, { storedApp(it) }, { Graph.lists.isNotFree(it) }, { Graph.lists.countryName(it) },
            { Formatter.formatShortFileSize(context, it) },
        )
    }.shared()

    override val countries = combine(uses, config) { uses, config ->
        val used = uses.groupBy { it.country }
        val blocked = config.rules.filter { it.enabled && it.kind == RuleKind.COUNTRY }.map { it.value }.toSet()
        (Locale.getISOCountries().filter { Graph.lists.isNotFree(it) } + used.keys + blocked).distinct().map { code ->
            val own = used[code].orEmpty()
            CountryUse(
                code, Graph.lists.countryName(code), Graph.lists.isNotFree(code), code !in blocked,
                own.distinctBy { it.pkg }.size, own.sumOf { it.connections }, own.sumOf { it.sent + it.received },
            )
        }.sortedWith(compareByDescending<CountryUse> { it.bytes }.thenByDescending { it.connections }.thenBy { it.allowed }.thenBy { it.code != "CN" }.thenBy { it.name })
    }.shared()

    override val alerts = alertChanges.map {
        db.query("SELECT $ALERT_COLUMNS FROM alert ORDER BY time DESC, id DESC LIMIT 500") { it.toAlert() }
    }.shared()

    override val blocked = traffic.map {
        // SQLite takes the other columns from the row with the latest time.
        db.query(
            """SELECT pkg, app, COALESCE(host, daddr), COUNT(*), MAX(time), COALESCE(reason, ''), id FROM conn
               WHERE status='BLOCKED' AND COALESCE(reason, '') NOT LIKE 'App is blocked%'
               GROUP BY pkg, COALESCE(host, daddr) ORDER BY MAX(time) DESC LIMIT 500""",
        ) { BlockedServer(it.getString(0), it.getString(1), it.getString(2), it.getInt(3), it.getLong(4), it.getString(5), it.getLong(6)) }
    }.shared()

    override val guesses = alertChanges.map {
        db.query("SELECT pkg, app, server, time, points, why, asked FROM guess ORDER BY points DESC, time DESC LIMIT 200") {
            Guess(it.getString(0), it.getString(1), it.getString(2), it.getLong(3), it.getInt(4), it.getString(5), it.getLong(6))
        }
    }.shared()

    override val allowedOnce = MutableStateFlow<Set<String>>(emptySet())

    override val rules = config.map { it.rules }.distinctUntilChanged()

    override val watched = combine(watchList.changes, index.filterNotNull()) { _, index ->
        watchList.all { index.byPkg[it]?.name }
    }.shared()

    override fun connections(query: String, filter: ConnFilter, pkg: String?, limit: Int): Flow<List<Conn>> {
        val where = ArrayList<String>()
        val args = ArrayList<Any>()
        when (filter) {
            ConnFilter.ALL -> Unit
            ConnFilter.UNENCRYPTED -> where.add("encrypted=0")
            ConnFilter.BLOCKED -> where.add("status='BLOCKED'")
            ConnFilter.NOT_FREE -> where.add("not_free=1")
        }
        if (pkg != null) {
            where.add("pkg=?")
            args.add(pkg)
        }
        val text = query.trim()
        if (text.isNotEmpty()) {
            val columns = listOf("app", "host", "daddr", "owner", "tracker")
            val codes = Locale.getISOCountries().filter {
                it.equals(text, true) || Graph.lists.countryName(it).contains(text, true)
            }
            val tests = columns.map { "$it LIKE ? ESCAPE '\\'" } + "country IN (${codes.joinToString { "?" }})"
            where.add(tests.joinToString(" OR ", "(", ")"))
            columns.forEach { _ -> args.add(likeContains(text)) }
            args.addAll(codes)
        }
        args.add(limit)
        val sql = "SELECT $CONN_COLUMNS FROM conn" + (if (where.isEmpty()) "" else where.joinToString(" AND ", " WHERE ")) +
            " ORDER BY time DESC, id DESC LIMIT ?"
        return traffic.map { db.query(sql, *args.toTypedArray()) { it.toConn() } }.distinctUntilChanged().flowOn(Dispatchers.IO)
    }

    override fun connection(id: Long): Flow<Conn?> = traffic.map {
        db.query("SELECT $CONN_COLUMNS FROM conn WHERE id=?", id) { it.toConn() }.firstOrNull()
    }.distinctUntilChanged().flowOn(Dispatchers.IO)

    override suspend fun clues(conn: Conn): Clues = withContext(Dispatchers.IO) {
        if (conn.daddr.isEmpty()) return@withContext Clues()
        Clues(
            names = db.query(
                "SELECT host FROM conn WHERE daddr=? AND host IS NOT NULL GROUP BY host ORDER BY MAX(time) DESC LIMIT 5",
                conn.daddr,
            ) { it.getString(0) },
            apps = db.query(
                "SELECT app FROM conn WHERE daddr=? AND uid>=0 GROUP BY pkg ORDER BY COUNT(*) DESC LIMIT 5", conn.daddr,
            ) { it.getString(0) },
            // Apps can share a TCP port when the servers differ, so only UDP is a clue.
            samePort = if (conn.protocol != 17) emptyList() else db.query(
                """SELECT DISTINCT app FROM conn WHERE protocol=17 AND sport=? AND uid>=0
                    AND time<=? AND (ended IS NULL OR ended>=?)""",
                conn.sport, conn.time + MINUTE, conn.time - MINUTE,
            ) { it.getString(0) },
        )
    }

    private fun <T> Flow<T>.shared(): Flow<T> =
        distinctUntilChanged().flowOn(Dispatchers.IO).shareIn(scope, SharingStarted.WhileSubscribed(5000), 1)

    private fun storedApp(pkg: String): Pair<Int, String>? =
        db.query("SELECT uid, app FROM conn WHERE pkg=? ORDER BY time DESC LIMIT 1", pkg) { it.getInt(0) to it.getString(1) }.firstOrNull()

    // Edits by the user.

    private suspend fun edit(block: () -> Unit) {
        withContext(writer) {
            block()
            config.value = db.config()
        }
    }

    internal fun backup() = writeRules(config.value)

    internal suspend fun restore(saved: Config) = edit {
        db.writableDatabase.transaction {
            delete("rule", null, null)
            delete("app", null, null)
            saved.rules.forEach { putRule(it.kind, it.value, it.label, it.enabled) }
            saved.apps.forEach { (pkg, choice) -> saveChoice(pkg, choice) }
        }
    }

    private fun choose(pkgs: List<String>, change: (AppChoice) -> AppChoice) = pkgs.forEach {
        saveChoice(it, change(config.value.apps[it] ?: AppChoice()))
    }

    private fun saveChoice(pkg: String, new: AppChoice) {
        db.writableDatabase.replaceOrThrow(
            "app", null,
            contentValuesOf("pkg" to pkg, "wifi" to new.wifi, "mobile" to new.mobile, "trackers" to new.blockTrackers, "kept" to new.kept,
                "ads_allowed" to new.allowAds),
        )
    }

    override suspend fun setAppBlocked(pkg: String, blocked: Boolean) = edit { putBlock(pkg, blocked) }

    private fun putBlock(pkg: String, blocked: Boolean) {
        val all = siblings(context, pkg)
        if (blocked) {
            val target = if (pkg in all) pkg else all.first()
            putRule(RuleKind.APP, target, index.value?.byPkg?.get(target)?.name ?: storedApp(target)?.second ?: target)
        } else {
            (all + pkg).forEach { db.writableDatabase.delete("rule", "kind='APP' AND value=?", arrayOf(it)) }
        }
    }

    override suspend fun setAppNetwork(pkg: String, wifi: Boolean, mobile: Boolean) = edit {
        // Off for both is the same as a blocked app, so unblocking turns both on again.
        val blocked = !wifi && !mobile
        putBlock(pkg, blocked)
        choose(siblings(context, pkg)) { it.copy(wifi = wifi || blocked, mobile = mobile || blocked) }
    }

    override suspend fun setBlockTrackers(pkg: String, block: Boolean) {
        val mode = Graph.settings.state.value.adBlocking
        val turnOn = block && mode == AdBlocking.OFF
        edit {
            // Apps chosen before ad blocking was turned off must not come back with this one.
            if (turnOn) db.writableDatabase.execSQL("UPDATE app SET trackers=0")
            choose(siblings(context, pkg)) {
                if (mode == AdBlocking.ALL) it.copy(allowAds = !block) else it.copy(blockTrackers = block)
            }
        }
        if (turnOn) Graph.settings.update { it.copy(adBlocking = AdBlocking.CHOSEN) }
    }

    override suspend fun setKept(pkg: String, kept: Boolean) {
        edit { choose(listOf(pkg)) { it.copy(kept = kept) } }
        withContext(writer) { findInstallers() }
    }

    override suspend fun setTrusted(pkg: String, trusted: Boolean) {
        edit {
            choose(siblings(context, pkg)) {
                it.copy(kept = trusted, allowAds = trusted, blockTrackers = it.blockTrackers && !trusted)
            }
        }
        withContext(writer) { findInstallers() }
    }

    override suspend fun setAnswer(pkg: String?, server: String, allow: Boolean?) = edit {
        val key = answerKey(pkg, server)
        allowedOnce.update { it - key }
        val name = pkg?.let { index.value?.byPkg?.get(it)?.name ?: storedApp(it)?.second ?: it } ?: "every app"
        if (allow != null) putRule(RuleKind.ALLOW, key, name, allow)
        else db.writableDatabase.delete("rule", "kind='ALLOW' AND value=?", arrayOf(key))
    }

    override suspend fun allowOnce(pkg: String?, server: String) {
        val key = answerKey(pkg, server)
        allowedOnce.update { it + key }
        // shortcut: the timer stops while the phone sleeps, save the end time if an hour must be exact
        scope.launch {
            delay(HOUR)
            allowedOnce.update { it - key }
        }
    }

    override suspend fun watch(pkg: String, months: Int?) = withContext(writer) {
        val now = System.currentTimeMillis()
        if (months == null) watchList.trust(pkg) else watchList.start(pkg, months, now)
        if (months != null) checkWatched(now, now - DAY)
    }

    override suspend fun markNormal(pkg: String) = withContext(writer) { watchList.markNormal(pkg) }

    override suspend fun expectInstall(pkg: String, internet: Boolean) = withContext(writer) {
        expected[pkg] = internet to System.currentTimeMillis()
    }

    override suspend fun answer(alertId: Long, allow: Boolean) {
        val alert = db.query("SELECT $ALERT_COLUMNS FROM alert WHERE id=?", alertId) { it.toAlert() }.firstOrNull() ?: return
        val server = alert.ask ?: return
        val name = alert.pkg?.let { index.value?.byPkg?.get(it)?.name ?: storedApp(it)?.second ?: it } ?: "every app"
        edit {
            if (server.isNotEmpty()) putRule(RuleKind.ALLOW, answerKey(alert.pkg, server), name, enabled = allow)
            else alert.pkg?.let { putBlock(it, !allow) }
        }
        context.getSystemService(NotificationManager::class.java).cancel(CHANNEL, alertId.toInt())
    }

    override suspend fun setCountryAllowed(code: String, allowed: Boolean) {
        if (allowed) {
            edit { db.writableDatabase.delete("rule", "kind='COUNTRY' AND value=?", arrayOf(code.uppercase())) }
        } else {
            addRule(RuleKind.COUNTRY, code, "")
        }
    }

    override suspend fun addRule(kind: RuleKind, value: String, label: String) {
        val clean = when (kind) {
            RuleKind.COUNTRY, RuleKind.CALL_COUNTRY -> value.trim().uppercase()
            RuleKind.SERVER -> value.trim().lowercase().removePrefix("*.").trim('.')
            RuleKind.APP, RuleKind.NUMBER, RuleKind.ALLOW -> value.trim()
        }
        if (clean.isEmpty() || clean == UNKNOWN_COUNTRY) return
        val name = label.ifBlank { if (kind == RuleKind.COUNTRY || kind == RuleKind.CALL_COUNTRY) Graph.lists.countryName(clean) else clean }
        edit { putRule(kind, clean, name) }
    }

    override suspend fun blockNumbers(numbers: Collection<String>) = edit {
        db.writableDatabase.transaction { numbers.forEach { putRule(RuleKind.NUMBER, it, it) } }
    }

    override suspend fun setRuleEnabled(id: Long, enabled: Boolean) = edit {
        db.writableDatabase.update("rule", contentValuesOf("enabled" to enabled), "id=?", arrayOf(id.toString()))
    }

    override suspend fun deleteRule(id: Long) = edit { db.writableDatabase.delete("rule", "id=?", arrayOf(id.toString())) }

    override suspend fun addAlert(
        severity: Severity, kind: RiskReason.Kind, title: String, detail: String, pkg: String?, connId: Long?, ask: String?,
    ) {
        withContext(writer) {
            alert(severity, kind, title, detail, pkg, connId, ask = ask)
            postNotifications()
        }
    }

    override suspend fun setScanReasons(reasons: Map<String, List<RiskReason>>, first: Boolean) {
        withContext(writer) {
            val old = scan.value
            db.writableDatabase.transaction {
                delete("scan", null, null)
                reasons.forEach { (pkg, list) ->
                    list.forEach {
                        insertOrThrow("scan", null, contentValuesOf("pkg" to pkg, "kind" to it.kind.name, "title" to it.title, "detail" to it.detail))
                    }
                }
            }
            scan.value = reasons.filterValues { it.isNotEmpty() }
            blockMalware(old)
            reportHeld()
            if (!first) reasons.forEach { (pkg, list) ->
                val access = list.filter { it.isAccess } - old[pkg].orEmpty().toSet()
                alertNewAccess(pkg, access)
                if (access.isNotEmpty() && watchList.isTrusted(pkg)) watchList.start(pkg, 1, System.currentTimeMillis())
            }
            warn(merge(old, behavior.value), merge(scan.value, behavior.value))
            postNotifications()
        }
    }

    /** Stalkerware only gets a question, because an app that goes silent can alert the person who installed it. */
    private fun blockMalware(old: Reasons) {
        fun isMalware(list: List<RiskReason>?) = list.orEmpty().any { it.kind == RiskReason.Kind.MALWARE }
        if (!Graph.settings.state.value.blockMalware) return
        val found = scan.value.filter { (pkg, list) -> isMalware(list) && !isMalware(old[pkg]) && config.value.apps[pkg]?.kept != true }
        found.keys.forEach { putBlock(it, true) }
        if (found.isNotEmpty()) config.value = db.config()
    }

    /** Adds the scan result to the alert about a new app. */
    private fun reportHeld() {
        for (pkg in held.keys.filter { it in scan.value }) {
            val id = held.remove(pkg)
            val signs = scan.value.getValue(pkg).filter { it.kind != RiskReason.Kind.SIDELOADED }.joinToString { it.title }
            val detail = "No internet until you allow it. " + if (signs.isEmpty()) "Only its source is unusual" else "Scan: $signs"
            db.writableDatabase.update("alert", contentValuesOf("detail" to detail), "id=?", arrayOf(id.toString()))
            if (Graph.settings.state.value.notifyNewApps && pkg in config.value.blockedApps) {
                db.query("SELECT $ALERT_COLUMNS FROM alert WHERE id=?", id!!) { it.toAlert() }.forEach(notifications::add)
            }
            newAlerts = true
        }
    }

    private fun alertNewAccess(pkg: String, access: List<RiskReason>) {
        val name = index.value?.byPkg?.get(pkg)?.name ?: loadApp(context, pkg)?.name ?: return
        access.forEach {
            alert(
                Severity.WATCH, it.kind, "$name ${it.title.replaceFirst("Can ", "can now ")}",
                "If you did not allow this, turn it off in Android settings.", pkg, null,
                Graph.settings.state.value.notifyHighRisk,
            )
        }
    }

    override suspend fun clearHistory() {
        withContext(writer) {
            while (queue.tryReceive().isSuccess) Unit
            live.clear()
            attempts.clear()
            seen.clear()
            behavior.value = emptyMap()
            db.writableDatabase.transaction {
                delete("conn", null, null)
                delete("slot", null, null)
                delete("alert", null, null)
                delete("guess", null, null)
            }
            watchList.clear()
            // Shared copies hold the same records. A running recording is still being written.
            File(context.cacheDir, "export").listFiles()
                ?.filter { it.extension == "csv" || !Graph.engine.recordingPcap.value }?.forEach { it.delete() }
            traffic.update { it + 1 }
            alertChanges.update { it + 1 }
        }
    }

    override suspend fun exportCsv(context: Context): Uri = withContext(Dispatchers.IO) {
        val file = File(context.cacheDir, "export").apply { mkdirs() }.resolve("netcheck-connections.csv")
        file.bufferedWriter().use { writeCsv(it, "") }
        FileProvider.getUriForFile(context, "org.netcheck.app.files", file)
    }

    override suspend fun csv(pkg: String, since: Long) = withContext(Dispatchers.IO) {
        StringWriter().also { writeCsv(it, "WHERE pkg=? AND time>=?", pkg, since.toString()) }.toString()
    }

    private fun writeCsv(out: Writer, where: String, vararg args: String) {
        out.write(
            csvLine(
                listOf(
                    "Time", "App", "Package", "Protocol", "Server", "Address", "Port", "Country", "Owner", "Sent bytes",
                    "Received bytes", "Status", "Encrypted", "Tracker", "Block reason",
                ),
            ),
        )
        db.readableDatabase.rawQuery("SELECT $CONN_COLUMNS FROM conn $where ORDER BY time DESC, id DESC", args).use { rows ->
            while (rows.moveToNext()) out.write(csvLine(rows.toConn().cells()))
        }
    }

    private fun Conn.cells(): List<Any?> = listOf(
        Instant.ofEpochMilli(time), appName, pkg,
        when (protocol) {
            6 -> "TCP"
            17 -> "UDP"
            1, 58 -> "ICMP"
            else -> protocol
        },
        host, daddr, dport, country, owner, sent, received, status, encrypted?.let { if (it) "Yes" else "No" }, tracker, blockReason,
    )

    private fun today() = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
}
