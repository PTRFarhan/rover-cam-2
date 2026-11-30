package com.steminist.rovercam.camera

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.steminist.rovercam.common.Proto
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStreamReader
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * Mode BLUETOOTH (RFCOMM).
 * Viewer -> rover: baris JSON. Baris pertama wajib {"c":"hello","k":"ID"} (binding).
 * Rover -> viewer: 'R''C' + int32 + JPEG, atau 'R''T' + int32 + JSON telemetri.
 */
@SuppressLint("MissingPermission")
class BtCamServer(private val ctx: Context, private val hub: FrameHub, private val core: RoverCore) {
    @Volatile private var running = false
    private var server: BluetoothServerSocket? = null
    private val sockets: MutableSet<BluetoothSocket> = Collections.newSetFromMap(ConcurrentHashMap())
    @Volatile var state = "mati"; private set
    val viewers: Int get() = hub.lo.clients.get()

    fun start(): Boolean {
        val adapter = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        if (adapter == null) { state = "tidak ada Bluetooth"; return false }
        if (!adapter.isEnabled) { state = "Bluetooth mati"; return false }
        running = true
        thread(name = "bt-accept", isDaemon = true) {
            try {
                val ss = adapter.listenUsingInsecureRfcommWithServiceRecord("RoverCam", Proto.BT_UUID)
                server = ss
                state = "menunggu (${adapter.name ?: "HP ini"})"
                while (running) {
                    val s = ss.accept()
                    sockets.add(s)
                    thread(isDaemon = true) { serve(s) }
                }
            } catch (e: IOException) {
                if (running) { state = "error: ${e.message}"; Log.w(TAG, "accept", e) }
            } catch (e: SecurityException) {
                state = "izin Bluetooth ditolak"
            }
        }
        return true
    }

    private fun serve(s: BluetoothSocket) {
        try {
            val reader = BufferedReader(InputStreamReader(s.inputStream))
            val hello = try { JSONObject(reader.readLine() ?: "") } catch (e: Exception) { JSONObject() }
            if (hello.optString("c") != "hello" || hello.optString("k") != core.roverId || core.roverId.isEmpty()) {
                state = "viewer ditolak: binding phrase beda"
                s.close(); return
            }
            val out = DataOutputStream(BufferedOutputStream(s.outputStream, 16 * 1024))
            val lock = Any()
            fun send(type: Char, data: ByteArray) = synchronized(lock) {
                out.writeByte('R'.code); out.writeByte(type.code)
                out.writeInt(data.size); out.write(data); out.flush()
            }
            // baca perintah dari viewer
            thread(isDaemon = true) {
                try {
                    while (running) {
                        val line = reader.readLine() ?: break
                        val j = try { JSONObject(line) } catch (e: Exception) { continue }
                        core.command(j)?.let { r -> send('T', r.toString().toByteArray()) }
                    }
                } catch (_: Exception) {}
                try { s.close() } catch (_: IOException) {}
            }
            hub.lo.clients.incrementAndGet()
            try {
                var last = hub.lo.currentSeq()
                var lastTel = 0L
                while (running && s.isConnected) {
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastTel > 1000) { lastTel = now; send('T', core.telemetry().toString().toByteArray()) }
                    val f = hub.lo.await(last, 1000) ?: continue
                    last = f.first
                    send('C', f.second)
                }
            } finally { hub.lo.clients.decrementAndGet() }
        } catch (_: IOException) {
        } finally {
            sockets.remove(s)
            try { s.close() } catch (_: IOException) {}
        }
    }

    fun stop() {
        running = false
        try { server?.close() } catch (_: IOException) {}
        sockets.forEach { try { it.close() } catch (_: IOException) {} }
        sockets.clear()
        state = "mati"
    }

    companion object { private const val TAG = "BtCamServer" }
}
