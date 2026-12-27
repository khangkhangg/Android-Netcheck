package org.netcheck.app.scan

import org.netcheck.app.core.RiskReason
import org.netcheck.app.lists.LOAN_APP
import org.netcheck.app.core.RiskReason.Kind

internal const val READS_NOTIFICATIONS = "Can read your notifications"
internal const val MONITORING_APP = "Monitoring app"
private const val NAME_ONLY = "(name match only)"
private const val WATCHWARE = "(watchware)"
private const val REMOVAL_WARNING = "Removing it may alert the person who installed it. " +
    "If you feel unsafe, get help first from another phone."

/** What a granted permission lets an app use, in words for the user. */
internal val PRIVATE_DATA = mapOf(
    "android.permission.READ_SMS" to "messages",
    "android.permission.RECEIVE_SMS" to "messages",
    "android.permission.READ_CALL_LOG" to "call log",
    "android.permission.READ_CONTACTS" to "contacts",
    "android.permission.ACCESS_FINE_LOCATION" to "location",
    "android.permission.ACCESS_COARSE_LOCATION" to "location",
    "android.permission.RECORD_AUDIO" to "microphone",
)
private val SPYING_MIX = setOf("messages", "location", "microphone")
private val SIMPLE_TOOL = Regex("\\b(flashlight|torch|calculator|wallpapers?)\\b", RegexOption.IGNORE_CASE)

/** [canUse] has values of [PRIVATE_DATA]. [handlesCalls] is true for the default phone and SMS apps. */
internal data class AppFacts(
    val name: String, val system: Boolean = false, val enabled: Boolean = true, val hasIcon: Boolean = true,
    val sideloaded: Boolean = false, val readsScreen: Boolean = false, val deviceAdmin: Boolean = false,
    val readsNotifications: Boolean = false, val handlesCalls: Boolean = false,
    val canUse: Set<String> = emptySet(), val trackers: List<String> = emptyList(),
    val spyware: String? = null, val malware: String? = null,
)

internal fun reasonsFor(app: AppFacts): List<RiskReason> = buildList {
    app.spyware?.let { add(spywareReason(it, app.sideloaded)) }
    app.malware?.let {
        add(RiskReason(Kind.MALWARE, "Matches a known malware file", "Its file is on a public malware list as $it."))
    }
    if (app.trackers.isNotEmpty()) {
        val count = if (app.trackers.size == 1) "1 tracker" else "${app.trackers.size} trackers"
        add(RiskReason(Kind.TRACKER, "Contains $count", app.trackers.joinToString()))
    }
    if (app.system) return@buildList

    val specialAccess = app.readsScreen || app.deviceAdmin || app.readsNotifications
    if (app.readsScreen) {
        add(RiskReason(Kind.SCREEN_READER, "Can read your screen",
            "It has accessibility access, so it can read what is on the screen and tap for you."))
    }
    if (app.deviceAdmin) {
        add(RiskReason(Kind.DEVICE_ADMIN, "Can control the phone",
            "It is a device administrator, which can let it lock or erase the phone."))
    }
    if (app.readsNotifications) {
        add(RiskReason(Kind.PERMISSION, READS_NOTIFICATIONS,
            "It has notification access, so it can read message previews and sign-in codes."))
    }
    val used = app.canUse.sorted()
    if (SIMPLE_TOOL.containsMatchIn(app.name) && used.isNotEmpty()) {
        add(RiskReason(Kind.PERMISSION, "Can use ${words(used)}", "Simple tools like this one do not usually need that."))
    } else if (!app.handlesCalls && app.canUse.containsAll(SPYING_MIX)) {
        add(RiskReason(Kind.PERMISSION, "Can use ${words(SPYING_MIX.toList())}",
            "Few apps need all of these. Turn off the ones you do not use in Android settings."))
    }
    // Keyboards, widgets and plug-ins have no icon either, so a missing icon counts only with wide access.
    if (app.enabled && !app.hasIcon && (specialAccess || used.size >= 2)) {
        add(RiskReason(Kind.HIDDEN, "Has no icon",
            "It is not in your app list, but it has access to private data or phone controls."))
    }
    if (app.sideloaded) {
        add(RiskReason(Kind.SIDELOADED, "Not from a known app store",
            "Android does not list a known app store as its source, so a store may not have checked it."))
    }
}

private fun spywareReason(match: String, sideloaded: Boolean): RiskReason {
    val name = match.replace(NAME_ONLY, "").replace(WATCHWARE, "").trim()
    return when {
        LOAN_APP in match -> RiskReason(Kind.PERMISSION, LOAN_APP,
            "Its package name is on the LoanWatch list. Loan apps like this may misuse contacts and photos.")
        NAME_ONLY in match -> RiskReason(if (sideloaded) Kind.SIDELOADED else Kind.PERMISSION,
            "Shares its name with a known spyware app",
            "Its package name is listed as $name, but its signature did not match. It may be a different app.")
        WATCHWARE in match -> RiskReason(Kind.SPYWARE, MONITORING_APP,
            "Listed as $name. It is able to report on this phone to someone else. $REMOVAL_WARNING")
        else -> RiskReason(Kind.SPYWARE, "Matches a known spyware app",
            "It is on a public spyware list as $name. $REMOVAL_WARNING")
    }
}

private fun words(items: List<String>) =
    if (items.size < 2) items.joinToString() else items.dropLast(1).joinToString() + " and " + items.last()
