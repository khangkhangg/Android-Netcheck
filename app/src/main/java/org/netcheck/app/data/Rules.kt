package org.netcheck.app.data

import org.netcheck.app.core.Decision
import org.netcheck.app.core.Lists
import org.netcheck.app.lists.NEVER_FLAG

internal const val UNKNOWN_COUNTRY = "??"
internal const val BAD_SERVER = "Known bad server"
internal const val AD = "Ad or tracker"
internal const val DOWNLOAD = "Suspicious download"
internal const val SYSTEM_UID = 1000
/** Answers for every app, given when Android did not name the app. */
internal const val ANY_UID = -2
/** All devices that use the phone as a hotspot, handled like one app. */
internal const val HOTSPOT_UID = -3
private const val UDP = 17

/** Everything a decision needs. Replaced as a whole, never changed. Uid sets contain [uidKey] values. */
internal data class Rules(
    val ownUid: Int,
    val blockingOn: Boolean = true,
    val blockMalware: Boolean = false,
    val blockTrackers: Boolean = false,
    val blockUnencrypted: Boolean = false,
    val blockedUids: Set<Int> = emptySet(),
    val noWifiUids: Set<Int> = emptySet(),
    val noMobileUids: Set<Int> = emptySet(),
    /** Apps that get the opposite of [blockTrackers]. */
    val trackerExceptionUids: Set<Int> = emptySet(),
    /** Country code to name. */
    val countries: Map<String, String> = emptyMap(),
    val servers: Set<String> = emptySet(),
    val blockDownloads: Boolean = false,
    /** App stores, which download apps all day. */
    val storeUids: Set<Int> = emptySet(),
    /** Uid to servers that the user allowed (true) or blocked (false) for that app. */
    val answers: Map<Int, Map<String, Boolean>> = emptyMap(),
) {
    /** DNS questions can come without an app. Then one exception rules out blocking them. */
    fun blocksAdNames(key: Int) =
        if (key < 0 || key == SYSTEM_UID) blockTrackers && trackerExceptionUids.isEmpty()
        else blockTrackers != (key in trackerExceptionUids)

    fun isAppBlocked(uid: Int, onWifi: Boolean) = blockingOn && uid != ownUid && appBlock(uidKey(uid), onWifi) != null

    private fun appBlock(key: Int, onWifi: Boolean) = when {
        key in blockedUids -> "App is blocked"
        onWifi && key in noWifiUids -> "App is blocked on Wi-Fi"
        !onWifi && key in noMobileUids -> "App is blocked on mobile data"
        else -> null
    }

    private fun hasBlockedApps(onWifi: Boolean) =
        blockedUids.isNotEmpty() || (if (onWifi) noWifiUids else noMobileUids).isNotEmpty()

    fun decide(uid: Int, daddr: String, dport: Int, host: String?, onWifi: Boolean, lists: Lists, protocol: Int = 6): Decision {
        if (uid == ownUid || !blockingOn) return ALLOW
        val key = uidKey(uid)
        appBlock(key, onWifi)?.let { return block(it) }
        // Android never names the app behind a ping, and often not behind a short message.
        if (key == -1 && hasBlockedApps(onWifi)) return block("No app name, so it may come from a blocked app")
        val local = isLocal(daddr)
        if (countries.isNotEmpty() && !local) {
            countries[lists.country(daddr)]?.let { return block("Country is blocked: $it") }
        }
        val server = host?.let { matchServer(it, servers) } ?: daddr.takeIf { it in servers }
        if (server != null) return block("Server is blocked: $server")
        when (answer(key, host, daddr)) {
            true -> return ALLOW
            false -> return block("Not allowed for this app: ${host ?: daddr}")
            null -> Unit
        }
        if (blockMalware) {
            // Public IP lists also contain private ranges, which would cut off the home network.
            val bad = host?.let { blockableServer(lists, it) } ?: (if (local) null else blockableServer(lists, daddr))
            if (bad != null) return block("$BAD_SERVER: $bad")
        }
        if (blockTrackers != (key in trackerExceptionUids)) {
            if (host != null) lists.tracker(host)?.let { return block("$AD: $it") }
            // Browsers with encrypted DNS hide the name here. Over TCP they show it, so the ads can be found.
            else if (protocol == UDP && dport == 443 && !local) return block("Server name is hidden, so the app tries another way")
        }
        if (blockUnencrypted && dport == 80) return block("Unencrypted connection")
        return ALLOW
    }

    /** Null without an answer. */
    fun answer(key: Int, host: String?, daddr: String?): Boolean? {
        if (answers.isEmpty()) return null
        for (uid in intArrayOf(key, ANY_UID)) {
            val own = answers[uid] ?: continue
            host?.let { matchServer(it, own.keys) }?.let { return own[it] }
            daddr?.let { own[it] }?.let { return it }
        }
        return null
    }

    /** DNS questions can come without an app. Then the name passes when any app may use it, and the connection decides. */
    fun dnsAnswer(key: Int, name: String): Boolean? = answer(key, name, null)
        ?: true.takeIf { (key < 0 || key == SYSTEM_UID) && answers.keys.any { answer(it, name, null) == true } }

    /**
     * The asked name comes first in [names], then the names it points to. Android does [lookup]s for
     * other apps too, so then the choices for any app count.
     */
    fun decideName(uid: Int, names: List<String>, lists: Lists, lookup: Boolean = true): Decision {
        if (!blockingOn) return ALLOW
        val key = uidKey(uid)
        for (name in names) {
            matchServer(name, servers)?.let { return block("Server is blocked: $it") }
            (if (lookup) dnsAnswer(key, name) else answer(key, name, null))?.let {
                return if (it) ALLOW else block("Not allowed for this app: $name")
            }
        }
        val blockAds = if (lookup) blocksAdNames(key) else blockTrackers != (key in trackerExceptionUids)
        // Essential servers can point to a shared host that a list contains.
        for (name in if (names.first() in NEVER_FLAG) names.take(1) else names) {
            val behind = if (name == names.first()) "" else ", hidden behind this name: $name"
            if (blockMalware) blockableServer(lists, name)?.let { return block("$BAD_SERVER: $it$behind") }
            if (blockAds) lists.tracker(name)?.let { return block("$AD: $it$behind") }
        }
        return ALLOW
    }

    /** [installers] has the uids that may install other apps, with the servers that each has used before. */
    fun decideDownload(uid: Int, daddr: String, host: String?, program: Boolean, installers: Map<Int, Set<String>>): Decision {
        val key = uidKey(uid)
        if (uid == ownUid || !blockingOn || !blockDownloads || isLocal(daddr) || answer(key, host, daddr) == true) return ALLOW
        if (program) {
            if (key != SYSTEM_UID && key !in storeUids) return block("$DOWNLOAD: app or program file without encryption")
        } else if (installers[key]?.contains(host ?: daddr) == false) {
            return block("$DOWNLOAD: over 1 MB from a new server")
        }
        return ALLOW
    }

    private fun block(reason: String) = Decision(false, reason)
}

