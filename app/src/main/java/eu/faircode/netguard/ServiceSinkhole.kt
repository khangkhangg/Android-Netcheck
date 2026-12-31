package eu.faircode.netguard

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.util.LruCache
import java.io.File
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.netcheck.app.core.ConnKey
import org.netcheck.app.core.Graph
import org.netcheck.app.data.chooseName
import org.netcheck.app.engine.Debug
import org.netcheck.app.engine.EngineImpl
import org.netcheck.app.engine.hasProgram
import org.netcheck.app.engine.httpPreview
import org.netcheck.app.tailscale.Link
import org.netcheck.app.tailscale.Tailscale
import org.netcheck.app.tailscale.isTailscaleAddress
import org.netcheck.app.tailscale.isTailscaleName
import org.netcheck.app.vpn.Vpn
import org.netcheck.app.vpn.Setup

/**
 * The VPN that carries traffic to the C engine. Modeled on NetGuard's ServiceSinkhole, GPLv3.
 * The C code looks up this class and its private callbacks by name.
 * Starts, stops and restarts run on the main thread. Callbacks run on the tunnel thread.
 */
@Suppress("unused", "FunctionName")
class ServiceSinkhole : VpnService() {
    private external fun jni_init(sdk: Int): Long
    private external fun jni_start(context: Long, loglevel: Int)
    private external fun jni_run(context: Long, tun: Int, fwd53: Boolean, rcode: Int)
    private external fun jni_stop(context: Long)
    private external fun jni_clear(context: Long)
    private external fun jni_recheck(context: Long)
    private external fun jni_get_mtu(): Int
    private external fun jni_pcap(name: String?, recordSize: Int, fileSize: Int)
    private external fun jni_socks5(addr: String, port: Int, username: String, password: String)
    private external fun jni_done(context: Long)

