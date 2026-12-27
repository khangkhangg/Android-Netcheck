package org.netcheck.app.scan

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.provider.Telephony
import android.telecom.TelecomManager
import android.util.Log
import android.view.accessibility.AccessibilityManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.netcheck.app.core.Graph
import org.netcheck.app.core.RiskReason
import org.netcheck.app.core.RiskReason.Kind
import org.netcheck.app.core.ScanCheck
import org.netcheck.app.core.ScanReport
import org.netcheck.app.core.Scanner
import org.netcheck.app.core.Severity
import org.netcheck.app.lists.SPYWARE
import org.netcheck.app.lists.SPYWARE_MVT

private const val TAG = "Scanner"
private const val DAY = 24 * 60 * 60 * 1000L
private const val SAVE_EVERY = 20
private const val ADMINS_EVERY = 300_000L
internal val STORES = setOf(
    "com.android.vending", "com.amazon.venezia", "org.fdroid.fdroid", "com.aurora.store",
    "com.sec.android.app.samsungapps", "com.huawei.appmarket", "com.xiaomi.mipicks", "com.lge.lgworld",
)

class ScannerImpl : Scanner {
    override val report = MutableStateFlow<ScanReport?>(null)
    override val scanning = MutableStateFlow(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val requests = Channel<Unit>(Channel.CONFLATED)
    private val mutex = Mutex()
    private lateinit var context: Context
    private val reportFile get() = File(context.filesDir, "scan-report.json")
    private val cacheFile get() = File(context.filesDir, "scan-cache.json")

    override fun start(context: Context) {
        this.context = context.applicationContext
        val changes = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(this.context, object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                requests.trySend(Unit)
            }
        }, changes, ContextCompat.RECEIVER_NOT_EXPORTED)
        val access = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                requests.trySend(Unit)
            }
        }
        listOf(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, "enabled_notification_listeners").forEach {
            context.contentResolver.registerContentObserver(Settings.Secure.getUriFor(it), false, access)
        }
        // Android does not announce new device administrators.
        scope.launch {
            var known = admins(context)
            while (true) {
                delay(ADMINS_EVERY)
                val now = admins(context)
                if (now != known) requests.trySend(Unit)
                known = now
            }
        }
        WorkManager.getInstance(this.context).enqueueUniquePeriodicWork("scan", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<ScanWorker>(1, TimeUnit.DAYS).setInitialDelay(1, TimeUnit.DAYS).build())

        scope.launch {
            report.compareAndSet(null, savedReport())
            for (request in requests) {
                delay(3000) // one install sends several broadcasts
                try {
                    scan()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Scan failed", e)
                }
            }
        }
        scope.launch {
            combine(Graph.lists.sources, Graph.lists.updating) { sources, updating ->
                sources.filter { it.entries > 0 }.map { it.id to it.updated }.takeIf { it.isNotEmpty() && !updating }
            }.filterNotNull().distinctUntilChanged().collect { requests.trySend(Unit) }
        }
    }

    override suspend fun scan() = withContext(Dispatchers.IO) {
        mutex.withLock {
            scanning.value = true
            try {
                scanAll()
            } finally {
                scanning.value = false
            }
        }
    }

    override fun uninstall(activity: Activity, pkg: String) {
        val app = try {
            activity.packageManager.getApplicationInfo(pkg, 0)
        } catch (_: PackageManager.NameNotFoundException) {
            return
        }
        val action = if (app.isSystem) Settings.ACTION_APPLICATION_DETAILS_SETTINGS else Intent.ACTION_DELETE
        activity.startActivity(Intent(action, Uri.fromParts("package", pkg, null)))
    }

    private fun savedReport() = try {
        readJson(reportFile)?.let(::reportFromJson)
    } catch (_: Exception) {
        null
    }

    private suspend fun scanAll() {
        val listsLoaded = withTimeoutOrNull(10_000) {
            Graph.lists.sources.first { all -> all.count { it.id in setOf(SPYWARE, SPYWARE_MVT) && it.entries > 0 } == 2 }
        } != null
        // This common library is on every tracker list, so no answer means the tracker list is not loaded.
        val trackersLoaded = Graph.lists.trackerLibrary("com.google.firebase.analytics.FirebaseAnalytics") != null
        val previous = report.value ?: savedReport()
        val cache = try {
            readJson(cacheFile)?.let(::cacheFromJson)
        } catch (_: Exception) {
            null
        }.orEmpty().toMutableMap()

        val pm = context.packageManager
        val packages = pm.getInstalledPackages(PackageManager.GET_PERMISSIONS or PackageManager.GET_SIGNING_CERTIFICATES)
            .filter { it.packageName != context.packageName && it.applicationInfo != null }
        cache.keys.retainAll(packages.map { it.packageName }.toSet())
        val access = SpecialAccess(context)
        val names = mutableMapOf<String, String>()
        val reasons = mutableMapOf<String, List<RiskReason>>()
        var unsaved = 0
        for (info in packages) {
            currentCoroutineContext().ensureActive()
            val pkg = info.packageName
            val app = info.applicationInfo!!
            val old = cache[pkg]
            val analysis = analyse(info, app, old, trackersLoaded)
            if (analysis !== old) {
                cache[pkg] = analysis
                if (++unsaved % SAVE_EVERY == 0) writeJson(cacheFile, cacheToJson(cache))
            }
            val name = app.loadLabel(pm).toString().take(100)
            names[pkg] = name
            val found = reasonsFor(AppFacts(
                name = name,
                system = app.isSystem,
                enabled = app.enabled,
                hasIcon = pkg in access.launchers,
                sideloaded = installer(pm, pkg) !in STORES,
                readsScreen = pkg in access.screenReaders,
                deviceAdmin = pkg in access.admins,
                readsNotifications = pkg in access.notificationReaders,
                handlesCalls = pkg in access.phoneApps,
                canUse = granted(info).mapNotNull(PRIVATE_DATA::get).toSet(),
                trackers = analysis.trackers.orEmpty(),
                spyware = Graph.lists.spywareApp(pkg, certificates(info)),
                malware = analysis.sha256.firstNotNullOfOrNull(Graph.lists::malwareFile),
            ))
            // Without both lists a match can be missed, so earlier matches stay until a scan can check them again.
            val kept = if (listsLoaded) emptyList() else
                previous?.found?.find { it.pkg == pkg }?.reasons.orEmpty().filter { it.isListMatch }
            (kept + found).distinct().takeIf { it.isNotEmpty() }?.let { reasons[pkg] = it }
        }
        if (unsaved > 0) writeJson(cacheFile, cacheToJson(cache))

        Graph.store.setScanReasons(reasons, first = previous == null)
        val known = previous?.found.orEmpty().flatMap { app -> app.reasons.map { app.pkg to it.kind } }.toSet()
        for ((pkg, list) in reasons) for (reason in list) {
            if (!reason.isListMatch || (pkg to reason.kind) in known) continue
            val what = if (reason.title == MONITORING_APP) "is a monitoring app" else reason.title.replaceFirstChar { it.lowercase() }
            Graph.store.addAlert(Severity.HIGH, reason.kind, "${names[pkg]} $what", reason.detail, pkg, ask = "")
        }
        val result = ScanReport(
            time = System.currentTimeMillis(),
            appsChecked = packages.size,
            checks = checks(reasons, listsLoaded),
            found = packages.filter { info -> reasons[info.packageName].orEmpty().any { it.isListMatch } }.map {
                val app = it.applicationInfo!!
                foundApp(it.packageName, app.uid, names.getValue(it.packageName), app.isSystem, reasons.getValue(it.packageName))
            },
        )
        writeJson(reportFile, reportToJson(result))
        report.value = result
    }

    // shortcut: a new tracker list reaches unchanged apps within 7 days, key by list version once ListSource marks the tracker list
    private fun analyse(info: PackageInfo, app: ApplicationInfo, old: Analysis?, trackersLoaded: Boolean): Analysis {
        val files = (listOfNotNull(app.sourceDir) + app.splitSourceDirs.orEmpty()).map(::File)
        val stamp = "${info.lastUpdateTime}/${files.sumOf { it.length() }}"
        val now = System.currentTimeMillis()
        val same = old?.takeIf { it.stamp == stamp }
        if (same != null && (!trackersLoaded || (same.trackers != null && now - same.time < 7 * DAY))) return same

        val hashes = same?.sha256 ?: files.mapNotNull { file ->
            try { sha256(file) } catch (e: Exception) { skipped(file, e) }
        }
        val trackers = if (!trackersLoaded) null else sortedSetOf<String>().also { found ->
            val temp = File(context.cacheDir, "scan.dex")
            for (file in files) {
                try {
                    forEachClass(file, temp) { name -> Graph.lists.trackerLibrary(name)?.let(found::add) }
                } catch (e: Exception) {
                    skipped(file, e)
                }
            }
            temp.delete()
        }.toList()
        return Analysis(stamp, hashes, trackers, now)
    }

    private fun skipped(file: File, e: Exception): Nothing? {
        Log.w(TAG, "Skipped ${file.path}", e)
        return null
    }
}

