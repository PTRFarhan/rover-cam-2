package com.steminist.rovercam.common

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.ConcurrentHashMap

/**
 * Memantau WiFi / seluler. Bisa "menahan" data seluler tetap hidup walau WiFi tersambung,
 * sehingga WebRTC punya jalur cadangan 4G (auto switching).
 */
class NetMonitor(ctx: Context, private val onChange: () -> Unit) {
    private val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val nets = ConcurrentHashMap<Network, NetworkCapabilities>()
    private var registered = false
    private var cellCb: ConnectivityManager.NetworkCallback? = null

    private val cb = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            nets[network] = caps; onChange()
        }
        override fun onLost(network: Network) {
            nets.remove(network); onChange()
        }
    }

    fun start() {
        if (registered) return
        val req = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            .build()
        try { cm.registerNetworkCallback(req, cb); registered = true } catch (e: Exception) { Log.w(TAG, "register", e) }
    }

    fun keepCellular(on: Boolean) {
        if (on && cellCb == null) {
            val c = object : ConnectivityManager.NetworkCallback() {}
            try {
                cm.requestNetwork(
                    NetworkRequest.Builder()
                        .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        .build(), c
                )
                cellCb = c
            } catch (e: Exception) { Log.w(TAG, "requestNetwork", e) }
        } else if (!on) {
            cellCb?.let { try { cm.unregisterNetworkCallback(it) } catch (_: Exception) {} }
            cellCb = null
        }
    }

    fun hasInternet(): Boolean = nets.values.any { it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) }
    fun hasWifi(): Boolean = nets.values.any { it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) }

    fun summary(): String {
        val parts = nets.values.map { c ->
            val t = when {
                c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "WiFi"
                c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Seluler"
                c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
                else -> "Lain"
            }
            t + if (c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) "(internet)" else "(lokal)"
        }.distinct().sorted()
        return if (parts.isEmpty()) "tanpa jaringan" else parts.joinToString("+")
    }

    fun stop() {
        if (registered) try { cm.unregisterNetworkCallback(cb) } catch (_: Exception) {}
        registered = false
        keepCellular(false)
    }

    companion object {
        private const val TAG = "NetMonitor"
        private val LOCAL_IF = Regex("^(wlan|ap|swlan|softap|eth|rndis|bt-pan|usb).*")

        /** IP lokal yang bisa dijangkau viewer: WiFi, hotspot HP, USB/Bluetooth tethering. */
        fun localIps(): List<String> = try {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback && LOCAL_IF.matches(it.name) }
                .sortedBy { if (it.name.startsWith("wlan")) 0 else 1 }
                .flatMap { ni ->
                    ni.inetAddresses.toList().filterIsInstance<Inet4Address>()
                        .mapNotNull { it.hostAddress }
                }
        } catch (e: Exception) { emptyList() }
    }
}
