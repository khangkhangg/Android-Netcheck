package org.netcheck.app.ui.screens

import android.app.AppOpsManager
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import org.netcheck.app.scan.SpecialAccess

/** One kind of access, such as the camera. [parts] says what Android calls it. */
internal class Access(val name: String, val parts: String, val allowed: Boolean)

/** [private] can reach personal data and the user can change it. [other] is allowed without asking. */
internal class Permissions(val special: List<Access>, val private: List<Access>, val other: List<String>)

internal fun loadPermissions(context: Context, pkg: String): Permissions? {
    val pm = context.packageManager
    val info = try {
        pm.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS)
    } catch (_: PackageManager.NameNotFoundException) {
        return null
    }
    val names = info.requestedPermissions.orEmpty()
    val granted = names.filterIndexed { i, _ -> info.requestedPermissionsFlags!![i] and PackageInfo.REQUESTED_PERMISSION_GRANTED != 0 }.toSet()
    val known = names.distinct().mapNotNull {
        try {
            pm.getPermissionInfo(it, 0)
        } catch (_: PackageManager.NameNotFoundException) {
            null // from an app or Android version that is not on this phone
        }
    }
    fun label(p: PermissionInfo) = p.loadLabel(pm).toString().replaceFirstChar { it.uppercase() }
    val (private, other) = known.partition { it.protection == PermissionInfo.PROTECTION_DANGEROUS }
    return Permissions(
        special = specialAccess(context, info),
        private = private.groupBy { permissionGroup(it.name) ?: label(it) }.map { (group, all) ->
            val on = all.filter { it.name in granted }
            Access(group, on.ifEmpty { all }.map(::label).distinct().joinToString(), on.isNotEmpty())
        }.sortedWith(compareBy({ !it.allowed }, { it.name })),
        other = other.filter { it.name in granted }.map(::label).distinct().sorted(),
    )
}

private fun specialAccess(context: Context, info: PackageInfo): List<Access> {
    val pkg = info.packageName
    val uid = info.applicationInfo?.uid ?: return emptyList()
    val ops = context.getSystemService(AppOpsManager::class.java)
    fun op(name: String) = try {
        ops.unsafeCheckOpNoThrow(name, uid, pkg) == AppOpsManager.MODE_ALLOWED
    } catch (_: RuntimeException) {
        false // this Android version does not have it
    }
    val access = SpecialAccess(context)
    return listOf(
        Access("Read and tap the screen", "Accessibility service", pkg in access.screenReaders),
        Access("Control the phone", "Device admin", pkg in access.admins),
        Access("Read notifications", "Can include messages and sign-in codes", pkg in access.notificationReaders),
        Access("Show over other apps", "Can cover the screen", op(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW)),
        Access("See which apps you use", "Usage access", op(AppOpsManager.OPSTR_GET_USAGE_STATS)),
        Access("Install other apps", "Install unknown apps", op("android:request_install_packages")),
        Access("Read and change all files", "All files access", op("android:manage_external_storage")),
    ).filter { it.allowed }
}

/** Android no longer tells apps which group a permission is in. Null for ones without a common group. */
internal fun permissionGroup(name: String): String? {
    if (!name.startsWith("android.permission.")) return null
    val short = name.removePrefix("android.permission.")
    return GROUPS.entries.find { (_, words) -> words.any { it in short } }?.key
}

/** The first match counts, so MEDIA_LOCATION comes before LOCATION. */
private val GROUPS = mapOf(
    "Files and media" to listOf("EXTERNAL_STORAGE", "READ_MEDIA", "MEDIA_LOCATION"),
    "Location" to listOf("LOCATION"),
    "Camera" to listOf("CAMERA"),
    "Microphone" to listOf("RECORD_AUDIO"),
    "Contacts" to listOf("CONTACTS", "GET_ACCOUNTS"),
    "Text messages" to listOf("SMS", "MMS", "WAP_PUSH"),
    "Call log" to listOf("CALL_LOG", "PROCESS_OUTGOING_CALLS"),
    "Phone calls" to listOf("PHONE", "CALL", "ADD_VOICEMAIL", "USE_SIP"),
    "Calendar" to listOf("CALENDAR"),
    "Body sensors" to listOf("BODY_SENSORS"),
    "Physical activity" to listOf("ACTIVITY_RECOGNITION"),
    "Nearby devices" to listOf("BLUETOOTH", "NEARBY_WIFI", "UWB_RANGING"),
    "Notifications" to listOf("POST_NOTIFICATIONS"),
)
