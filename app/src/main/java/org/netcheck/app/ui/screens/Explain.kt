package org.netcheck.app.ui.screens

import org.netcheck.app.core.Clues
import org.netcheck.app.core.Conn

/** Null when Android named the app. */
internal fun whyUnknown(conn: Conn): String? = when {
    conn.uid != -1 -> null
    transportName(conn) == "ICMP" -> "Android did not say which app. It never names the app behind a ping."
    transportName(conn) == "UDP" ->
        "Android did not say which app. This happens when an app sends a message and closes the connection at once."
    else -> "Android did not say which app."
}

/** A guess for the reader. It must never reach the blocking rules. */
internal fun likelyApp(conn: Conn, clues: Clues): String? = when {
    conn.uid != -1 -> null
    clues.samePort.size == 1 ->
        "${clues.samePort.first()}, because it used the same port on this phone at about the same time"
    conn.askedBy != null -> "${conn.askedBy}, because this server's name was looked up for it shortly before"
    else -> null
}

/** What the port is normally used for. Apps are free to use it for something else. */
internal fun portMeaning(conn: Conn): String {
    val udp = transportName(conn) == "UDP"
    if (transportName(conn) == "ICMP") return "Ping, which tests if a server answers"
    if (!udp && transportName(conn) != "TCP") return "Unknown"
    return when (conn.dport) {
        53 -> "Server name lookups (DNS)"
        853 -> "Encrypted server name lookups (DNS)"
        80 -> "Web pages without encryption"
        443 -> "Web pages and app data"
        123 -> "Setting the clock (time sync)"
        500, 4500 -> "Calls over Wi-Fi, or a VPN"
        in 3478..3481, 5349, in 19302..19309 -> "Setting up voice or video calls (STUN)"
        5353 -> "Finding devices on the home network (mDNS)"
        in 5228..5230 -> "Push messages from Google"
        5222, 5223 -> "Chat and push messages"
        1883, 8883 -> "Push messages or smart devices (MQTT)"
        25, 110, 143, 465, 587, 993, 995 -> "Email"
        else -> if (udp) "No fixed use. Calls and games often use such ports" else "No fixed use"
    }
}

private fun names(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

/** Owner names of the Vietnamese networks that also appear as mobile carriers or home internet. */
private val NETWORKS = mapOf(
    "Viettel" to names("viett?el"),
    "VNPT" to names("vnpt|vinaphone|vietnam posts and telecom"),
    "FPT" to names("\\bfpt\\b|financing.*promoting technology"),
    "MobiFone" to names("mobifone|vietnam mobile telecom"),
    "Vietnamobile" to names("vietnamobile"),
)

private class Cache(val company: String, val owner: Regex, vararg val domains: String)

private val CACHES = listOf(
    Cache("Google", names("google"), "googlevideo.com", "gvt1.com"),
    Cache("Facebook", names("facebook|meta platforms"), "fbcdn.net", "cdninstagram.com"),
    Cache("Akamai", names("akamai"), "akamaihd.net", "akamaized.net", "edgesuite.net", "edgekey.net"),
    Cache("Netflix", names("netflix"), "nflxvideo.net"),
)

/** [operators] are the carrier names that the phone shows. */
internal fun networkNote(owner: String?, host: String?, operators: List<String>): String? {
    if (owner == null) return null
    val network = NETWORKS.entries.find { it.value.containsMatchIn(owner) }
    val own = operators.any { name ->
        network?.value?.containsMatchIn(name) ?: (name.length >= 4 && owner.contains(name, ignoreCase = true))
    }
    val cache = CACHES.find { c -> host != null && c.domains.any { host == it || host.endsWith(".$it") } }
    val place = when {
        own -> "your mobile carrier"
        network != null -> "${network.key}, a Vietnamese internet provider"
        else -> null
    }
    if (cache != null && !cache.owner.containsMatchIn(owner)) {
        return "${cache.company} content stored close to you by ${place ?: "this network"}. This is normal."
    }
    return place?.let {
        "Belongs to $it. Such networks also store Google, Facebook and Akamai content, so this is often normal."
    }
}
