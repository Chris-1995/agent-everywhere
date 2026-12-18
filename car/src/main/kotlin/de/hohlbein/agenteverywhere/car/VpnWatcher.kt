package de.hohlbein.agenteverywhere.car

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities

class VpnWatcher(
    context: Context,
    private val onChanged: (Boolean) -> Unit,
) {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            onChanged(connected)
        }

        override fun onLost(network: Network) {
            onChanged(connected)
        }

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            onChanged(connected)
        }
    }

    val connected: Boolean
        get() {
            val manager = connectivity ?: return false
            val network = manager.activeNetwork ?: return false
            val capabilities = manager.getNetworkCapabilities(network) ?: return false
            return capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        }

    fun start() {
        runCatching { connectivity?.registerDefaultNetworkCallback(callback) }
    }

    fun stop() {
        runCatching { connectivity?.unregisterNetworkCallback(callback) }
    }
}
