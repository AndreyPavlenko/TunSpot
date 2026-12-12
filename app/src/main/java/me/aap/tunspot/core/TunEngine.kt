package me.aap.tunspot.core

import android.util.Log

/** JNI wrapper of the native engine. Native methods are thread-safe, but must not be called unless [isLoaded]. */
object TunEngine {
    val isLoaded: Boolean = runCatching { System.loadLibrary("tunspot") }
        .onFailure { Log.e("TunSpot", "Failed to load the native library", it) }
        .isSuccess

    fun interface ErrorCallback {
        /** Called on the engine thread or inside [nativeStart]. Must not call [nativeStop] or [nativeStart]. */
        fun onError(errCode: Int, message: String)
    }

    /**
     * @property rxBytes read from the TUN, i.e. uploaded by the hotspot clients.
     * @property txBytes written to the TUN, i.e. downloaded by the hotspot clients.
     */
    data class Stats(
        val rxBytes: Long = 0,
        val txBytes: Long = 0,
        val tcpSessions: Int = 0,
        val udpSessions: Int = 0,
        val icmpSessions: Int = 0,
    )

    fun getStats(): Stats {
        if (!isLoaded) return Stats()
        val (rx, tx, tcp, udp, icmp) = nativeGetStats()
        return Stats(rx, tx, tcp.toInt(), udp.toInt(), icmp.toInt())
    }

    /** Takes ownership of [tunFd], even on failure. */
    external fun nativeStart(tunFd: Int, mtu: Int, searchDomain: String, callback: ErrorCallback?): Boolean

    /** Blocks until the engine thread exits. */
    external fun nativeStop()

    external fun nativeUpdateConfig(searchDomain: String)

    /** @return `[rxBytes, txBytes, tcpSessions, udpSessions, icmpSessions]` */
    external fun nativeGetStats(): LongArray
}
