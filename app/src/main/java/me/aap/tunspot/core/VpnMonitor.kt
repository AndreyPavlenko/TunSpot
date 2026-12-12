package me.aap.tunspot.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper

data class VpnState(
    val active: Boolean = false,
    val mtu: Int = MIN_MTU,
    val searchDomain: String = "",
    val dnsServers: List<String> = emptyList(),
)

private const val MIN_MTU = 1280
private const val MAX_MTU = 1500
private val DOMAIN_SEPARATOR = Regex("[\\s,]+")

/**
 * Tracks VPN networks that apply to this app: the system does not report a VPN the app is excluded from.
 *
 * Must be used on the main thread, the callbacks are called there too.
 */
class VpnMonitor(
    context: Context,
    private val onVpnStateChanged: (VpnState) -> Unit,
    private val onVpnLost: () -> Unit = {},
) {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val networks = LinkedHashMap<Network, VpnState>() // The last one is the most recently connected.
    private var state = VpnState()

    private val callback = object : ConnectivityManager.NetworkCallback() {
        // Always follows onAvailable().
        override fun onLinkPropertiesChanged(network: Network, link: LinkProperties) {
            networks[network] = link.toVpnState()
            update()
        }

        override fun onLost(network: Network) {
            networks.remove(network) ?: return
            update()
            if (networks.isEmpty()) onVpnLost()
        }
    }

    /** The current state is available right after the return and is not reported to the callbacks. */
    fun start() {
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        connectivity.registerNetworkCallback(request, callback, Handler(Looper.getMainLooper()))
        // After the registration, otherwise the loss of this network could be missed.
        connectivity.activeVpn()?.let { (network, vpn) ->
            networks[network] = vpn
            state = vpn
        }
    }

    fun stop() {
        connectivity.unregisterNetworkCallback(callback)
        networks.clear()
        state = VpnState()
    }

    fun currentState(): VpnState = state

    private fun update() {
        val new = networks.values.lastOrNull() ?: VpnState()
        if (new == state) return
        state = new
        onVpnStateChanged(new)
    }

    companion object {
        /** Asks the system, so needs no running monitor and may be called on any thread. */
        fun query(context: Context): VpnState =
            context.getSystemService(ConnectivityManager::class.java).activeVpn()?.second ?: VpnState()

        private fun ConnectivityManager.activeVpn(): Pair<Network, VpnState>? {
            val network = activeNetwork ?: return null
            if (getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) != true) return null
            return getLinkProperties(network)?.let { network to it.toVpnState() }
        }

        private fun LinkProperties.toVpnState() = VpnState(
            active = true,
            mtu = mtu.coerceIn(MIN_MTU, MAX_MTU), // 0 if unknown.
            searchDomain = domains?.split(DOMAIN_SEPARATOR)?.firstOrNull { it.isNotEmpty() }.orEmpty(),
            dnsServers = dnsServers.mapNotNull { it.hostAddress },
        )
    }
}
