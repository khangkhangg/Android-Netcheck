package org.netcheck.app.hotspot

import android.net.InetAddresses
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.InterfaceAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import org.netcheck.app.core.ConnKey
import org.netcheck.app.core.Graph
import org.netcheck.app.data.HOTSPOT_UID
import org.netcheck.app.data.isLocal
import org.netcheck.app.tailscale.Link
import org.netcheck.app.vpn.Cidr
import org.netcheck.app.vpn.Vpn
import org.netcheck.app.vpn.WgConfig
import org.netcheck.app.vpn.openThrough

internal const val PROXY_PORT = 8080
private const val TCP = 6
private const val TLS_HANDSHAKE: Byte = 22
private const val HEAD_TIMEOUT = 30_000L
private const val CONNECT_TIMEOUT = 12_000
private const val IDLE = 300_000L
private const val NAME_LIFE = 60_000L

// shortcut: 2 threads for each connection, replace with channels when 300 are too few.
private const val MAX_CONNECTIONS = 300
private const val MAX_PER_DEVICE = 100

/** IPv6 addresses that contain an IPv4 address, which could be a private one. */
private val WRAPPED = listOf("64:ff9b::" to 96, "2002::" to 16)
    .map { (ip, prefix) -> Cidr(InetAddress.getByName(ip), prefix) }

/** The VPN that all traffic must use. Without [setup] and [link] it is not ready, and nothing passes. */
internal class Tunnel(val setup: WgConfig?, val link: Link?)

/** An HTTP proxy for the devices in [network], the phone's hotspot. */
internal class Proxy(private val network: InterfaceAddress, private val tunnel: Tunnel?) {
    private val listener = ServerSocket()
    private val threads = Executors.newCachedThreadPool()
    private val free = Semaphore(MAX_CONNECTIONS)
    private val clients = ConcurrentHashMap.newKeySet<Socket>()
    /** Devices that have not finished their request, with the time they connected. */
    private val waiting = ConcurrentHashMap<Socket, Long>()
    private val flows = ConcurrentHashMap.newKeySet<Flow>()
    private val names = ConcurrentHashMap<String, Pair<InetAddress, Long>>()
    private val devices = Cidr(network.address, network.networkPrefixLength.toInt())

    /** Throws when another app has the port. */
    fun start() {
        listener.reuseAddress = true
        try {
            listener.bind(InetSocketAddress(network.address, PROXY_PORT))
        } catch (e: IOException) {
            close()
            throw e
        }
        threads.execute(::accept)
    }

    fun close() {
        listener.close()
        clients.forEach { it.close() }
        flows.forEach { it.close() }
        threads.shutdown()
    }

    /** Frees the places of devices that stopped answering. */
    fun sweep() {
        val now = System.currentTimeMillis()
        waiting.forEach { (client, since) -> if (now - since > HEAD_TIMEOUT) client.close() }
        flows.forEach { if (now - it.active > IDLE) it.close() }
    }

    /** Ends the connections that new rules block. */
    fun recheck() = flows.forEach { flow ->
        val decision = Graph.policy.decide(HOTSPOT_UID, flow.key.daddr, flow.key.dport, TCP, flow.host)
        if (!decision.allow) {
            Graph.store.opened(flow.key, HOTSPOT_UID, System.currentTimeMillis(), flow.host, decision)
            flow.close()
        }
    }

    private fun accept() {
        while (!listener.isClosed) {
            val client = try {
                listener.accept()
            } catch (_: IOException) {
                continue
            }
            // Apps on this phone could use the proxy to get around their own block.
            val own = client.inetAddress == network.address
            val many = clients.count { it.inetAddress == client.inetAddress } >= MAX_PER_DEVICE
            if (own || many || client.inetAddress !in devices || !free.tryAcquire()) {
                client.close()
                continue
            }
            clients += client
            waiting[client] = System.currentTimeMillis()
            try {
                threads.execute {
                    try {
                        client.use(::serve)
                    } catch (_: IOException) {
                        // The device or the server went away.
                    } finally {
                        clients -= client
                        waiting -= client
                        free.release()
                    }
                }
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                client.close()
            }
            if (listener.isClosed) client.close()
        }
    }

