package org.netcheck.app.tailscale

/** The Go code in the tailscale folder. The first use loads about 20 MB, so only [Tailscale] and [org.netcheck.app.vpn.Vpn] call it. */
internal object Native {
    init {
        System.loadLibrary("nettail")
    }

    external fun start(dir: String, hostname: String): ByteArray
    external fun stop()

    /** Waits for a change. Null after [stop]. */
    external fun next(): ByteArray?
    external fun login()
    external fun logout(): Boolean
    external fun network(interfaces: String, defaultName: String)

    external fun tunnelStart(config: String): ByteArray
    external fun tunnelStop()
    /** New server addresses after a network change. */
    external fun tunnelUpdate(settings: String)
    /** Unix seconds of the server's last answer, or 0. */
    external fun tunnelAnswered(): Long

    /** Relays to another VPN library. Each read or write on [fd] is one IP packet. Takes over [fd]. */
    external fun pipeStart(fd: Int, config: String): ByteArray
    external fun pipeStop()

    /** A new WireGuard private key, then its public key, 32 bytes each. */
    external fun newKeys(): ByteArray?
}
