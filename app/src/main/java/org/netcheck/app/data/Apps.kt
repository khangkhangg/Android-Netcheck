package org.netcheck.app.data

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import org.netcheck.app.core.AdBlocking
import org.netcheck.app.core.AppInfo
import org.netcheck.app.core.HIGH_SCORE
import org.netcheck.app.core.Risk
import org.netcheck.app.core.RiskReason
import org.netcheck.app.core.RiskReason.Kind
import org.netcheck.app.core.scoreOf

internal const val SYSTEM_PKG = "android"
internal const val UNKNOWN_PKG = "unknown"
internal const val HOTSPOT_PKG = "hotspot"
private const val DOWNLOADS_PKG = "com.android.providers.downloads"

internal data class Installed(
    val pkg: String, val uid: Int, val name: String, val system: Boolean,
)

internal class Index(val byPkg: Map<String, Installed>) {
    /** Apps that share a uid cannot be told apart, so one stands for all of them: the one with the traffic, or the first by name. */
    val byUid = byPkg.values.groupBy { it.uid }.mapValues { (_, apps) -> apps.find { it.pkg == DOWNLOADS_PKG } ?: apps.minBy { it.pkg } }
}

/** One group of connections with the same app, country, tracker and status. */
internal class Use(
    val pkg: String, val country: String, val tracker: String?, val blocked: Boolean,
    val connections: Int, val sent: Long, val received: Long, val unencrypted: Int,
)

internal fun loadIndex(context: Context): Index {
    val pm = context.packageManager
    return Index(pm.getInstalledPackages(0).mapNotNull { it.toInstalled(pm) }.associateBy { it.pkg })
}

internal fun loadApp(context: Context, pkg: String): Installed? = try {
    context.packageManager.getPackageInfo(pkg, 0).toInstalled(context.packageManager)
} catch (_: PackageManager.NameNotFoundException) {
    null
}

private fun PackageInfo.toInstalled(pm: PackageManager): Installed? {
    val app = applicationInfo ?: return null
    val name = if (packageName == SYSTEM_PKG) "Android system" else app.loadLabel(pm).toString()
    return Installed(packageName, app.uid, name, (app.flags and ApplicationInfo.FLAG_SYSTEM) != 0)
}

internal fun uidOf(context: Context, pkg: String): Int? = if (pkg == UNKNOWN_PKG) -1 else if (pkg == HOTSPOT_PKG) HOTSPOT_UID else try {
    uidKey(context.packageManager.getPackageUid(pkg, 0))
} catch (_: PackageManager.NameNotFoundException) {
    null
}

/** The app and every other app with the same uid, because Android gives them the same network identity. */
internal fun siblings(context: Context, pkg: String): List<String> {
    val uid = uidOf(context, pkg) ?: return listOf(pkg)
    if (uid == SYSTEM_UID) return listOf(SYSTEM_PKG)
    return context.packageManager.getPackagesForUid(uid)?.toList() ?: listOf(pkg)
}

/** [gone] returns the stored uid and name of an app that has left the phone. */
internal fun buildApps(
    uses: List<Use>, config: Config, adBlocking: AdBlocking, scan: Map<String, List<RiskReason>>, index: Index,
    gone: (String) -> Pair<Int, String>?, isNotFree: (String) -> Boolean, countryName: (String) -> String, size: (Long) -> String,
): List<AppInfo> {
    val byPkg = uses.groupBy { it.pkg }
    val blockedUids = config.blockedApps.mapNotNull { pkg -> index.byPkg[pkg]?.let { uidKey(it.uid) } }.toSet()
    // Parts of the system stay hidden behind "Android system" unless the scanner found something in them.
    val present = index.byPkg.values.filter { uidKey(it.uid) != SYSTEM_UID || it.pkg == SYSTEM_PKG || it.pkg in scan }
    val absent = byPkg.keys.filter { it !in index.byPkg }.mapNotNull { pkg ->
        gone(pkg)?.let { (uid, name) -> Installed(pkg, uid, name, false) }
    }
    return (present + absent).map { app ->
        val own = byPkg[app.pkg].orEmpty()
        val choice = config.apps[app.pkg] ?: AppChoice()
        val installed = app.pkg in index.byPkg
        val scanned = scan[app.pkg].orEmpty()
        val trackers = mergeTrackers(own, scanned)
        // Nothing is left to act on after an uninstall, so the app keeps its history but no warning.
        val reasons = if (installed || app.uid == -1) {
            scanned.filter { it.kind != Kind.TRACKER } + trafficReasons(own, trackers, isNotFree, countryName, size)
        } else {
            emptyList()
        }
        AppInfo(
            pkg = app.pkg, uid = app.uid, name = app.name, system = app.system, risk = riskOf(reasons), reasons = reasons,
            countries = own.groupBy { it.country }.toList().sortedByDescending { (_, u) -> u.sumOf { it.sent + it.received } }.map { it.first },
            trackers = trackers, sent = own.sumOf { it.sent }, received = own.sumOf { it.received },
            connections = own.sumOf { it.connections }, unencrypted = own.sumOf { it.unencrypted },
            blocked = app.pkg in config.blockedApps || (installed && uidKey(app.uid) in blockedUids),
            kept = choice.kept, wifi = choice.wifi, mobile = choice.mobile, blockTrackers = choice.blocksAds(adBlocking),
            installed = installed || app.uid < 0,
        )
    }.sortedWith(compareByDescending<AppInfo> { it.risk }.thenByDescending { it.sent + it.received }.thenBy { it.name.lowercase() })
}

/** Trackers seen in traffic, plus those the scanner found in the app and joined with commas. */
internal fun mergeTrackers(uses: List<Use>, scanned: List<RiskReason>): List<String> =
    (uses.mapNotNull { it.tracker } + scanned.filter { it.kind == Kind.TRACKER }.flatMap { it.detail.split(',') })
        .map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }

internal fun trafficReasons(
    uses: List<Use>, trackers: List<String>, isNotFree: (String) -> Boolean, countryName: (String) -> String, size: (Long) -> String,
): List<RiskReason> = buildList {
    // Some blocked connections were open first and did send data.
    uses.filter { (!it.blocked || it.sent > 0) && isNotFree(it.country) }.groupBy { it.country }.forEach { (country, own) ->
        val unencrypted = own.sumOf { it.unencrypted }
        if (own.sumOf { it.sent } == 0L && unencrypted == 0) return@forEach
        val detail = "${size(own.sumOf { it.sent + it.received })} in ${count(own.sumOf { it.connections }, "connection")}"
        add(RiskReason(Kind.COUNTRY, "Sends data to ${countryName(country)}", if (unencrypted == 0) detail else "$detail, $unencrypted not encrypted"))
    }
    val unencrypted = uses.sumOf { it.unencrypted }
    if (unencrypted > 0) {
        add(RiskReason(Kind.UNENCRYPTED, "Unencrypted data in ${count(unencrypted, "connection")}", "Anyone on the same Wi-Fi could read it"))
    }
    if (trackers.size >= 3) add(RiskReason(Kind.TRACKER, "${trackers.size} trackers", trackers.joinToString()))
}

internal fun riskOf(reasons: List<RiskReason>) = when {
    scoreOf(reasons) >= HIGH_SCORE -> Risk.HIGH
    reasons.isNotEmpty() -> Risk.WATCH
    else -> Risk.NONE
}

private fun count(n: Int, noun: String) = if (n == 1) "1 $noun" else "$n ${noun}s"