internal val RiskReason.isListMatch get() = kind == Kind.SPYWARE || kind == Kind.MALWARE

/** Matches are package names. The list checks are left out when no list was loaded, because nothing was compared. */
internal fun checks(reasons: Map<String, List<RiskReason>>, listsLoaded: Boolean): List<ScanCheck> {
    fun check(kind: Kind, title: String, test: (RiskReason) -> Boolean = { true }) =
        ScanCheck(kind, title, reasons.filterValues { list -> list.any { it.kind == kind && test(it) } }.keys.toList())
    return listOfNotNull(
        if (listsLoaded) check(Kind.SPYWARE, "Known spyware and stalker apps") else null,
        if (listsLoaded) check(Kind.MALWARE, "Known malware files") else null,
        check(Kind.HIDDEN, "Hidden apps with no icon"),
        check(Kind.SCREEN_READER, "Apps that can read your screen"),
        check(Kind.DEVICE_ADMIN, "Apps that can control the phone"),
        check(Kind.PERMISSION, "Apps that can read notifications") { it.title == READS_NOTIFICATIONS },
        check(Kind.PERMISSION, "Apps with unusual access") { it.title != READS_NOTIFICATIONS },
        check(Kind.SIDELOADED, "Apps from outside an app store"),
        check(Kind.TRACKER, "Apps with trackers inside"),
    )
}