    private fun serve(client: Socket) {
        val input = BufferedInputStream(client.getInputStream())
        val head = readHead(input) ?: return
        waiting -= client
        val request = parseRequest(head) ?: return client.refuse("400 Bad Request")
        if (tunnel != null && (tunnel.link == null || tunnel.setup == null)) return client.refuse("503 VPN Not Ready")
        val address = try {
            find(request.host)
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } ?: return client.refuse("502 Server Not Found")
        val ip = address.hostAddress!!.substringBefore('%')
        // Guests get the internet, not this phone or the home network behind the VPN.
        if (isLocal(ip) || isNearby(address)) return client.refuse("403 Private Address")

        val host = request.host.takeUnless(::isAddress)
        val key = ConnKey(TCP, client.port, ip, request.port)
        val decision = Graph.policy.decide(HOTSPOT_UID, ip, request.port, TCP, host)
        Graph.store.opened(key, HOTSPOT_UID, System.currentTimeMillis(), host, decision)
        if (!decision.allow) return client.refuse("403 Blocked by Netcheck")
        val server = Socket()
        val flow = Flow(key, host, client, server)
        flows += flow
        try {
            try {
                connect(server, address, request.port)
            } catch (_: IOException) {
                return client.refuse("502 No Answer")
            }
            // The rules or the VPN may have changed since the request came in.
            if (listener.isClosed || !Graph.policy.decide(HOTSPOT_UID, ip, request.port, TCP, host).allow) return
            server.soTimeout = 0
            if (request.head == null) client.write("HTTP/1.1 200 Connected\r\n\r\n".toByteArray())
            else flow.send(request.head)
            val upload = threads.submit { flow.copy(input, server, flow.sent, tunnel = request.head == null) }
            flow.copy(server.getInputStream(), client, flow.received)
            upload.get()
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            // The proxy stops.
        } finally {
            flow.close()
            flow.report(true)
            flows -= flow
        }
    }

    /** Also true for neighbors with a public address, such as with IPv6 at home. */
    private fun isNearby(address: InetAddress) = WRAPPED.any { address in it } ||
        NetworkInterface.getNetworkInterfaces().asSequence().flatMap { it.interfaceAddresses }
            .any { address in Cidr(it.address, it.networkPrefixLength.toInt()) }

    /** Through the VPN when it carries the internet, so that the phone's network does not learn the names. */
    private fun find(host: String): InetAddress? {
        val setup = tunnel?.setup
        if (isAddress(host)) return InetAddresses.parseNumericAddress(host)
        if (setup?.wholeInternet != true) return Vpn.resolve(host)?.let(InetAddress::getByName)
        val now = System.currentTimeMillis()
        names[host]?.takeIf { now - it.second < NAME_LIFE }?.let { return it.first }
        val dns = InetAddress.getByName(setup.dns.firstOrNull { ':' !in it } ?: "9.9.9.9")
        val id = SecureRandom().nextInt(0x10000)
        val answer = Socket().use { socket ->
            throughVpn(socket, dns, 53)
            socket.write(dnsQuestion(host, id))
            val input = DataInputStream(socket.getInputStream())
            ByteArray(input.readUnsignedShort()).also(input::readFully)
        }
        if (names.size > 1_000) names.clear()
        return dnsAddress(answer, id)?.also { names[host] = it to now }
    }

    private fun connect(server: Socket, address: InetAddress, port: Int) {
        if (tunnel?.setup?.carries(address.hostAddress!!) == true) throughVpn(server, address, port)
        // The VPN carries no IPv6, or not all of it. Going around it would show the phone's address.
        else if (tunnel?.setup?.wholeInternet == true) throw IOException("Not carried by the VPN")
        else server.connect(InetSocketAddress(address, port), CONNECT_TIMEOUT)
    }

    private fun throughVpn(socket: Socket, address: InetAddress, port: Int) {
        val link = tunnel?.link ?: throw IOException("No VPN")
        socket.soTimeout = CONNECT_TIMEOUT
        socket.connect(InetSocketAddress("127.0.0.1", link.port), CONNECT_TIMEOUT)
        openThrough(socket, link, address, port)
    }
}

private fun Socket.write(data: ByteArray) = getOutputStream().write(data)

private fun Socket.refuse(status: String) =
    write("HTTP/1.1 $status\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())

/** One open connection between a device and a server. */
private class Flow(val key: ConnKey, val host: String?, private val client: Socket, private val server: Socket) {
    val sent = AtomicLong()
    val received = AtomicLong()
    private val ended = AtomicBoolean()
    @Volatile var active = System.currentTimeMillis()
    @Volatile private var reported = 0L

    fun close() {
        client.close()
        server.close()
    }

    fun send(head: ByteArray) {
        server.write(head)
        sent.addAndGet(head.size.toLong())
        // The text of a guest's request is private, so there is no preview.
        Graph.store.payload(key, encrypted = false, preview = null)
    }

    /** [tunnel] is true for the first direction of a tunnel, whose first byte shows the encryption. */
    fun copy(input: InputStream, to: Socket, count: AtomicLong, tunnel: Boolean = false) {
        try {
            val buffer = ByteArray(16_384)
            var first = tunnel
            while (true) {
                val size = input.read(buffer)
                if (size < 0) break
                to.getOutputStream().write(buffer, 0, size)
                if (first) Graph.store.payload(key, buffer[0] == TLS_HANDSHAKE, null)
                first = false
                active = System.currentTimeMillis()
                count.addAndGet(size.toLong())
                if (active - reported > 1_000) report(false)
            }
            to.shutdownOutput()
        } catch (_: IOException) {
            close()
        }
    }

    fun report(closed: Boolean) {
        if (closed && !ended.compareAndSet(false, true)) return
        reported = System.currentTimeMillis()
        Graph.store.usage(key, sent.get(), received.get(), closed)
    }
}
