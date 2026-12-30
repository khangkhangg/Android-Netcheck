package org.netcheck.app.core

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** Started once from App.onCreate. Each part is assigned there and never replaced. */
object Graph {
    lateinit var settings: Settings
    lateinit var lists: Lists
    lateinit var store: Store
    lateinit var policy: Policy
    lateinit var engine: Engine
    lateinit var scanner: Scanner
    lateinit var calls: Calls
}

/** Calls marked "packet thread" must return within a few microseconds and never touch disk or network. */
interface Policy {
    /** Packet thread. [host] comes from an earlier DNS answer, or from TLS SNI. */
    fun decide(uid: Int, daddr: String, dport: Int, protocol: Int, host: String?): Decision
    /** Packet thread. True when the user cut this app off from the current network. */
    fun isAppBlocked(uid: Int): Boolean
    /** Packet thread, for DNS answers. [names] has the asked name, then the names it points to. */
    fun isDomainBlocked(names: List<String>, uid: Int): Boolean
    /** Packet thread. [program] is an app or program file without encryption, otherwise the data is just large. */
    fun decideDownload(uid: Int, daddr: String, host: String?, program: Boolean): Decision
}

interface Engine {
    val running: StateFlow<Boolean>
    val startedAt: StateFlow<Long?>
    /** True when Android lets no app connect without Netcheck. Keeps the last known state while Netcheck is off. */
    val locked: StateFlow<Boolean>
    fun checkLock()
    /** Null when the VPN permission is already granted. */
    fun prepare(context: Context): Intent?
    fun start(context: Context)
    fun stop(context: Context)
    /** Drops open connections so that new rules apply to them. */
    fun rulesChanged()
    val recordingPcap: StateFlow<Boolean>
    fun startPcap(context: Context)
    /** Stops recording and returns the file, ready to share. */
    fun stopPcap(context: Context): Uri?
}

/** Engine side: called on the packet thread, so implementations queue the work. Key: protocol, sport, daddr, dport. */
data class ConnKey(val protocol: Int, val sport: Int, val daddr: String, val dport: Int)
interface Store {
    /** [askers] are the uids that recently looked up the address of a connection without an app. */
    fun opened(
        key: ConnKey, uid: Int, time: Long, host: String?, decision: Decision, askers: Set<Int> = emptySet(),
    )
    fun resolved(key: ConnKey, host: String)
    fun payload(key: ConnKey, encrypted: Boolean, preview: String?)
    /** Totals since the connection opened, not a difference. */
    fun usage(key: ConnKey, sent: Long, received: Long, closed: Boolean)

    val totals: Flow<Totals>
    val apps: Flow<List<AppInfo>>
    val countries: Flow<List<CountryUse>>
    val alerts: Flow<List<Alert>>
    val rules: Flow<List<Rule>>
    val watched: Flow<List<Watched>>
    /** Newest first, one entry per app and server. */
    val blocked: Flow<List<BlockedServer>>
    val guesses: Flow<List<Guess>>
    /** Servers that are allowed for an hour, from [answerKey]. */
    val allowedOnce: StateFlow<Set<String>>
    fun connections(query: String, filter: ConnFilter, pkg: String? = null, limit: Int = 500): Flow<List<Conn>>
    fun connection(id: Long): Flow<Conn?>
    suspend fun clues(conn: Conn): Clues

    suspend fun setAppBlocked(pkg: String, blocked: Boolean)
    suspend fun setAppNetwork(pkg: String, wifi: Boolean, mobile: Boolean)
    /** Blocks or allows the ads and trackers of one app. When ad blocking is off, it turns on for this app only. */
    suspend fun setBlockTrackers(pkg: String, block: Boolean)
    suspend fun setKept(pkg: String, kept: Boolean)
    /** Null takes the app off the list, because the user trusts it. */
    suspend fun watch(pkg: String, months: Int?)
    /** Adds everything unusual so far to the normal profile of the app. */
    suspend fun markNormal(pkg: String)
    /** The choice for an app that is about to be installed. Without one, the settings decide. */
    suspend fun expectInstall(pkg: String, internet: Boolean)
    suspend fun setCountryAllowed(code: String, allowed: Boolean)
    suspend fun addRule(kind: RuleKind, value: String, label: String)
    /** Allows or blocks [server] for one app, or for every app without [pkg]. Null forgets the answer. */
    suspend fun setAnswer(pkg: String?, server: String, allow: Boolean?)
    suspend fun allowOnce(pkg: String?, server: String)
    /** A trusted app shows its ads, and only list matches count against it. */
    suspend fun setTrusted(pkg: String, trusted: Boolean)
    /** Adds all of these E.164 numbers or none. */
    suspend fun blockNumbers(numbers: Collection<String>)
    suspend fun setRuleEnabled(id: Long, enabled: Boolean)
    suspend fun deleteRule(id: Long)
    suspend fun addAlert(
        severity: Severity, kind: RiskReason.Kind, title: String, detail: String, pkg: String?, connId: Long? = null, ask: String? = null,
    )
    /** The choice of the user for [Alert.ask]. */
    suspend fun answer(alertId: Long, allow: Boolean)
    /** Scanner results, merged into [apps]. [first] is true when there is no earlier scan to compare access with. */
    suspend fun setScanReasons(reasons: Map<String, List<RiskReason>>, first: Boolean)
    suspend fun clearHistory()
    suspend fun exportCsv(context: Context): Uri
    /** The connections of one app that started at [since] or later. */
    suspend fun csv(pkg: String, since: Long): String
}
enum class ConnFilter { ALL, UNENCRYPTED, BLOCKED, NOT_FREE }

