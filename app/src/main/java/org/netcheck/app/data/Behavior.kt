package org.netcheck.app.data

import kotlin.math.abs
import org.netcheck.app.core.RiskReason
import org.netcheck.app.core.RiskReason.Kind
import org.netcheck.app.scan.READS_NOTIFICATIONS

private const val BURST = 30_000L
private const val MIN_CONTACTS = 10
private const val MIN_UPLOAD = 5_000_000L

internal typealias Reasons = Map<String, List<RiskReason>>

/** [server] is an address when [named] is false. [times] are the starts of its connections. */
internal class Contacts(val pkg: String, val server: String, val named: Boolean, val times: List<Long>)

/** Bytes of one app in one day while the screen was off. */
internal class Unseen(val pkg: String, val sent: Long, val received: Long) {
    val isLarge get() = sent >= MIN_UPLOAD && sent > 2 * received
}

internal val RiskReason.isAccess
    get() = kind == Kind.SCREEN_READER || kind == Kind.DEVICE_ADMIN || title == READS_NOTIFICATIONS

internal val RiskReason.isSuspicious get() = isAccess || kind == Kind.HIDDEN || kind == Kind.SIDELOADED

internal fun merge(a: Reasons, b: Reasons): Reasons =
    (a.keys + b.keys).associateWith { a[it].orEmpty() + b[it].orEmpty() }

/** Many normal apps ask their own named server for news, so that counts only next to another warning sign. */
internal fun behaviorReasons(unseen: List<Unseen>, contacts: List<Contacts>, scan: Reasons, size: (Long) -> String): Reasons {
    val uploads = unseen.filter { it.isLarge }
        .groupBy { it.pkg }.mapValues { (_, days) ->
            val most = days.maxOf { it.sent }
            listOf(RiskReason(Kind.TRAFFIC, "Uploads while the screen is off", "${size(most)} sent in one day. Backup apps do this too."))
        }
    val regular = contacts.filter { !it.named || scan[it.pkg].orEmpty().any { reason -> reason.isSuspicious } }
        .mapNotNull { c -> regularGap(c.times)?.let { c to it } }
        .groupBy { (c, _) -> c.pkg }.mapValues { (_, found) ->
            val (c, gap) = found.maxBy { (c, _) -> c.times.size }
            listOf(
                RiskReason(
                    Kind.TRAFFIC, "Contacts a server at regular times",
                    "${c.server}, about every ${period(gap)}. Spyware does this, but so do some normal apps.",
                ),
            )
        }
    return merge(uploads, regular)
}

/** The usual gap when the contacts repeat like a clock, or null. Connections opened together count once. */
internal fun regularGap(times: List<Long>): Long? {
    val starts = ArrayList<Long>()
    times.sorted().forEach { if (starts.isEmpty() || it - starts.last() > BURST) starts.add(it) }
    if (starts.size < MIN_CONTACTS) return null
    val gaps = starts.zipWithNext { a, b -> b - a }.sorted()
    val usual = gaps[gaps.size / 2]
    return usual.takeIf { gaps.count { gap -> abs(gap - usual) <= usual / 5 } >= gaps.size * 0.8 }
}

private fun period(ms: Long) = if (ms < 90_000) "${ms / 1000} seconds" else "${(ms + 30_000) / 60_000} minutes"
