package org.netcheck.app.ui

/** Screen routes. Arguments go after the slash, URL-encoded. */
object Route {
    const val STATUS = "status"
    const val CONNECTIONS = "connections"
    const val APPS = "apps"
    const val COUNTRIES = "countries"
    const val ALERTS = "alerts"
    const val RISKY = "risky"
    const val SCAN = "scan"
    const val CALLS = "calls"
    const val CALL_RULES = "callrules"
    const val BLOCKING = "blocking"
    const val ADS = "ads"
    const val BLOCKED = "blocked"
    const val ENGINE = "engine"
    const val SETTINGS = "settings"
    const val LISTS = "lists"
    const val VPN = "vpn"
    const val VPN_SERVICE = "vpnservice" // vpnservice/{id}
    const val TAILSCALE = "tailscale"
    const val HOTSPOT = "hotspot"
    const val CONNECTION = "connection" // connection/{id}
    const val WATCH = "watch" // watch/{pkg} for one app
    const val APP = "app" // app/{pkg}
}
