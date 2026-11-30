package com.steminist.rovercam.camera

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import com.steminist.rovercam.common.Proto

/** Mengumumkan kamera lewat mDNS agar viewer di WiFi yang sama bisa menemukan IP otomatis. */
class NsdAdvertiser(ctx: Context) {
    private val nsd = ctx.getSystemService(Context.NSD_SERVICE) as NsdManager
    private var listener: NsdManager.RegistrationListener? = null

    fun register(roverId: String, port: Int) {
        unregister()
        val info = NsdServiceInfo().apply {
            serviceName = Proto.NSD_PREFIX + roverId
            serviceType = Proto.NSD_TYPE
            setPort(port)
        }
        val l = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: NsdServiceInfo) {}
            override fun onRegistrationFailed(i: NsdServiceInfo, code: Int) {}
            override fun onServiceUnregistered(i: NsdServiceInfo) {}
            override fun onUnregistrationFailed(i: NsdServiceInfo, code: Int) {}
        }
        try { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, l); listener = l } catch (_: Exception) {}
    }

    fun unregister() {
        listener?.let { try { nsd.unregisterService(it) } catch (_: Exception) {} }
        listener = null
    }
}
