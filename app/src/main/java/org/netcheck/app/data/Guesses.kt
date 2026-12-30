package org.netcheck.app.data

import org.netcheck.app.core.Guess
import org.netcheck.app.lists.NEVER_FLAG
import org.netcheck.app.lists.PROTECTED

private const val ASK_FROM = 60
internal const val LEARN_MS = 7 * 86_400_000L

private val AD_WORDS = setOf(
    "ad", "ads", "adv", "advert", "adserver", "adservice", "adsystem", "affiliate", "analytics", "attribution",
    "banner", "beacon", "clicktrack", "pixel", "popads", "popunder", "telemetry", "tracker", "tracking",
)

/** What one app did with one server in a day. [plain] is without encryption. */
internal class ServerUse(
    val contacts: Contacts, val unseen: Unseen, val notFree: Boolean, val plain: Boolean, val riskyAddress: Boolean,
)

internal fun engineLearns(since: Long, now: Long) = since == 0L || now - since < LEARN_MS

/** Null without enough signs. No single sign is enough, because normal apps show each of them. */
internal fun guess(use: ServerUse, app: String, now: Long, riskyApp: Boolean): Guess? {
    val server = use.contacts.server
    if (server in NEVER_FLAG || matchServer(server, PROTECTED) != null) return null
    val signs = listOfNotNull(
        (40 to "Its address is on a threat list").takeIf { use.riskyAddress },
        when {
            !use.contacts.named -> 20 to "It has no name"
            hasAdWord(server) -> 35 to "Its name looks like an ad or tracking server"
            looksMadeUp(server) -> 30 to "Its name looks made up"
            else -> null
        },
        (30 to "Large uploads while the screen is off").takeIf { use.unseen.isLarge },
        (25 to "Contacted at regular times").takeIf { regularGap(use.contacts.times) != null },
        (15 to "In a country rated not free").takeIf { use.notFree },
        (10 to "Data without encryption").takeIf { use.plain },
        (20 to "The app has other warning signs").takeIf { riskyApp },
    )
    val points = signs.sumOf { it.first }
    if (points < ASK_FROM) return null
    return Guess(use.contacts.pkg, app, server, now, points.coerceAtMost(100), signs.joinToString(". ") { it.second })
}

/** Matches whole words, so "ads2.example.com" counts and "uploads.example.com" does not. */
internal fun hasAdWord(host: String) =
    host.split('.', '-', '_').dropLast(1).any { it.trimEnd { c -> c.isDigit() } in AD_WORDS }

/** Letters and digits that switch at least twice, such as 8e15.com. Only the registered name counts. */
internal fun looksMadeUp(host: String): Boolean {
    val labels = host.split('.')
    // Names such as example.com.vn have a short part before the country.
    val ending = if (labels.size > 2 && labels.last().length == 2 && labels[labels.size - 2].length <= 3) 2 else 1
    val name = labels.getOrNull(labels.size - 1 - ending) ?: return false
    return name.zipWithNext().count { (a, b) -> a.isDigit() != b.isDigit() && a != '-' && b != '-' } >= 2
}
