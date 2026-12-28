package org.netcheck.app.data

import android.content.Context
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.netcheck.app.core.Graph
import org.netcheck.app.core.Rule
import org.netcheck.app.core.RuleKind
import org.netcheck.app.vpn.BadSetup
import org.netcheck.app.vpn.Vpn

/** [message] is shown to the user. */
class BadBackup(message: String) : Exception(message)

private val MARK = "NETCHECK-BACKUP-1".toByteArray()
private const val SALT = 16
private const val NONCE = 12
private const val ROUNDS = 600_000
private const val MAX_BACKUP = 20_000_000

/** Saves the settings, rules, app choices and VPN setups. The file holds VPN keys, so it always has a password. */
suspend fun saveBackup(context: Context, file: Uri, password: String) = withContext(Dispatchers.IO) {
    val content = JSONObject()
        .put("settings", (Graph.settings as SettingsImpl).backup())
        .put("rules", (Graph.store as StoreImpl).backup())
        .put("vpn", JSONObject(Vpn.backup(context)))
    val sealed = seal(content.toString().toByteArray(), password)
    val out = context.contentResolver.openOutputStream(file, "wt") ?: throw IOException("No file")
    out.use { it.write(sealed) }
}

/** Replaces the settings and rules. VPN setups with other names stay. */
@Throws(BadBackup::class, IOException::class)
suspend fun restoreBackup(context: Context, file: Uri, password: String) = withContext(Dispatchers.IO) {
    val input = context.contentResolver.openInputStream(file) ?: throw IOException("No file")
    val data = input.use { source ->
        val out = ByteArrayOutputStream()
        val part = ByteArray(65_536)
        while (true) {
            val size = source.read(part)
            if (size < 0) break
            out.write(part, 0, size)
            if (out.size() > MAX_BACKUP) throw BadBackup("This is not a Netcheck backup.")
        }
        out.toByteArray()
    }
    try {
        val content = JSONObject(String(unseal(data, password)))
        val vpn = content.getJSONObject("vpn")
        // Everything is read before anything changes, so a damaged file changes nothing.
        val setups = vpn.keys().asSequence().associateWith { vpn.getString(it) }
        val rules = readRules(content.getJSONObject("rules"))
        val settings = content.getJSONObject("settings")
        Vpn.restore(context, setups)
        (Graph.store as StoreImpl).restore(rules)
        (Graph.settings as SettingsImpl).restore(settings) { Vpn.load(context, it) != null }
    } catch (_: JSONException) {
        throw BadBackup("This backup is damaged.")
    } catch (_: BadSetup) {
        throw BadBackup("A VPN setup in this backup is damaged.")
    }
}

internal fun seal(data: ByteArray, password: String): ByteArray {
    val random = SecureRandom()
    val salt = ByteArray(SALT).also(random::nextBytes)
    val nonce = ByteArray(NONCE).also(random::nextBytes)
    return MARK + salt + nonce + cipher(Cipher.ENCRYPT_MODE, password, salt, nonce).doFinal(data)
}

internal fun unseal(file: ByteArray, password: String): ByteArray {
    val start = MARK.size + SALT + NONCE
    if (file.size <= start || !file.copyOf(MARK.size).contentEquals(MARK)) throw BadBackup("This is not a Netcheck backup.")
    val salt = file.copyOfRange(MARK.size, MARK.size + SALT)
    val nonce = file.copyOfRange(MARK.size + SALT, start)
    return try {
        cipher(Cipher.DECRYPT_MODE, password, salt, nonce).doFinal(file, start, file.size - start)
    } catch (_: GeneralSecurityException) {
        throw BadBackup("The password is wrong, or the file is damaged.")
    }
}

private fun cipher(mode: Int, password: String, salt: ByteArray, nonce: ByteArray): Cipher {
    val spec = PBEKeySpec(password.toCharArray(), salt, ROUNDS, 256)
    val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    return Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        updateAAD(MARK)
    }
}

internal fun writeRules(config: Config): JSONObject = JSONObject()
    .put("rules", JSONArray(config.rules.map {
        JSONObject().put("kind", it.kind.name).put("value", it.value).put("label", it.label).put("enabled", it.enabled)
    }))
    .put("apps", JSONArray(config.apps.map { (pkg, it) ->
        JSONObject().put("pkg", pkg).put("wifi", it.wifi).put("mobile", it.mobile).put("trackers", it.blockTrackers)
            .put("kept", it.kept).put("adsAllowed", it.allowAds)
    }))

/** Leaves out the kinds of rules that only a newer version has. */
internal fun readRules(json: JSONObject): Config {
    fun list(key: String) = json.getJSONArray(key).let { all -> List(all.length(), all::getJSONObject) }
    val rules = list("rules").mapNotNull { rule ->
        val kind = RuleKind.entries.find { it.name == rule.getString("kind") } ?: return@mapNotNull null
        Rule(0, kind, rule.getString("value"), rule.getString("label"), rule.getBoolean("enabled"))
    }
    val apps = list("apps").associate {
        it.getString("pkg") to AppChoice(
            it.getBoolean("wifi"), it.getBoolean("mobile"), it.getBoolean("trackers"), it.getBoolean("kept"), it.getBoolean("adsAllowed"),
        )
    }
    return Config(rules, apps)
}
