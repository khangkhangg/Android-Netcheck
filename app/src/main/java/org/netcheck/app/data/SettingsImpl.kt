package org.netcheck.app.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import org.netcheck.app.core.AdBlocking
import org.netcheck.app.core.Prefs
import org.netcheck.app.core.Settings
import org.netcheck.app.core.Theme

/** Not part of a backup, because they describe this phone or its Tailscale sign-in. */
private val OF_THIS_PHONE = setOf("watching", "watchSummary", "onboarded", "tailscale", "tailnet", "appLock", "engineSince")

class SettingsImpl(context: Context) : Settings {
    private val file = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    override val state = MutableStateFlow(read(file))

    @Synchronized
    override fun update(change: (Prefs) -> Prefs) {
        val new = change(state.value)
        file.edit { write(new) }
        state.value = new
    }

    @Synchronized
    internal fun backup(): JSONObject {
        file.edit(commit = true) { write(state.value) }
        val json = JSONObject()
        file.all.filterKeys { it !in OF_THIS_PHONE }.forEach { (key, value) ->
            json.put(key, if (value is Set<*>) JSONArray(value) else value)
        }
        return json
    }

    /** Takes only known settings of the right type. [hasVpn] tells whether that VPN setup exists. */
    @Synchronized
    internal fun restore(json: JSONObject, hasVpn: (String) -> Boolean) {
        file.edit(commit = true) { write(state.value) }
        file.edit(commit = true) {
            // Missing while the user has no choice, so the loop would not find it.
            putString("homeCountry", json.opt("homeCountry") as? String)
            file.all.filterKeys { it !in OF_THIS_PHONE && it != "homeCountry" }.forEach { (key, old) ->
                val new = json.opt(key)
                when {
                    old is Boolean && new is Boolean -> putBoolean(key, new)
                    old is Int && new is Number -> putInt(key, new.toInt())
                    old is String && new is String -> putString(key, new)
                    old is Set<*> && new is JSONArray -> putStringSet(key, (0 until new.length()).map(new::getString).toSet())
                }
            }
        }
        val saved = read(file)
        val vpn = saved.vpn.takeIf { it.isNotEmpty() && hasVpn(it) }.orEmpty()
        state.value = saved.copy(
            vpn = vpn, tailscale = saved.tailscale && vpn.isEmpty(), keepDays = saved.keepDays.coerceIn(1, 30),
        )
        file.edit { write(state.value) }
    }

    private fun read(f: SharedPreferences): Prefs {
        val d = Prefs()
        fun set(key: String) = f.getStringSet(key, null)?.toSet() ?: emptySet()
        return Prefs(
            blockingOn = f.getBoolean("blockingOn", d.blockingOn),
            blockMalware = f.getBoolean("blockMalware", d.blockMalware),
            // Up to version 0.6 ads were allowed by default and saved as "OFF", so that "OFF" was no choice.
            adBlocking = AdBlocking.entries.find { it.name == f.getString("ads", null) }
                ?: AdBlocking.entries.find { it.name == f.getString("adBlocking", null) && it != AdBlocking.OFF }
                ?: d.adBlocking,
            blockNewApps = f.getBoolean("blockNewApps", d.blockNewApps),
            holdSideloaded = f.getBoolean("holdSideloaded", d.holdSideloaded),
            blockDownloads = f.getBoolean("blockDownloads", d.blockDownloads),
            watching = f.getBoolean("watching", d.watching),
            watchNewApps = f.getBoolean("watchNewApps", d.watchNewApps),
            watchSummary = f.getLong("watchSummary", d.watchSummary),
            blockUnencrypted = f.getBoolean("blockUnencrypted", d.blockUnencrypted),
            startOnBoot = f.getBoolean("startOnBoot", d.startOnBoot),
            keepDays = f.getInt("keepDays", d.keepDays),
            watchOnly = set("watchOnly"),
            theme = Theme.entries.find { it.name == f.getString("theme", null) } ?: d.theme,
            notifyHighRisk = f.getBoolean("notifyHighRisk", d.notifyHighRisk),
            notifyCountries = f.getBoolean("notifyCountries", d.notifyCountries),
            notifyNewApps = f.getBoolean("notifyNewApps", d.notifyNewApps),
            updateOnWifiOnly = f.getBoolean("updateOnWifiOnly", d.updateOnWifiOnly),
            callBlocking = f.getBoolean("callBlocking", d.callBlocking),
            blockSpamCalls = f.getBoolean("blockSpamCalls", d.blockSpamCalls),
            blockForeignCalls = f.getBoolean("blockForeignCalls", d.blockForeignCalls),
            homeCountry = f.getString("homeCountry", null),
            silenceInstead = f.getBoolean("silenceInstead", d.silenceInstead),
            notSpam = set("notSpam"),
            onboarded = f.getBoolean("onboarded", d.onboarded),
            tailscale = f.getBoolean("tailscale", d.tailscale),
            tailnet = f.getString("tailnet", null) ?: d.tailnet,
            vpn = f.getString("vpn", null) ?: d.vpn,
            smartEngine = f.getBoolean("smartEngine", d.smartEngine),
            engineSince = f.getLong("engineSince", d.engineSince),
            hotspot = f.getBoolean("hotspot", d.hotspot),
            appLock = f.getBoolean("appLock", d.appLock),
        )
    }

    private fun SharedPreferences.Editor.write(p: Prefs) {
        putBoolean("blockingOn", p.blockingOn)
        putBoolean("blockMalware", p.blockMalware)
        putString("ads", p.adBlocking.name)
        putBoolean("blockNewApps", p.blockNewApps)
        putBoolean("holdSideloaded", p.holdSideloaded)
        putBoolean("blockDownloads", p.blockDownloads)
        putBoolean("watching", p.watching)
        putBoolean("watchNewApps", p.watchNewApps)
        putLong("watchSummary", p.watchSummary)
        putBoolean("blockUnencrypted", p.blockUnencrypted)
        putBoolean("startOnBoot", p.startOnBoot)
        putInt("keepDays", p.keepDays)
        putStringSet("watchOnly", p.watchOnly)
        putString("theme", p.theme.name)
        putBoolean("notifyHighRisk", p.notifyHighRisk)
        putBoolean("notifyCountries", p.notifyCountries)
        putBoolean("notifyNewApps", p.notifyNewApps)
        putBoolean("updateOnWifiOnly", p.updateOnWifiOnly)
        putBoolean("callBlocking", p.callBlocking)
        putBoolean("blockSpamCalls", p.blockSpamCalls)
        putBoolean("blockForeignCalls", p.blockForeignCalls)
        putString("homeCountry", p.homeCountry)
        putBoolean("silenceInstead", p.silenceInstead)
        putStringSet("notSpam", p.notSpam)
        putBoolean("onboarded", p.onboarded)
        putBoolean("tailscale", p.tailscale)
        putString("tailnet", p.tailnet)
        putString("vpn", p.vpn)
        putBoolean("smartEngine", p.smartEngine)
        putLong("engineSince", p.engineSince)
        putBoolean("hotspot", p.hotspot)
        putBoolean("appLock", p.appLock)
    }
}
