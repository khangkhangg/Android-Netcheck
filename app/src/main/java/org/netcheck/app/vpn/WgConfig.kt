package org.netcheck.app.vpn

import java.net.InetAddress
import java.util.Base64

/** [message] is shown to the user. */
open class BadSetup(message: String) : Exception(message)

/** VPN companies leave the key out when the user made it somewhere else. */
class NoPrivateKey : BadSetup("The setup has no private key.")

class Cidr(address: InetAddress, val prefix: Int) {
    private val bytes = address.address.also { b ->
        for (i in b.indices) b[i] = (b[i].toInt() and (0xff00 shr (prefix - i * 8).coerceIn(0, 8))).toByte()
    }
    val network: InetAddress = InetAddress.getByAddress(bytes)
    val v6 = bytes.size == 16

    operator fun contains(ip: InetAddress): Boolean =
        ip.address.size == bytes.size && Cidr(ip, prefix).bytes.contentEquals(bytes)

    override fun toString() = "${network.hostAddress}/$prefix"

    companion object {
        /** The address before the slash, and the size of the network. */
        fun parse(text: String): Pair<InetAddress, Int> {
            val ip = numeric(text.substringBefore('/')) ?: throw BadSetup("\"$text\" is not a network address.")
            val most = ip.address.size * 8
            val prefix = if ('/' in text) text.substringAfter('/').toIntOrNull() else most
            if (prefix == null || prefix !in 0..most) throw BadSetup("\"$text\" is not a network address.")
            return ip to prefix
        }
    }
}

/** Never asks a DNS server, unlike getByName with a name. */
private fun numeric(text: String): InetAddress? {
    val v4 = text.split('.').let { it.size == 4 && it.all { n -> n.length in 1..3 && n.toIntOrNull() in 0..255 } }
    val v6 = ':' in text && text.all { it in "0123456789abcdefABCDEF:." }
    return if (v4 || v6) try { InetAddress.getByName(text) } catch (_: Exception) { null } else null
}

/** What the rest of Netcheck needs to know about a VPN. */
abstract class Setup {
    abstract val addresses: List<InetAddress>
    abstract val dns: List<String>
    abstract val allowed: List<Cidr>
    /** Where the VPN server is, for a name when the user gave none. */
    abstract val server: String
    /** Whether internet traffic goes through the VPN, and not only the traffic of a home network. */
    val wholeInternet get() = listOf("1.1.1.1", "9.9.9.9", "200.0.0.1").all(::carries)
    val v6 get() = addresses.any { it.address.size == 16 } && carries("2001:4860:4860::8888")

    fun carries(ip: String): Boolean = InetAddress.getByName(ip).let { address -> allowed.any { address in it } }

    companion object {
        /** Throws [BadSetup]. The server of an OpenVPN setup sends details, which are kept in [file]. */
        fun parse(text: String, file: java.io.File? = null): Setup =
            if (OvpnConfig.isOvpn(text)) OvpnConfig.parse(text, file) else WgConfig.parse(text)
    }
}

private class Peer(val lines: String, val key: String, val endpoint: Pair<String, Int>?)

/**
 * A WireGuard setup file, also with the extra AmneziaWG settings that GL.iNet calls obfuscation.
 * It holds the private key, so [settings] must not be logged.
 */