private fun admins(context: Context) = context.getSystemService(DevicePolicyManager::class.java)
    ?.activeAdmins.orEmpty().map { it.packageName }.toSet()

internal class SpecialAccess(context: Context) {
    val launchers = context.packageManager
        .queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        .map { it.activityInfo.packageName }.toSet()
    val screenReaders = context.getSystemService(AccessibilityManager::class.java)
        .getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        .map { it.resolveInfo.serviceInfo.packageName }.toSet()
    val admins = admins(context)
    val notificationReaders: Set<String> = NotificationManagerCompat.getEnabledListenerPackages(context)
    val phoneApps = setOfNotNull(
        Telephony.Sms.getDefaultSmsPackage(context),
        context.getSystemService(TelecomManager::class.java)?.defaultDialerPackage,
    )
}

private val ApplicationInfo.isSystem get() = flags and ApplicationInfo.FLAG_SYSTEM != 0

@Suppress("DEPRECATION")
internal fun installer(pm: PackageManager, pkg: String): String? = try {
    if (Build.VERSION.SDK_INT >= 30) pm.getInstallSourceInfo(pkg).installingPackageName else pm.getInstallerPackageName(pkg)
} catch (_: Exception) {
    null // removed during the scan
}

internal fun granted(info: PackageInfo): List<String> {
    val flags = info.requestedPermissionsFlags ?: return emptyList()
    return info.requestedPermissions.orEmpty().filterIndexed { i, _ ->
        flags[i] and PackageInfo.REQUESTED_PERMISSION_GRANTED != 0
    }
}

internal fun certificates(info: PackageInfo): List<String> {
    val signing = info.signingInfo ?: return emptyList()
    val signers = if (signing.hasMultipleSigners()) signing.apkContentsSigners else signing.signingCertificateHistory
    return signers.orEmpty().flatMap { signer ->
        listOf("SHA-1", "SHA-256").map { hex(MessageDigest.getInstance(it).digest(signer.toByteArray())).uppercase() }
    }
}

class ScanWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        Graph.scanner.scan()
        return Result.success()
    }
}