interface Lists {
    val sources: StateFlow<List<ListSource>>
    val updating: StateFlow<Boolean>
    /** Schedules daily updates and loads the saved copies. Without a saved copy it starts a download at once. */
    fun start(context: Context)
    suspend fun updateNow()

    /** Packet thread, all five. */
    fun country(ip: String): String
    fun owner(ip: String): String?
    fun tracker(host: String): String?
    fun badServer(hostOrIp: String): String?
    fun isNotFree(country: String): Boolean
    /** Names of the lists that contain this server. */
    fun listsWith(host: String): List<String>
    /** True for addresses that may be shared with harmless sites, so they are only worth a question. */
    fun riskyAddress(ip: String): Boolean

    fun countryName(country: String): String
    /** Name of the matching spyware or stalkerware, or null. Certificates are uppercase SHA-1 or SHA-256 without colons. */
    fun spywareApp(pkg: String, certificates: List<String>): String?
    fun malwareFile(sha256: String): String?
    fun trackerLibrary(className: String): String?
    fun spam(e164: String): SpamInfo?
}

interface Scanner {
    val report: StateFlow<ScanReport?>
    val scanning: StateFlow<Boolean>
    fun start(context: Context)
    suspend fun scan()
    /** Opens Android's own confirmation. System apps open their settings page instead, where they can be turned off. */
    fun uninstall(activity: Activity, pkg: String)
}

interface Calls {
    val history: Flow<List<CallRecord>>
    fun start(context: Context)
    /** True when Android lets this app check incoming calls. */
    fun hasRole(context: Context): Boolean
    fun requestRole(context: Context): Intent
    suspend fun blockNumber(e164: String)
    suspend fun markNotSpam(e164: String)
    suspend fun clearHistory()
}

/** Backed by SharedPreferences. Reads are safe on the packet thread. */
interface Settings {
    val state: StateFlow<Prefs>
    fun update(change: (Prefs) -> Prefs)
}
data class Prefs(
    val blockingOn: Boolean = true, val blockMalware: Boolean = true, val adBlocking: AdBlocking = AdBlocking.ALL,
    val blockNewApps: Boolean = false, val holdSideloaded: Boolean = true, val blockDownloads: Boolean = true, val blockUnencrypted: Boolean = false, val startOnBoot: Boolean = false,
    val keepDays: Int = 7, val watchOnly: Set<String> = emptySet(), val theme: Theme = Theme.SYSTEM,
    val notifyHighRisk: Boolean = true, val notifyCountries: Boolean = true, val notifyNewApps: Boolean = true,
    val updateOnWifiOnly: Boolean = false, val callBlocking: Boolean = true, val blockSpamCalls: Boolean = true,
    val blockForeignCalls: Boolean = false, val homeCountry: String? = null, val silenceInstead: Boolean = false,
    val notSpam: Set<String> = emptySet(), val onboarded: Boolean = false, val tailscale: Boolean = false,
    /** The last known name ending of the Tailscale network, such as "tail1.ts.net". */
    val tailnet: String = "",
    /** The chosen setup of the user's own VPN, or empty. Never on together with [tailscale]. */
    val vpn: String = "",
    /** Asks about servers that look suspicious but are on no list. */
    val smartEngine: Boolean = true,
    /** Start of the first week, in which the engine only records. 0 before its first run. */
    val engineSince: Long = 0,
    /** Runs the proxy for devices on the phone's hotspot. */
    val hotspot: Boolean = false,
    /** Asks for a fingerprint, face or PIN before the screens open. */
    val appLock: Boolean = false,
    /** True from the start of the VPN until the user stops it, so an update can start it again. */
    val watching: Boolean = false,
    val watchNewApps: Boolean = true,
    /** Time of the last weekly summary, or 0. */
    val watchSummary: Long = 0,
)
enum class Theme { SYSTEM, DARK, LIGHT }
/** Which apps have ads and trackers blocked. ALL leaves out the apps that the user allowed. */
enum class AdBlocking { OFF, ALL, CHOSEN }
