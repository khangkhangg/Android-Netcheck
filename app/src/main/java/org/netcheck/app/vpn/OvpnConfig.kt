package org.netcheck.app.vpn

import java.io.File
import java.io.IOException
import java.net.InetAddress
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** The file works, but the user must type a name and password, a password for the key, or both. */
class NeedsLogin(val user: Boolean, val key: Boolean) : BadSetup("The setup needs a sign-in.")

/**
 * An OpenVPN setup file. The server sends the addresses, so they are known only after the first connection.
 * [file] keeps them. The text holds keys and passwords, so it must not be logged.
 */
class OvpnConfig private constructor(
    val content: String, @Volatile var login: JSONObject, override val server: String, val asksUser: Boolean, val asksKey: Boolean,
    private val file: File?,
) : Setup() {
    @Volatile private var pushed = try {
        file?.takeIf { it.exists() }?.let { Pushed(JSONObject(it.readText())) }
    } catch (_: Exception) {
        null
    } ?: Pushed(JSONObject())

    override val addresses get() = pushed.addresses
    override val dns get() = pushed.dns
    override val allowed get() = pushed.allowed

    /** [answer] is what the server sent. */
    fun update(answer: JSONObject) {
        pushed = Pushed(answer)
        try { file?.writeText(answer.toString()) } catch (_: IOException) {}
    }

    // shortcut: networks that the server leaves out also use the VPN, use the "excluded" list when someone needs it
    private class Pushed(answer: JSONObject) {
        val addresses = answer.strings("addresses").map { Cidr.parse(it).first }
        val dns = answer.strings("dns")
        // All traffic waits for the VPN until the server tells which networks it carries.
        val allowed = if (answer.has("routes")) {
            (answer.strings("routes") + answer.strings("addresses")).map { text -> Cidr.parse(text).let { Cidr(it.first, it.second) } }
        } else listOf(Cidr(InetAddress.getByAddress(ByteArray(4)), 0))
    }

    companion object {
        private const val LOGIN = "#netcheck-login "

        fun isOvpn(text: String) = "[Interface]" !in text && text.lineSequence().any { it.trim().startsWith("remote ") }

        /** [file] is where the answers of the server are saved. */
        fun parse(text: String, file: File? = null): OvpnConfig {
            val lines = text.trimStart('\uFEFF').lines()
            val login = lines.firstOrNull { it.startsWith(LOGIN) }?.let {
                try { JSONObject(it.removePrefix(LOGIN)) } catch (_: JSONException) { null }
            }
            val content = lines.filterNot { it.startsWith(LOGIN) }.joinToString("\n")
            val options = options(content)
            if (options["dev"].orEmpty().any { it.startsWith("tap") } || options["dev-type"]?.contains("tap") == true) {
                throw BadSetup("This setup is for a network bridge (tap), which Android does not support.")
            }
            for (name in FILES) if (options[name]?.any { it.isNotEmpty() && it != "[inline]" } == true) {
                throw BadSetup("The setup needs another file for \"$name\". Ask for a setup that has everything in one file.")
            }
            if ("pkcs12" in options) throw BadSetup("Netcheck does not support PKCS12 keys in a setup.")
            val server = options["remote"]!!.first().split(' ').first()
            val asksUser = options["auth-user-pass"]?.none { it == "[inline]" } == true
            val asksKey = "ENCRYPTED" in content.substringAfter("<key>", "").substringBefore("</key>")
            val found = login ?: JSONObject()
            if (asksUser && found.optString("user").isEmpty() || asksKey && found.optString("key").isEmpty()) {
                throw NeedsLogin(asksUser, asksKey)
            }
            return OvpnConfig(content, found, server, asksUser, asksKey, file)
        }

        fun withLogin(text: String, user: String, password: String, key: String): String =
            LOGIN + JSONObject().put("user", user).put("password", password).put("key", key) + "\n" +
                text.lines().filterNot { it.startsWith(LOGIN) }.joinToString("\n")

        /** The values of each option. A block such as <ca> counts as "[inline]". */
        private fun options(content: String): Map<String, List<String>> {
            val found = HashMap<String, List<String>>()
            var block: String? = null
            for (raw in content.lineSequence()) {
                val line = raw.trim()
                if (block != null) {
                    if (line == "</$block>") block = null
                    continue
                }
                if (line.isEmpty() || line[0] == '#' || line[0] == ';') continue
                val inline = line.startsWith("<") && line.endsWith(">")
                val name = if (inline) line.trim('<', '>') else line.substringBefore(' ')
                if (inline) block = name
                val value = if (inline) "[inline]" else line.substringAfter(' ', "").trim()
                found[name] = found[name].orEmpty() + value
            }
            return found
        }

        private val FILES = listOf("ca", "cert", "key", "tls-auth", "tls-crypt", "tls-crypt-v2", "extra-certs", "auth-user-pass")
    }
}

private fun JSONObject.strings(key: String): List<String> = (optJSONArray(key) ?: JSONArray()).let { a -> List(a.length()) { a.getString(it) } }

/** The C++ code in the ovpn folder. Only [Vpn] calls it. */
internal object OvpnNative {
    init {
        System.loadLibrary("netovpn")
    }

    /** The arguments are UTF-8. Returns a problem, or nothing after the start. */
    external fun start(config: ByteArray, user: ByteArray, password: ByteArray, keyPassword: ByteArray): ByteArray

    /** Waits for an event in JSON. Null after [stop]. */
    external fun next(): ByteArray?
    external fun stop()
    external fun reconnect()
}
