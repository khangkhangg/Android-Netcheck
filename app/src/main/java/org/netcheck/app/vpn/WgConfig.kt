package org.netcheck.app.vpn

import java.net.InetAddress
import java.util.Base64

/** [message] is shown to the user. */
class BadSetup(message: String) : Exception(message)

class Cidr(address: InetAddress, val prefix: Int) {
    private val bytes = address.address.also { b ->
        for (i in b.indices) b[i] = (b[i].toInt() and (0xff00 shr (prefix - i * 8).coerceIn(0, 8))).toByte()
    }
    val network: InetAddress = InetAddress.getByAddress(bytes)
    val v6 = bytes.size == 16

    operator fun contains(ip: InetAddress): Boolean =
        ip.address.size == bytes.size && Cidr(ip, prefix).bytes.contentEquals(bytes)

    override fun toString() = "${network.hostAddress}/$prefix"
}

private class Peer(val lines: String, val key: String, val endpoint: Pair<String, Int>?)

/**
 * A WireGuard setup file, also with the extra AmneziaWG settings that GL.iNet calls obfuscation.
 * It holds the private key, so [settings] must not be logged.
 */
class WgConfig private constructor(
    val addresses: List<InetAddress>, val dns: List<String>, val mtu: Int, val allowed: List<Cidr>,
    private val device: String, private val peers: List<Peer>,
) {
    /** Whether internet traffic goes through the VPN, and not only the traffic of a home network. */
    val wholeInternet = listOf("1.1.1.1", "9.9.9.9", "200.0.0.1").all(::carries)
    val v6 = addresses.any { it.address.size == 16 } && carries("2001:4860:4860::8888")
    /** Where the VPN server is, for a name when the user gave none. */
    val server = peers.firstNotNullOf { it.endpoint }.first

    fun carries(ip: String): Boolean = InetAddress.getByName(ip).let { address -> allowed.any { address in it } }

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

            val addresses = own.list("address").map { cidrParts(it).first }
            if (addresses.isEmpty()) throw BadSetup("The setup has no Address line.")
            val device = StringBuilder("private_key=${own.key("privatekey") ?: throw BadSetup("The setup has no PrivateKey line.")}\n")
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
                val networks = peer.list("allowedips").map { val (ip, prefix) = cidrParts(it); Cidr(ip, prefix) }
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

        private fun cidrParts(text: String): Pair<InetAddress, Int> {
            val ip = numeric(text.substringBefore('/')) ?: throw BadSetup("\"$text\" is not a network address.")
            val most = ip.address.size * 8
            val prefix = if ('/' in text) text.substringAfter('/').toIntOrNull() else most
            if (prefix == null || prefix !in 0..most) throw BadSetup("\"$text\" is not a network address.")
            return ip to prefix
        }

        private fun hostPort(text: String): Pair<String, Int> {
            val host = text.substringBeforeLast(':').removeSurrounding("[", "]")
            val port = text.substringAfterLast(':', "").toIntOrNull()
            if (host.isEmpty() || !host.all { it.isLetterOrDigit() || it in ".-_:" } || port == null || port !in 1..65535) {
                throw BadSetup("The server address \"$text\" is not valid.")
            }
            return host to port
        }

        /** Never asks a DNS server, unlike getByName with a name. */
        private fun numeric(text: String): InetAddress? {
            val v4 = text.split('.').let { it.size == 4 && it.all { n -> n.length in 1..3 && n.toIntOrNull() in 0..255 } }
            val v6 = ':' in text && text.all { it in "0123456789abcdefABCDEF:." }
            return if (v4 || v6) try { InetAddress.getByName(text) } catch (_: Exception) { null } else null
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
