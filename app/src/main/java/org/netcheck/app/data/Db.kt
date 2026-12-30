package org.netcheck.app.data

import android.content.Context
import android.database.Cursor
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.getStringOrNull
import org.netcheck.app.core.AdBlocking
import org.netcheck.app.core.Alert
import org.netcheck.app.core.Conn
import org.netcheck.app.core.ConnStatus
import org.netcheck.app.core.Graph
import org.netcheck.app.core.RiskReason
import org.netcheck.app.core.Rule
import org.netcheck.app.core.RuleKind
import org.netcheck.app.core.Severity

internal data class AppChoice(
    val wifi: Boolean = true, val mobile: Boolean = true, val blockTrackers: Boolean = false, val kept: Boolean = false,
    val allowAds: Boolean = false,
) {
    /** The chosen and the allowed apps are separate lists, so a change of [mode] keeps both. */
    fun blocksAds(mode: AdBlocking) = when (mode) {
        AdBlocking.OFF -> false
        AdBlocking.ALL -> !allowAds
        AdBlocking.CHOSEN -> blockTrackers
    }
}

internal data class Config(val rules: List<Rule>, val apps: Map<String, AppChoice>) {
    val blockedApps = rules.filter { it.enabled && it.kind == RuleKind.APP }.map { it.value }.toSet()
}

internal class Db(context: Context) : SQLiteOpenHelper(context, "netcheck.db", null, 7) {
    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        listOf(
            """CREATE TABLE conn(id INTEGER PRIMARY KEY AUTOINCREMENT, uid INTEGER NOT NULL, pkg TEXT NOT NULL, app TEXT NOT NULL,
                time INTEGER NOT NULL, ended INTEGER, protocol INTEGER NOT NULL, sport INTEGER NOT NULL, daddr TEXT NOT NULL,
                dport INTEGER NOT NULL, host TEXT, country TEXT NOT NULL, owner TEXT, sent INTEGER NOT NULL, received INTEGER NOT NULL,
                status TEXT NOT NULL, encrypted INTEGER, tracker TEXT, reason TEXT, preview TEXT, not_free INTEGER NOT NULL,
                asked_by TEXT, sent_off INTEGER NOT NULL DEFAULT 0, received_off INTEGER NOT NULL DEFAULT 0)""",
            "CREATE INDEX conn_time ON conn(time)",
            "CREATE INDEX conn_pkg ON conn(pkg, time)",
            "CREATE INDEX conn_status ON conn(status, time)",
            "CREATE INDEX conn_plain ON conn(time) WHERE encrypted=0",
            "CREATE INDEX conn_not_free ON conn(time) WHERE not_free=1",
            "CREATE INDEX conn_use ON conn(pkg, country, tracker, status, encrypted, sent, received)",
            // Traffic per 5 minutes, because a connection row only has its total.
            """CREATE TABLE slot(slot INTEGER PRIMARY KEY, sent INTEGER NOT NULL DEFAULT 0, received INTEGER NOT NULL DEFAULT 0,
                flagged INTEGER NOT NULL DEFAULT 0, connections INTEGER NOT NULL DEFAULT 0, blocked INTEGER NOT NULL DEFAULT 0)""",
            """CREATE TABLE alert(id INTEGER PRIMARY KEY AUTOINCREMENT, time INTEGER NOT NULL, severity TEXT NOT NULL, kind TEXT NOT NULL,
                title TEXT NOT NULL, detail TEXT NOT NULL, pkg TEXT, conn INTEGER, ask TEXT)""",
            "CREATE INDEX alert_time ON alert(time)",
            """CREATE TABLE rule(id INTEGER PRIMARY KEY AUTOINCREMENT, kind TEXT NOT NULL, value TEXT NOT NULL, label TEXT NOT NULL,
                enabled INTEGER NOT NULL DEFAULT 1, UNIQUE(kind, value))""",
            """CREATE TABLE app(pkg TEXT PRIMARY KEY, wifi INTEGER NOT NULL, mobile INTEGER NOT NULL, trackers INTEGER NOT NULL,
                kept INTEGER NOT NULL, ads_allowed INTEGER NOT NULL DEFAULT 0)""",
            "CREATE TABLE scan(pkg TEXT NOT NULL, kind TEXT NOT NULL, title TEXT NOT NULL, detail TEXT NOT NULL)",
            "INSERT INTO rule(kind, value, label) VALUES('COUNTRY', 'KP', 'North Korea')",
        ).forEach { db.execSQL(it) }
        createWatch(db)
        db.execSQL(CREATE_GUESS)
    }

    private fun createWatch(db: SQLiteDatabase) = listOf(
        // until is 0 for an app that the user trusts.
        """CREATE TABLE watch(pkg TEXT PRIMARY KEY, start INTEGER NOT NULL, months INTEGER NOT NULL, until INTEGER NOT NULL,
            first INTEGER, ended INTEGER NOT NULL DEFAULT 0)""",
        """CREATE TABLE watch_item(pkg TEXT NOT NULL, kind TEXT NOT NULL, value TEXT NOT NULL, time INTEGER NOT NULL,
            state TEXT NOT NULL, note TEXT NOT NULL, PRIMARY KEY(pkg, kind, value))""",
        """CREATE TABLE watch_day(pkg TEXT NOT NULL, day INTEGER NOT NULL, sent INTEGER NOT NULL DEFAULT 0,
            received INTEGER NOT NULL DEFAULT 0, connections INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(pkg, day))""",
    ).forEach { db.execSQL(it) }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 7) db.execSQL(CREATE_GUESS)
        if (oldVersion < 6) createWatch(db)
        if (oldVersion < 5) db.execSQL("ALTER TABLE alert ADD COLUMN ask TEXT")
        if (oldVersion < 4) {
            db.execSQL("ALTER TABLE conn ADD COLUMN sent_off INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE conn ADD COLUMN received_off INTEGER NOT NULL DEFAULT 0")
        }
        if (oldVersion < 3) db.execSQL("ALTER TABLE conn ADD COLUMN asked_by TEXT")
        if (oldVersion >= 2) return
        db.execSQL("ALTER TABLE app ADD COLUMN ads_allowed INTEGER NOT NULL DEFAULT 0")
        // Version 0.1 also blocked the trackers of single apps while the switch for all apps was off.
        if (DatabaseUtils.longForQuery(db, "SELECT COUNT(*) FROM app WHERE trackers<>0", null) > 0) {
            Graph.settings.update { if (it.adBlocking == AdBlocking.OFF) it.copy(adBlocking = AdBlocking.CHOSEN) else it }
        }
    }

    fun <T> query(sql: String, vararg args: Any, row: (Cursor) -> T): List<T> =
        readableDatabase.rawQuery(sql, args.map { it.toString() }.toTypedArray()).use { c ->
            buildList { while (c.moveToNext()) add(row(c)) }
        }

    fun exists(sql: String, vararg args: Any) = query(sql, *args) { true }.isNotEmpty()

    fun config() = Config(
        query("SELECT id, kind, value, label, enabled FROM rule ORDER BY id") {
            Rule(it.getLong(0), RuleKind.valueOf(it.getString(1)), it.getString(2), it.getString(3), it.getInt(4) != 0)
        },
        query("SELECT pkg, wifi, mobile, trackers, kept, ads_allowed FROM app") {
            it.getString(0) to AppChoice(it.getInt(1) != 0, it.getInt(2) != 0, it.getInt(3) != 0, it.getInt(4) != 0, it.getInt(5) != 0)
        }.toMap(),
    )
}