private val ALLOW = Decision(true)

/** Family tracking services that someone may use on purpose are left out. The app scan warns about their apps. */
internal fun blockableServer(lists: Lists, hostOrIp: String): String? = lists.badServer(hostOrIp)?.takeUnless { "(watchware)" in it }

/** All system uids count as one app. Negative means that Android did not name the app. */
internal fun uidKey(uid: Int) = when {
    uid == HOTSPOT_UID -> uid
    uid < 0 -> -1
    uid % 100_000 < 10_000 -> SYSTEM_UID
    else -> uid
}

/**
 * Many servers can share one address, so it can have several names. [looked] has the uid and name of
 * each lookup, newest first. A name from another app never blocks, and a mixed address stays open,
 * because TLS shows the real name later. QUIC hides it, so there one bad name is enough: the app
 * then tries TCP.
 */
internal fun chooseName(
    looked: List<Pair<Int, String>>, uid: Int, quic: Boolean, allowed: (String) -> Boolean,
): String? {
    val (own, others) = looked.partition { (asker) -> uid < 0 || asker == uid || asker < 10_000 }
    if (own.isEmpty()) return others.map { it.second }.firstOrNull(allowed)
    val names = own.map { it.second }
    return names.firstOrNull { allowed(it) != quic } ?: names.first()
}

/** The entry of [servers] that is [host] or a parent domain of it. */
internal fun matchServer(host: String, servers: Set<String>): String? {
    if (servers.isEmpty()) return null
    var name = host.lowercase().trimEnd('.')
    while (name.isNotEmpty()) {
        if (name in servers) return name
        name = name.substringAfter('.', "")
    }
    return null
}

/** True for private, loopback, link-local, carrier NAT and multicast addresses. */
internal fun isLocal(ip: String): Boolean {
    val address = ip.lowercase()
    if (':' in address && '.' !in address) {
        if (address == "::" || address == "::1") return true
        val first = address.substringBefore(':').toIntOrNull(16) ?: return false
        return (first and 0xfe00) == 0xfc00 || (first and 0xffc0) == 0xfe80 || (first and 0xff00) == 0xff00
    }
    val parts = address.substringAfterLast(':').split('.').map { it.toIntOrNull() ?: return false }
    if (parts.size != 4) return false
    val (a, b) = parts
    return a == 0 || a == 10 || a == 127 || a >= 224 || (a == 169 && b == 254) || (a == 192 && b == 168) ||
        (a == 172 && b in 16..31) || (a == 100 && b in 64..127)
}
