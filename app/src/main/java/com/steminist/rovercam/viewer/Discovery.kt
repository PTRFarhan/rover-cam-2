package com.steminist.rovercam.viewer

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import com.steminist.rovercam.common.Proto
import java.util.concurrent.ConcurrentHashMap

/** Cari HP rover di jaringan lokal lewat mDNS/NSD. Hasil: ID binding -> "ip:port". */
class LocalDiscovery(ctx: Context) {
    private val nsd = ctx.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val wifi = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private var lock: WifiManager.MulticastLock? = null
    private var active = false
    val found = ConcurrentHashMap<String, String>()

    private val discL = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(type: String) {}
        override fun onDiscoveryStopped(type: String) {}
        override fun onStartDiscoveryFailed(type: String, code: Int) {}
        override fun onStopDiscoveryFailed(type: String, code: Int) {}
        override fun onServiceLost(info: NsdServiceInfo) {}
        override fun onServiceFound(info: NsdServiceInfo) {
            if (!info.serviceName.startsWith(Proto.NSD_PREFIX)) return
            val id = info.serviceName.removePrefix(Proto.NSD_PREFIX).substringBefore(" ").take(16)
            @Suppress("DEPRECATION")
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(i: NsdServiceInfo, code: Int) {}
                override fun onServiceResolved(i: NsdServiceInfo) {
                    @Suppress("DEPRECATION")
                    val h = i.host?.hostAddress ?: return
                    found[id] = "$h:${i.port}"
                }
            })
        }
    }

    fun start() {
        try {
            lock = wifi.createMulticastLock("rovercam").apply { setReferenceCounted(false); acquire() }
            nsd.discoverServices(Proto.NSD_TYPE, NsdManager.PROTOCOL_DNS_SD, discL)
            active = true
        } catch (_: Exception) {}
    }

    fun stop() {
        if (active) try { nsd.stopServiceDiscovery(discL) } catch (_: Exception) {}
        active = false
        try { lock?.release() } catch (_: Exception) {}
    }
}
