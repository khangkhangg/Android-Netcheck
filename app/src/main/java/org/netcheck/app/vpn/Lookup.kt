package org.netcheck.app.vpn

import java.io.DataInputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import org.json.JSONException
import org.json.JSONObject
import org.netcheck.app.tailscale.Link

/** Where websites think that the phone is. The city is an estimate of the lookup service. */
class Place(val ip: String, val city: String?, val country: String, val provider: String?)

private const val HOST = "get.geojs.io"
private const val TIMEOUT = 12_000
private const val MAX_ANSWER = 20_000

/** Asks GeoJS through the VPN, or directly when [vpn] is null. Netcheck itself is never inside the VPN. */
@Throws(IOException::class)
fun lookUpPlace(vpn: Link?): Place {
    // IPv4 on both ways, because the two answers get compared.
    val address = InetAddress.getAllByName(HOST).firstOrNull { it is Inet4Address } ?: throw IOException("No IPv4 address")
    val plain = Socket()
    plain.use {
        plain.soTimeout = TIMEOUT
        val target = if (vpn == null) InetSocketAddress(address, 443) else InetSocketAddress("127.0.0.1", vpn.port)
        plain.connect(target, TIMEOUT)
        if (vpn != null) openThrough(plain, vpn, address, 443)
        val secure = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(plain, HOST, 443, true) as SSLSocket
        // A plain SSLSocket does not compare the name in the certificate.
        secure.sslParameters = secure.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
        secure.outputStream.write(
            "GET /v1/ip/geo.json HTTP/1.0\r\nHost: $HOST\r\nUser-Agent: Netcheck\r\nAccept: application/json\r\n\r\n".toByteArray(),
        )
        val answer = ByteArray(MAX_ANSWER)
        var size = 0
        while (size < MAX_ANSWER) {
            val n = secure.inputStream.read(answer, size, MAX_ANSWER - size)
            if (n < 0) break
            size += n
        }
        return parsePlace(String(answer, 0, size))
    }
}

internal fun parsePlace(answer: String): Place {
    if (answer.substringBefore("\r\n").split(' ').getOrNull(1) != "200") throw IOException("The lookup service gave an error")
    return try {
        val json = JSONObject(answer.substringAfter("\r\n\r\n").let { it.substring(it.indexOf('{').coerceAtLeast(0), it.lastIndexOf('}') + 1) })
        fun text(key: String) = json.optString(key).ifEmpty { null }
        Place(json.getString("ip"), text("city"), json.getString("country_code"), text("organization_name"))
    } catch (e: JSONException) {
        throw IOException("The lookup service sent something else", e)
    }
}

/** SOCKS5 with a password, RFC 1928 and 1929. Java only supports one password for the whole app. */
internal fun openThrough(socket: Socket, vpn: Link, address: InetAddress, port: Int) {
    val out = socket.getOutputStream()
    val input = DataInputStream(socket.getInputStream())
    fun expect(vararg start: Int) = start.forEach { if (input.readUnsignedByte() != it) throw IOException("The VPN refused the connection") }
    out.write(byteArrayOf(5, 1, 2))
    expect(5, 2)
    val user = vpn.user.toByteArray()
    val secret = vpn.secret.toByteArray()
    out.write(byteArrayOf(1, user.size.toByte()) + user + secret.size.toByte() + secret)
    expect(1, 0)
    out.write(byteArrayOf(5, 1, 0, if (address is Inet4Address) 1 else 4) + address.address + byteArrayOf((port shr 8).toByte(), port.toByte()))
    expect(5, 0, 0)
    val rest = when (input.readUnsignedByte()) {
        1 -> 4
        3 -> input.readUnsignedByte()
        else -> 16
    }
    input.readFully(ByteArray(rest + 2))
}