class WgConfig private constructor(
    override val addresses: List<InetAddress>, override val dns: List<String>, val mtu: Int, override val allowed: List<Cidr>,
    private val device: String, private val peers: List<Peer>,
) : Setup() {
    override val server = peers.firstNotNullOf { it.endpoint }.first

    /** [resolve] turns a server name into an address, or null without internet. */
    fun settings(resolve: (String) -> String?): String =
        device + peers.joinToString("") { it.lines + endpoint(it, resolve) }

    /** Only the server addresses, for a running tunnel. */
    fun endpoints(resolve: (String) -> String?): String = peers.joinToString("") { peer ->
        endpoint(peer, resolve).ifEmpty { null }?.let { "public_key=${peer.key}\nupdate_only=true\n$it" }.orEmpty()
    }

    private fun endpoint(peer: Peer, resolve: (String) -> String?): String {
        val (host, port) = peer.endpoint ?: return ""
        val ip = resolve(host) ?: return ""
        return "endpoint=${if (':' in ip) "[$ip]" else ip}:$port\n"
    }

    companion object {
        /** The setup in [text] with the private key that the user typed. */
        fun withKey(text: String, key: String): String = text.lines()
            .filterNot { it.substringBefore('=').trim().equals("PrivateKey", true) }
            .joinToString("\n") { if (it.trim().equals("[Interface]", true)) "$it\nPrivateKey = ${key.trim()}" else it }

        fun parse(text: String): WgConfig {
            var interfaceKeys: Map<String, List<String>>? = null
            val peerKeys = ArrayList<Map<String, List<String>>>()
            var section: HashMap<String, List<String>>? = null
            for (raw in text.lineSequence()) {
                val line = raw.substringBefore('#').trim().trimStart('\uFEFF')
                when {
                    line.isEmpty() || line.startsWith(";") -> Unit
                    line.equals("[Interface]", true) -> section = HashMap<String, List<String>>().also { interfaceKeys = it }
                    line.equals("[Peer]", true) -> section = HashMap<String, List<String>>().also { peerKeys += it }
                    '=' in line -> section?.let {
                        val key = line.substringBefore('=').trim().lowercase()
                        it[key] = it[key].orEmpty() + line.substringAfter('=').trim()
                    }
                }
            }
            val own = interfaceKeys
            if (own == null || peerKeys.isEmpty()) throw BadSetup("This is not a WireGuard setup.")

            val addresses = own.list("address").map { Cidr.parse(it).first }
            if (addresses.isEmpty()) throw BadSetup("The setup has no Address line.")
            // Some files have a text such as <insert_your_private_key_here>.
            if (own["privatekey"]?.last().orEmpty().let { it.isEmpty() || '<' in it }) throw NoPrivateKey()
            val device = StringBuilder("private_key=${own.key("privatekey")}\n")
            for ((name, setting) in EXTRA) {
                val value = own[name]?.last()?.ifEmpty { null } ?: continue
                device.append(setting).append('=').append(
                    when (setting) {
                        "header_protection_key" -> own.key(name)
                        "random_trailers", "disable_cookies" -> value.lowercase() in listOf("on", "true", "1")
                        else -> value
                    },
                ).append('\n')
            }
            // The library subtracts these without a check.
            val junk = listOf("jmin", "jmax").map { own[it]?.last()?.toIntOrNull() ?: 0 }
            if (junk[0] > junk[1]) throw BadSetup("Jmin is larger than Jmax.")

            val allowed = ArrayList<Cidr>()
            val peers = peerKeys.map { peer ->
                val key = peer.key("publickey") ?: throw BadSetup("A server has no PublicKey line.")
                val networks = peer.list("allowedips").map { val (ip, prefix) = Cidr.parse(it); Cidr(ip, prefix) }
                allowed += networks
                val keepalive = peer["persistentkeepalive"]?.last()?.toIntOrNull()
                val lines = buildString {
                    append("public_key=$key\n")
                    peer.key("presharedkey")?.let { append("preshared_key=$it\n") }
                    keepalive?.let { append("persistent_keepalive_interval=$it\n") }
                    networks.forEach { append("allowed_ip=$it\n") }
                }
                Peer(lines, key, peer["endpoint"]?.last()?.let(::hostPort))
            }
            if (peers.none { it.endpoint != null }) throw BadSetup("The setup has no Endpoint line, so the server is unknown.")
            if (allowed.isEmpty()) throw BadSetup("The setup has no AllowedIPs line.")
            val mtu = own["mtu"]?.last()?.toIntOrNull()?.takeIf { it in 576..1500 } ?: 1420
            // Names in the DNS line are search domains, which this app does not use.
            val dns = own.list("dns").filter { numeric(it) != null }
            return WgConfig(addresses, dns, mtu, allowed, device.toString(), peers)
        }

        private fun Map<String, List<String>>.list(key: String) =
            this[key].orEmpty().flatMap { it.split(',') }.map { it.trim() }.filter { it.isNotEmpty() }

        /** Base64 in the file, hex in the library. */
        private fun Map<String, List<String>>.key(name: String): String? {
            val value = this[name]?.last()?.ifEmpty { null } ?: return null
            val bytes = try { Base64.getDecoder().decode(value) } catch (_: IllegalArgumentException) { null }
            if (bytes?.size != 32) throw BadSetup("One of the keys in the setup is damaged.")
            return bytes.joinToString("") { "%02x".format(it) }
        }

        private fun hostPort(text: String): Pair<String, Int> {
            val host = text.substringBeforeLast(':').removeSurrounding("[", "]")
            val port = text.substringAfterLast(':', "").toIntOrNull()
            if (host.isEmpty() || !host.all { it.isLetterOrDigit() || it in ".-_:" } || port == null || port !in 1..65535) {
                throw BadSetup("The server address \"$text\" is not valid.")
            }
            return host to port
        }

        /** Key in the file to key in the library. */
        private val EXTRA = (
            listOf("jc", "jmin", "jmax", "s1", "s2", "s3", "s4", "h1", "h2", "h3", "h4", "i1", "i2", "i3", "i4", "i5") +
                listOf(
                    "header_protection_key", "content_padding_addition", "rekey_after_time", "rekey_timeout",
                    "reject_after_time", "keepalive_timeout", "max_handshake_attempts", "random_trailers", "disable_cookies",
                )
            ).associateBy { it.replace("_", "") }
    }
}