    private val main = Handler(Looper.getMainLooper())
    private val scope = MainScope()
    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }

    private var native = 0L
    private var vpn: ParcelFileDescriptor? = null
    private var tunnelThread: Thread? = null
    private var network: Network? = null
    private var setupName = ""
    @Volatile private var properties: LinkProperties? = null
    @Volatile private var dnsServers = emptySet<String>()
    /** Where Tailscale or the user's VPN takes traffic. Null while neither is ready. */
    @Volatile private var tunnel: Link? = null
    @Volatile private var setup: Setup? = null

    /** The only app in the VPN, which then owns all traffic that Android does not name. */
    @Volatile private var onlyUid = Process.INVALID_UID

    /** Address to the latest lookups with that answer, see [chooseName]. */
    private val names = LruCache<String, List<Pair<Int, String>>>(8192)
    /** Address to the uids that looked it up, with the time. Only explains a connection, never blocks one. */
    private val askers = LruCache<String, Map<Int, Long>>(4096)
    private val serverNames = LruCache<ConnKey, String>(2048)
    private val reported = LruCache<ConnKey, Pair<Long, Boolean>>(4096)
    /** The start of plain web answers that are not judged yet. */
    private val heads = LruCache<ConnKey, ByteArray>(64)

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onLinkPropertiesChanged(changed: Network, new: LinkProperties) {
            val reconnect = changed != network || dnsOf(new) != dnsServers
            val moved = network != null && changed != network
            network = changed
            properties = new
            Tailscale.network(new.interfaceName)
            Vpn.network(moved)
            if (vpn != null && reconnect) connect()
        }
    }

    override fun onCreate() {
        super.onCreate()
        native = jni_init(Build.VERSION.SDK_INT)
        instance = this
        EngineImpl.pcapFile?.let(::startPcap)
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, "Protection status", NotificationManager.IMPORTANCE_LOW))
        // The default network of a VPN's own app is that VPN from Android 12, which hides changes of the real one.
        if (Build.VERSION.SDK_INT >= 31) {
            val request = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
            connectivity.registerBestMatchingNetworkCallback(request, networkCallback, main)
        } else connectivity.registerDefaultNetworkCallback(networkCallback, main)
        scope.launch {
            Graph.settings.state.map { it.watchOnly }.distinctUntilChanged().drop(1)
                .collect { if (vpn != null) connect() }
        }
        scope.launch {
            Graph.settings.state.map { Triple(it.tailscale, it.tailnet, it.vpn) }.distinctUntilChanged().drop(1)
                .collect { if (vpn != null) { connect(); syncTunnels() } }
        }
        scope.launch {
            combine(Tailscale.link, Vpn.link) { a, b -> a ?: b }.distinctUntilChanged().drop(1)
                .collect { if (vpn != null && it != tunnel) connect() }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            Graph.settings.update { it.copy(watching = false) }
            shutdown()
            return START_NOT_STICKY
        }
        notifications.cancel(NOTIFY_STOPPED)
        startForeground(NOTIFY_RUNNING, runningNotification())
        if (vpn == null) {
            network = connectivity.activeNetwork
            properties = connectivity.getLinkProperties(network)
            connect()
            syncTunnels()
        }
        checkLock()
        return if (vpn == null) START_NOT_STICKY else START_STICKY
    }

    override fun onRevoke() {
        main.post { fail("Android gave the VPN to another app or turned it off") }
    }

    override fun onDestroy() {
        instance = null
        scope.cancel()
        connectivity.unregisterNetworkCallback(networkCallback)
        shutdown()
        jni_pcap(null, 0, 0)
        jni_done(native)
        super.onDestroy()
    }

    fun stop() {
        Graph.settings.update { it.copy(watching = false) }
        main.post { shutdown() }
    }

    fun checkLock() {
        EngineImpl.locked.value = isLockdownEnabled
    }

    fun recheck() {
        main.post { if (tunnelThread != null) jni_recheck(native) }
    }

    /** Main thread. Applies a started or ended [Debug] recording. */
    fun reconnect() {
        if (vpn == null) return
        connect()
        notifications.notify(NOTIFY_RUNNING, runningNotification())
    }

    fun startPcap(file: File) = jni_pcap(file.path, 65535, 64 * 1024 * 1024)

    fun stopPcap() = jni_pcap(null, 0, 0)

    private fun syncTunnels() {
        val prefs = Graph.settings.state.value
        if (vpn != null && prefs.tailscale) Tailscale.start(this) else Tailscale.stop()
        if (vpn != null && prefs.vpn.isNotEmpty()) Vpn.start(setup) else Vpn.stop()
    }

    private fun connect() {
        val old = vpn
        stopTunnel()
        // The new interface opens before the old one closes, so no traffic leaves unchecked.
        tunnel = Tailscale.link.value ?: Vpn.link.value
        loadSetup()
        val next = try {
            establishVpn()
        } catch (e: Exception) {
            Log.e(TAG, "VPN setup failed", e)
            null
        }
        old?.close()
        vpn = next
        if (next == null) {
            fail("The VPN could not start")
            return
        }

        val fd = next.fd
        tunnel.let { jni_socks5(LOOPBACK, it?.port ?: 0, it?.user.orEmpty(), it?.secret.orEmpty()) }
        jni_start(native, Log.ERROR)
        lateinit var thread: Thread
        thread = Thread({
            jni_run(native, fd, true, DNS_NXDOMAIN)
            main.post { if (tunnelThread === thread) fail("The traffic engine stopped") }
        }, "netcheck-tunnel")
        tunnelThread = thread
        thread.start()

        if (!EngineImpl.running.value) {
            EngineImpl.startedAt.value = System.currentTimeMillis()
            EngineImpl.running.value = true
            Graph.settings.update { it.copy(watching = true) }
        }
    }

    private fun stopTunnel() {
        val thread = tunnelThread ?: return
        tunnelThread = null
        jni_stop(native)
        thread.join()
        jni_clear(native)
    }

    private fun shutdown() {
        stopTunnel()
        vpn?.close()
        vpn = null
        syncTunnels()
        EngineImpl.running.value = false
        EngineImpl.startedAt.value = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** Closing the VPN gives apps their normal internet back, and the notification tells the user. */
    private fun fail(reason: String) {
        shutdown()
        notifications.notify(NOTIFY_STOPPED, Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle("Netcheck stopped")
            .setContentText(
                if (EngineImpl.locked.value) "$reason. The VPN lock is on, so apps have no internet."
                else "$reason. Your internet works, but it is not checked.",
            )
            .setContentIntent(openApp())
            .setAutoCancel(true)
            .build())
    }

    private fun runningNotification(): Notification {
        val stop = PendingIntent.getService(this, 0,
            Intent(this, ServiceSinkhole::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle(Debug.session.value?.let { "Recording ${it.name}. ${Debug.others(EngineImpl.locked.value)}." } ?: "Netcheck is checking your traffic")
            .setContentIntent(openApp())
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }

    private fun openApp(): PendingIntent? =
        packageManager.getLaunchIntentForPackage(packageName)
            ?.let { PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE) }

    private fun establishVpn(): ParcelFileDescriptor? {
        dnsServers = dnsOf(properties)

        val builder = Builder()
            .setSession("Netcheck")
            .setMtu(jni_get_mtu())
            .setMetered(false)
            .addAddress("10.215.173.1", 32)
        val setup = setup
        // Android stops the IPv6 of all apps when the VPN has none, so nothing goes around a VPN without IPv6.
        if (setup == null || !setup.wholeInternet || setup.v6) {
            builder.addAddress("fd00:1:fd00:1:fd00:1:fd00:1", 128)
                .addRoute("2000::", 3) // public IPv6 only
                .addRoute("64:ff9b::", 96) // IPv4 servers on IPv6-only networks (NAT64)
            setup?.allowed?.filter { it.v6 && it.prefix > 0 }?.forEach { builder.addRoute(it.network, it.prefix) }
        }
        setup?.allowed?.filter { !it.v6 && it.prefix > 0 }?.forEach { builder.addRoute(it.network, it.prefix) }
        openApp()?.let(builder::setConfigureIntent)
        properties?.domains?.let(builder::addSearchDomain)
        val prefs = Graph.settings.state.value
        if (prefs.tailscale) {
            builder.addRoute("fd7a:115c:a1e0::", 48)
            // Lets a short name such as "nas" find a Tailscale device.
            if (prefs.tailnet.isNotEmpty()) builder.addSearchDomain(prefs.tailnet)
        }
        // A VPN for the whole internet also reaches the home network behind it, but not the network the phone is in.
        addRoutes(builder, 0, 0, if (setup?.wholeInternet == true) NEVER_ROUTED + ownNetworks() else LOCAL_RANGES)
        for (dns in dnsServers) {
            builder.addDnsServer(dns)
            builder.addRoute(dns, if (':' in dns) 128 else 32) // the router is often the DNS server
        }

        val chosen = Debug.session.value?.let { setOf(it.pkg) } ?: Graph.settings.state.value.watchOnly
        val watched = chosen.filter { it != packageName }.mapNotNull {
            try {
                builder.addAllowedApplication(it)
                packageManager.getPackageUid(it, 0)
            } catch (_: PackageManager.NameNotFoundException) {
                null
            }
        }
        onlyUid = watched.distinct().singleOrNull() ?: Process.INVALID_UID
        // Android accepts either an allow list or a deny list. An allow list already leaves this app out.
        if (watched.isEmpty()) builder.addDisallowedApplication(packageName)
        return builder.establish()
    }

    private fun ownNetworks() = properties?.linkAddresses.orEmpty().filter { it.address is Inet4Address }.map {
        val address = it.address.address.fold(0L) { n, byte -> n shl 8 or (byte.toLong() and 0xff) }
        range(address and (0xffffffffL shl (32 - it.prefixLength)), it.prefixLength)
    }

    /** Routes all IPv4 except [skip], so printers, casting and file shares keep working. */
    private fun addRoutes(builder: Builder, start: Long, prefix: Int, skip: List<LongRange>) {
        val end = start + (1L shl (32 - prefix))
        val overlaps = skip.filter { it.first < end && start <= it.last }
        if (overlaps.isEmpty()) {
            val bytes = ByteArray(4) { (start shr (24 - 8 * it)).toByte() }
            builder.addRoute(InetAddress.getByAddress(bytes), prefix)
        } else if (overlaps.none { it.first <= start && end - 1 <= it.last }) {
            addRoutes(builder, start, prefix + 1, skip)
            addRoutes(builder, (start + end) / 2, prefix + 1, skip)
        }
    }

    private fun loadSetup() {
        val name = Graph.settings.state.value.vpn
        if (name != setupName) {
            setup = if (name.isEmpty()) null else Vpn.load(this, name)
            setupName = name
        }
    }

    private fun dnsOf(properties: LinkProperties?): Set<String> {
        val setup = setup ?: return phoneDns(properties)
        val own = setup.dns.filter { setup.v6 || !setup.wholeInternet || ':' !in it }.toSet()
        // The DNS server of the phone's network is not reachable through the VPN.
        return own.ifEmpty { if (setup.wholeInternet) setOf(PUBLIC_DNS.first()) else phoneDns(properties) }
    }

    private fun phoneDns(properties: LinkProperties?): Set<String> =
        properties?.dnsServers.orEmpty()
            .filterNot { it.isLoopbackAddress || it.isAnyLocalAddress || it is Inet6Address && it.isLinkLocalAddress }
            .mapNotNull { it.hostAddress }
            .toSet()
            .ifEmpty { PUBLIC_DNS }

    /** Lookups through the phone's own DNS servers are never listed. Only those of blocked apps are dropped. */
    private fun isSystemDns(daddr: String, dport: Int) = dport == 53 && daddr in dnsServers

    private fun nativeExit(reason: String?) {
        Log.e(TAG, "Engine exit: $reason")
    }

    private fun nativeError(error: Int, message: String?) {
        Log.e(TAG, "Engine error $error: $message")
    }

    /** The C code calls this for blocked DNS answers. */
    private fun logPacket(packet: Packet) = Unit

    private fun dnsResolved(record: ResourceRecord) {
        saveName(record.uid, record.Resource, record.QName.lowercase())
        if (record.uid >= Process.FIRST_APPLICATION_UID) {
            askers.put(record.Resource, recentAskers(record.Resource) + (record.uid to SystemClock.elapsedRealtime()))
        }
    }

    private fun saveName(uid: Int, address: String, name: String) {
        val new = uid to name
        names.put(address, (listOf(new) + names.get(address).orEmpty().filter { it != new }).take(16))
    }

    private fun recentAskers(address: String): Map<Int, Long> {
        val oldest = SystemClock.elapsedRealtime() - ASKED_MS
        return askers.get(address).orEmpty().filterValues { it >= oldest }
    }

    private fun isDomainBlocked(name: String, uid: Int): Boolean =
        Graph.policy.isDomainBlocked(name.lowercase().split(' '), if (uid == Process.INVALID_UID) onlyUid else uid)

    private fun getUidQ(version: Int, protocol: Int, saddr: String, sport: Int, daddr: String, dport: Int): Int {
        if (protocol != TCP && protocol != UDP) return onlyUid
        val uid = try {
            connectivity.getConnectionOwnerUid(protocol,
                InetSocketAddress(saddr, sport), InetSocketAddress(daddr, dport))
        } catch (e: Exception) {
            Log.w(TAG, "No owner for a connection", e)
            Process.INVALID_UID
        }
        return if (uid == Process.INVALID_UID) onlyUid else uid
    }

    private fun isAddressAllowed(packet: Packet): Allowed? = try {
        val systemDns = isSystemDns(packet.daddr, packet.dport)
        val prefs = Graph.settings.state.value
        val viaTailscale = prefs.tailscale &&
            (isTailscaleName(packet.data, prefs.tailnet) || !systemDns && isTailscaleAddress(packet.daddr))
        when {
            // Without this, Android may encrypt its DNS on its own, and blocked names get through.
            packet.dport == 853 && packet.daddr in dnsServers && properties?.privateDnsServerName == null -> null
            systemDns && Graph.policy.isAppBlocked(packet.uid) -> null
            !systemDns && !isPacketAllowed(packet) -> null
            prefs.vpn.isNotEmpty() -> throughVpn(packet, systemDns)
            !viaTailscale -> Allowed()
            packet.protocol != TCP && packet.protocol != UDP -> null // ping is not supported
            else -> tunnel?.let { Allowed(LOOPBACK, it.port) } // never past a Tailscale that is not ready
        }
    } catch (e: Exception) {
        Log.e(TAG, "Policy failed", e) // a bug here must not cut off the internet
        if (Graph.settings.state.value.vpn.isEmpty()) Allowed() else null
    }

    /** Null while the VPN is not ready, so nothing goes around it. */
    private fun throughVpn(packet: Packet, systemDns: Boolean): Allowed? {
        val setup = setup ?: return null
        val phoneDns = systemDns && setup.dns.isEmpty() && !setup.wholeInternet
        return when {
            phoneDns || !setup.carries(packet.daddr) -> Allowed()
            packet.protocol != TCP && packet.protocol != UDP -> null // ping is not supported
            else -> tunnel?.let { Allowed(LOOPBACK, it.port) }
        }
    }

    private fun isPacketAllowed(packet: Packet): Boolean {
        val key = ConnKey(packet.protocol, packet.sport, packet.daddr, packet.dport)
        val recheck = packet.data == "recheck"
        if (!recheck) serverNames.remove(key)
        fun decide(name: String?) =
            Graph.policy.decide(packet.uid, packet.daddr, packet.dport, packet.protocol, name)
        val host = serverNames.get(key)
            ?: chooseName(names.get(packet.daddr).orEmpty(), packet.uid, packet.protocol == UDP) { decide(it).allow }
        val decision = decide(host)

        val transport = packet.protocol == TCP || packet.protocol == UDP
        if (recheck) {
            if (!decision.allow && transport) Graph.store.opened(key, packet.uid, packet.time, host, decision)
            return decision.allow
        }

        // Android repeats unanswered packets, which must not count as new connections.
        val now = SystemClock.elapsedRealtime()
        val last = reported.put(key, now to decision.allow)
        if (last == null || last.second != decision.allow || now - last.first > REPEAT_MS) {
            val asked = if (packet.uid < 0) recentAskers(packet.daddr).keys else emptySet()
            Graph.store.opened(key, packet.uid, packet.time, host, decision, asked)
            if (!transport && decision.allow) Graph.store.usage(key, 0, 0, true) // pings have no end
        }
        return decision.allow
    }

    private fun isServerAllowed(uid: Int, sport: Int, daddr: String, dport: Int, name: String): Boolean {
        val key = ConnKey(TCP, sport, daddr, dport)
        val host = name.lowercase()
        serverNames.put(key, host)
        Graph.store.resolved(key, host)
        val decision = Graph.policy.decide(uid, daddr, dport, TCP, host)
        // A blocked name must not also stop the good servers at this address.
        if (decision.allow) saveName(uid, daddr, host)
        if (!decision.allow) Graph.store.opened(key, uid, System.currentTimeMillis(), host, decision)
        return decision.allow
    }

    /**
     * 0 stops the download, 1 allows it, 2 also asks for the next part.
     * [response] is part of a plain web answer, or null when the connection received a lot of data.
     */
    private fun isDownloadAllowed(
        protocol: Int, uid: Int, sport: Int, daddr: String, dport: Int, response: ByteArray?, first: Boolean,
    ): Int = try {
        val key = ConnKey(protocol, sport, daddr, dport)
        val old = heads.remove(key)
        val head = response?.let { if (first || old == null) it else old + it }
        val program = if (head == null) false else hasProgram(head)
        when {
            program == null -> {
                heads.put(key, head!!)
                2
            }
            head != null && !program -> 1
            else -> {
                val host = serverNames.get(key) ?: chooseName(names.get(daddr).orEmpty(), uid, false) {
                    Graph.policy.decideDownload(uid, daddr, it, program).allow
                }
                val decision = Graph.policy.decideDownload(uid, daddr, host, program)
                if (!decision.allow) Graph.store.opened(key, uid, System.currentTimeMillis(), host, decision)
                if (decision.allow) 1 else 0
            }
        }
    } catch (e: Exception) {
        Log.e(TAG, "Download check failed", e) // a bug here must not cut off the internet
        1
    }

    private fun payloadSeen(protocol: Int, sport: Int, daddr: String, dport: Int, plain: ByteArray?) {
        // Tailscale encrypts everything between the devices.
        val encrypted = plain == null || Graph.settings.state.value.tailscale && isTailscaleAddress(daddr)
        Graph.store.payload(ConnKey(protocol, sport, daddr, dport), encrypted, if (encrypted) null else plain?.let(::httpPreview))
    }

    private fun accountUsage(usage: Usage) {
        if (isSystemDns(usage.DAddr, usage.DPort)) return
        val key = ConnKey(usage.Protocol, usage.SPort, usage.DAddr, usage.DPort)
        Graph.store.usage(key, usage.Sent, usage.Received, usage.Closed)
        if (usage.Closed) {
            reported.remove(key)
            serverNames.remove(key)
        }
    }

    companion object {
        @Volatile var instance: ServiceSinkhole? = null
            private set

        fun recordingSaved(context: Context, name: String) {
            val saved = Debug.saved.value?.uri != null
            val open = context.packageManager.getLaunchIntentForPackage(context.packageName)
                ?.let { PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE) }
            context.getSystemService(NotificationManager::class.java).notify(
                NOTIFY_RECORDED,
                Notification.Builder(context, CHANNEL)
                    .setSmallIcon(android.R.drawable.ic_lock_lock)
                    .setContentTitle(if (saved) "Recording of $name is in Download" else "Recording of $name could not be saved")
                    .setContentText("Netcheck is back to its normal setup.")
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .build(),
            )
        }

        private const val TAG = "Netcheck"
        private const val CHANNEL = "engine"
        private const val ACTION_STOP = "org.netcheck.app.STOP"
        private const val NOTIFY_RUNNING = 1
        private const val NOTIFY_STOPPED = 2
        private const val NOTIFY_RECORDED = 3
        private const val LOOPBACK = "127.0.0.1"
        private const val TCP = 6
        private const val UDP = 17
        private const val DNS_NXDOMAIN = 3
        private const val REPEAT_MS = 120_000L
        private const val ASKED_MS = 600_000L
        private val PUBLIC_DNS = setOf("9.9.9.9", "2620:fe::fe")

        private fun range(start: Long, prefix: Int) = start until start + (1L shl (32 - prefix))
        private val NEVER_ROUTED = listOf(
            range(0x7F000000, 8), // 127.0.0.0
            range(0xA9FE0000, 16), // 169.254.0.0
            range(0xE0000000, 3), // multicast and broadcast
        )
        private val LOCAL_RANGES = NEVER_ROUTED + listOf(
            range(0x0A000000, 8), // 10.0.0.0
            range(0xAC100000, 12), // 172.16.0.0
            range(0xC0A80000, 16), // 192.168.0.0
        )

        init {
            System.loadLibrary("netguard")
        }
    }
}
