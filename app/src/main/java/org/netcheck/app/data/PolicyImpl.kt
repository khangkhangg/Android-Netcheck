package org.netcheck.app.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import org.netcheck.app.core.AdBlocking
import org.netcheck.app.core.Decision
import org.netcheck.app.core.Graph
import org.netcheck.app.core.Policy
import org.netcheck.app.core.Prefs
import org.netcheck.app.core.RuleKind
import org.netcheck.app.scan.STORES

class PolicyImpl(private val context: Context) : Policy {
    private val store = Graph.store as StoreImpl
    private val networks = HashMap<Network, NetworkCapabilities>()

    @Volatile private var onWifi = false
    @Volatile private var rules = build(store.config.value, Graph.settings.state.value)

    init {
        // The default request leaves out VPNs, so this is the real network under ours.
        val request = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
        context.getSystemService(ConnectivityManager::class.java)
            .registerNetworkCallback(request, object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    networks[network] = caps
                    updateWifi()
                }

                override fun onLost(network: Network) {
                    networks.remove(network)
                    updateWifi()
                }
            })
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        // Connections that opened before the lists loaded passed without a country or bad server check.
        scope.launch {
            Graph.lists.sources.filter { all -> all.any { it.entries > 0 } }.collect { Graph.engine.rulesChanged() }
        }
        scope.launch {
            // The package index is an input because a reinstalled app gets a new uid.
            combine(store.config, Graph.settings.state, store.index) { config, prefs, _ -> build(config, prefs) }
                .collect {
                    if (it != rules) {
                        rules = it
                        Graph.engine.rulesChanged()
                    }
                }
        }
    }

    override fun decide(uid: Int, daddr: String, dport: Int, protocol: Int, host: String?): Decision =
        rules.decide(uid, daddr, dport, host, onWifi, Graph.lists, protocol)

    override fun isAppBlocked(uid: Int) = rules.isAppBlocked(uid, onWifi)

    override fun decideDownload(uid: Int, daddr: String, host: String?, program: Boolean) =
        rules.decideDownload(uid, daddr, host, program, store.installers.value)

    override fun isDomainBlocked(name: String, uid: Int): Boolean {
        val r = rules
        if (!r.blockingOn) return false
        if (matchServer(name, r.servers) != null) return true
        r.dnsAnswer(uidKey(uid), name)?.let { return !it }
        val list = if (r.blockMalware) blockableServer(Graph.lists, name) else null
        if (list != null) {
            store.badDomain(name, list, uid)
            return true
        }
        return r.blockTrackerDns && Graph.lists.tracker(name) != null
    }

    private fun updateWifi() {
        // Android keeps using mobile data while a Wi-Fi network has no internet.
        val before = onWifi
        onWifi = networks.values.any {
            (it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) &&
                it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        } || networks.values.none { it.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) }
        if (onWifi != before) Graph.engine.rulesChanged()
    }

    private fun answerUid(pkg: String) = if (pkg.isEmpty()) ANY_UID else uidOf(context, pkg)

    private fun build(config: Config, prefs: Prefs): Rules {
        val on = config.rules.filter { it.enabled }
        fun uids(test: (AppChoice) -> Boolean) =
            config.apps.filterValues(test).keys.mapNotNull { uidOf(context, it) }.toSet()
        val adsOnAll = prefs.adBlocking == AdBlocking.ALL
        return Rules(
            ownUid = context.applicationInfo.uid,
            blockingOn = prefs.blockingOn,
            blockMalware = prefs.blockMalware,
            blockTrackers = adsOnAll,
            blockUnencrypted = prefs.blockUnencrypted,
            blockedUids = config.blockedApps.mapNotNull { uidOf(context, it) }.toSet(),
            noWifiUids = uids { !it.wifi },
            noMobileUids = uids { !it.mobile },
            trackerExceptionUids = uids { it.blocksAds(prefs.adBlocking) != adsOnAll },
            countries = on.filter { it.kind == RuleKind.COUNTRY }.associate { it.value to it.label },
            servers = on.filter { it.kind == RuleKind.SERVER }.map { it.value }.toSet(),
            blockDownloads = prefs.blockDownloads,
            storeUids = STORES.mapNotNull { uidOf(context, it) }.toSet(),
            answers = config.rules.filter { it.kind == RuleKind.ALLOW }
                .groupBy({ answerUid(it.value.substringBefore('|')) }, { it.value.substringAfter('|') to it.enabled })
                .mapNotNull { (uid, servers) -> uid?.let { it to servers.toMap() } }.toMap(),
        )
    }
}