private const val CREATE_GUESS =
    """CREATE TABLE guess(pkg TEXT NOT NULL, app TEXT NOT NULL, server TEXT NOT NULL, time INTEGER NOT NULL,
        points INTEGER NOT NULL, why TEXT NOT NULL, asked INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(pkg, server))"""

internal const val CONN_COLUMNS = "id, uid, pkg, app, time, ended, protocol, sport, daddr, dport, host, country, owner, " +
    "sent, received, status, encrypted, tracker, reason, preview, asked_by"

internal fun Cursor.toConn() = Conn(
    id = getLong(0), uid = getInt(1), pkg = getString(2), appName = getString(3), time = getLong(4),
    endTime = if (isNull(5)) null else getLong(5), protocol = getInt(6), sport = getInt(7), daddr = getString(8), dport = getInt(9),
    host = getStringOrNull(10), country = getString(11), owner = getStringOrNull(12), sent = getLong(13), received = getLong(14),
    status = ConnStatus.valueOf(getString(15)), encrypted = if (isNull(16)) null else getInt(16) != 0,
    tracker = getStringOrNull(17), blockReason = getStringOrNull(18), preview = getStringOrNull(19),
    askedBy = getStringOrNull(20),
)

internal const val ALERT_COLUMNS = "id, time, severity, kind, title, detail, pkg, conn, ask"

internal fun Cursor.toAlert() = Alert(
    getLong(0), getLong(1), Severity.valueOf(getString(2)), RiskReason.Kind.valueOf(getString(3)),
    getString(4), getString(5), getStringOrNull(6), if (isNull(7)) null else getLong(7), getStringOrNull(8),
)

/** Makes % and _ plain characters. Use with ESCAPE '\'. */
internal fun likeContains(text: String) = "%" + text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
