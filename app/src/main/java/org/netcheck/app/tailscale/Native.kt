package org.netcheck.app.tailscale

/** The Go code in the tailscale folder. The first use loads about 20 MB, so only [Tailscale] calls it. */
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
}
