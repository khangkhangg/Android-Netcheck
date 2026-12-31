package org.netcheck.app.vpn

import android.content.Context
import android.util.Log
import java.io.File
import java.io.IOException
import java.net.URL
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.util.UUID
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import org.json.JSONException
import org.json.JSONObject
import org.netcheck.app.R
import org.netcheck.app.core.Graph
import org.netcheck.app.tailscale.Native

/** The VPN companies where the user is signed in. All functions block, and throw [BadSetup] or IOException. */
object VpnAccounts {
    fun signedIn(context: Context, service: SignInService) = file(context, service).exists()

    fun signIn(context: Context, service: SignInService, user: String, secret: String) = readable {
        val session = service.signIn(user.trim(), secret, ::newKeys) { web(context, it) }
        file(context, service).writeText(session.toString())
    }

    fun cities(context: Context, service: SignInService) = readable { service.cities { web(context, it) } }

    /** Turns the VPN on in [city] and returns the name of its setup. */
    fun connect(context: Context, service: SignInService, city: City): String = readable {
        val file = file(context, service)
        val session = JSONObject(file.readText())
        // The first servers have the least load where the company tells it.
        val text = service.setup(session, city.servers.take(3).random(), ::newKeys) { web(context, it) }
        // The new setup comes first, so it gets another name and the VPN restarts with it.
        val name = Vpn.add(context, "${service.title} ${city.name}", text)
        val old = session.optString("setup")
        file.writeText(session.put("setup", name).toString())
        Graph.settings.update { it.copy(vpn = name, tailscale = false) }
        if (old.isNotEmpty()) Vpn.delete(context, old)
        name
    }

    /** Returns false when the company did not confirm that it removed this phone. */
    fun signOut(context: Context, service: SignInService): Boolean {
        val file = file(context, service)
        val session = try { JSONObject(file.readText()) } catch (_: Exception) { JSONObject() }
        val told = try {
            service.signOut(session) { web(context, it) }
        } catch (e: Exception) {
            Log.w("Netcheck", "Sign-out failed: ${e.javaClass.simpleName}")
            false
        }
        val setup = session.optString("setup")
        if (setup.isNotEmpty()) {
            Graph.settings.update { if (it.vpn == setup) it.copy(vpn = "") else it }
            Vpn.delete(context, setup)
        }
        file.delete()
        return told
    }

    private fun <T> readable(work: () -> T): T = try {
        work()
    } catch (e: JSONException) {
        throw BadSetup("The VPN company sent an answer that Netcheck does not understand.")
    }

    private fun newKeys() = Keys(Native.newKeys() ?: throw BadSetup("Netcheck could not create a key."))

    /** Android leaves this folder out of backups, because the files hold keys. */
    private fun file(context: Context, service: Service) =
        File(File(context.noBackupFilesDir, "vpnaccounts").apply { mkdirs() }, service.id + ".json")
}

/** The [call] can hold a password, so nothing here is logged. */
private fun web(context: Context, call: Call): Answer {
    val url = URL(call.url)
    // The cast refuses plain HTTP.
    val conn = (if (call.ip == null) url else URL("https", call.ip, url.port, url.file)).openConnection() as HttpsURLConnection
    if (call.ip != null) {
        conn.sslSocketFactory = piaTrust(context).socketFactory
        val normal = HttpsURLConnection.getDefaultHostnameVerifier()
        conn.setHostnameVerifier { _, session -> normal.verify(url.host, session) }
    }
    try {
        conn.connectTimeout = 20_000
        conn.readTimeout = 30_000
        conn.instanceFollowRedirects = false
        conn.requestMethod = call.method
        conn.setRequestProperty("User-Agent", "Netcheck")
        conn.setRequestProperty("Accept", "application/json")
        call.token?.let { conn.setRequestProperty("Authorization", "Bearer $it") }
        call.apiKey?.let { conn.setRequestProperty("API-KEY", it) }
        val boundary = UUID.randomUUID().toString()
        val body = call.json?.toString() ?: call.form?.entries?.joinToString("", postfix = "--$boundary--\r\n") { (key, value) ->
            "--$boundary\r\nContent-Disposition: form-data; name=\"$key\"\r\n\r\n$value\r\n"
        }
        if (body != null) {
            conn.doOutput = true
            conn.setRequestProperty(
                "Content-Type", if (call.json != null) "application/json" else "multipart/form-data; boundary=$boundary",
            )
            conn.outputStream.use { it.write(body.toByteArray()) }
        }
        val code = conn.responseCode
        val input = (if (code >= 400) conn.errorStream else conn.inputStream) ?: return Answer(code, "")
        return Answer(code, String(input.use { limited(it) }))
    } finally {
        conn.disconnect()
    }
}

private fun limited(input: java.io.InputStream): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val part = ByteArray(65536)
    while (true) {
        val size = input.read(part)
        if (size < 0) return out.toByteArray()
        out.write(part, 0, size)
        if (out.size() > 10_000_000) throw IOException("The answer is too large")
    }
}

/** Private Internet Access signs the certificates of its VPN servers itself. */
private fun piaTrust(context: Context): SSLContext {
    val ca = context.resources.openRawResource(R.raw.pia_ca).use {
        CertificateFactory.getInstance("X.509").generateCertificate(it)
    }
    val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null); setCertificateEntry("pia", ca) }
    val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }
    return SSLContext.getInstance("TLS").apply { init(null, trust.trustManagers, null) }
}
