package org.netcheck.app.core

enum class ConnStatus { OPEN, CLOSED, BLOCKED }
enum class Risk { NONE, WATCH, HIGH }
enum class Severity { WATCH, HIGH }

/**
 * [encrypted] is null until the first payload is seen. [country] is ISO 3166 alpha-2, or "??" when unknown.
 * [askedBy] names the apps that looked up this server, only when Android did not name the app. It is a guess.
 */
data class Conn(
    val id: Long, val uid: Int, val pkg: String, val appName: String, val time: Long, val endTime: Long?,
    val protocol: Int, val sport: Int, val daddr: String, val dport: Int, val host: String?, val country: String,
    val owner: String?, val sent: Long, val received: Long, val status: ConnStatus, val encrypted: Boolean?,
    val tracker: String?, val blockReason: String?, val preview: String?, val askedBy: String? = null,
)

/** Saved [names] and [apps] of the same address, and the apps that used the same local port at that time. */
data class Clues(
    val names: List<String> = emptyList(), val apps: List<String> = emptyList(), val samePort: List<String> = emptyList(),
)

data class Decision(val allow: Boolean, val reason: String? = null)

/** [blockTrackers] is the result for this app under the current [AdBlocking]. */
data class AppInfo(
    val pkg: String, val uid: Int, val name: String, val system: Boolean, val risk: Risk, val reasons: List<RiskReason>,
    val countries: List<String>, val trackers: List<String>, val sent: Long, val received: Long, val connections: Int,
    val unencrypted: Int, val blocked: Boolean, val kept: Boolean, val wifi: Boolean, val mobile: Boolean, val blockTrackers: Boolean,
    val installed: Boolean = true,
) {
    val score get() = scoreOf(reasons)
}
data class RiskReason(val kind: Kind, val title: String, val detail: String) {
    /** [points] add up to the risk score of an app. TRAFFIC is suspicious timing, not the size or the place. */
    enum class Kind(val points: Int) {
        SPYWARE(100), MALWARE(100), COUNTRY(HIGH_SCORE), UNENCRYPTED(5), TRACKER(5), PERMISSION(10), HIDDEN(25),
        SIDELOADED(20), SCREEN_READER(25), DEVICE_ADMIN(15), ADWARE(5), TRAFFIC(20),
    }
}

const val HIGH_SCORE = 65

/** 0 to 100. More countries do not add points, because the first one is a high risk already. */
fun scoreOf(reasons: List<RiskReason>) =
    reasons.distinctBy { if (it.kind == RiskReason.Kind.COUNTRY) it.kind else it }.sumOf { it.kind.points }.coerceAtMost(100)

data class CountryUse(val code: String, val name: String, val notFree: Boolean, val allowed: Boolean, val apps: Int, val connections: Int, val bytes: Long)

/** [buckets] are 24 slices of 5 minutes, oldest first. */
data class Totals(val sent: Long, val received: Long, val connections: Int, val blocked: Int, val buckets: List<Bucket>)
data class Bucket(val bytes: Long, val flaggedBytes: Long)

/** [ask] is what the user can decide: empty for the whole app, otherwise a server. WATCH means that nothing was blocked. */
data class Alert(
    val id: Long, val time: Long, val severity: Severity, val kind: RiskReason.Kind, val title: String, val detail: String,
    val pkg: String?, val connId: Long?, val ask: String? = null,
)

/** [connId] is the latest try. */
data class BlockedServer(
    val pkg: String, val app: String, val server: String, val times: Int, val time: Long,
    val reason: String, val connId: Long,
)

/** A server on no list with enough warning signs in [why]. [asked] is the time of the question, or 0. */
data class Guess(
    val pkg: String, val app: String, val server: String, val time: Long, val points: Int,
    val why: String, val asked: Long = 0,
)

enum class RuleKind { APP, COUNTRY, SERVER, NUMBER, CALL_COUNTRY, ALLOW }
/**
 * [value] is a package, country code, host or IP, or E.164 number. Every rule blocks, except ALLOW:
 * its value comes from [answerKey], and it allows the server while enabled and blocks it while disabled.
 */
data class Rule(val id: Long, val kind: RuleKind, val value: String, val label: String, val enabled: Boolean)

/** The answer of the user about [server] for one app, or for every app when Android did not name the app. */
fun answerKey(pkg: String?, server: String) = "${pkg.orEmpty()}|$server"

/** [learnedAt] is the end of the first week, or null before the first connection. [until] can be in the past. */
data class Watched(
    val pkg: String, val name: String, val start: Long, val months: Int, val until: Long, val learnedAt: Long?,
    val items: List<WatchItem>, val days: List<WatchDay>,
) {
    val unusual get() = items.filter { it.state != WatchItem.State.NORMAL }
}
data class WatchDay(val day: Long, val sent: Long, val received: Long, val connections: Int)
/** CHECKED is new for the app, but Netcheck found nothing bad about it. */
data class WatchItem(val kind: Kind, val value: String, val time: Long, val state: State, val note: String) {
    enum class Kind { SERVER, DATA, ACCESS, SOURCE, VERSION }
    enum class State { NORMAL, CHECKED, RISKY }
}

data class ScanReport(val time: Long, val appsChecked: Int, val checks: List<ScanCheck>, val found: List<AppInfo>)
data class ScanCheck(val kind: RiskReason.Kind, val title: String, val matches: List<String>)

enum class CallAction { ALLOWED, SPAM, BLOCKED }
data class CallRecord(val id: Long, val time: Long, val number: String, val country: String, val place: String, val action: CallAction, val note: String?)
/** [warnOnly] marks lists that are not certain enough to end a call. */
data class SpamInfo(val reports: Int, val lastReported: String, val source: String, val warnOnly: Boolean = false)

/** One public list that updates itself. [entries] and [updated] are 0 before the first download. */
data class ListSource(val id: String, val name: String, val purpose: String, val url: String, val license: String, val entries: Int, val updated: Long, val error: String?)
