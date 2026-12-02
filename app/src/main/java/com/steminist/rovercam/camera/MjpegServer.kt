package com.steminist.rovercam.camera

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * Server HTTP mode LOKAL. Semua endpoint data wajib membawa ?k=ID (hasil binding phrase).
 *   /                 web viewer
 *   /stream?k=        MJPEG
 *   /snapshot.jpg?k=  satu foto
 *   /status?k=        cek binding (200 cocok, 403 tidak cocok)
 *   /telemetry?k=     JSON GPS, kompas, baterai, suhu, status rekam
 *   /cmd?k=&j=        perintah JSON (flash, rekam, foto, dll)
 *   POST /talk?k=     PCM 16 bit mono 16 kHz dari viewer
 *   /listen?k=        suara mic HP rover live (PCM 16 bit mono 16 kHz)
 */
class MjpegServer(
    private val ctx: Context,
    val port: Int,
    private val hub: FrameHub,
    private val core: RoverCore,
    private val configJs: () -> String,
    private val adaptive: () -> Boolean,
    private val mic: MicStreamer? = null,
    private val micLive: () -> Boolean = { false }
) {
    @Volatile private var running = false
    private var server: ServerSocket? = null
    private val sockets: MutableSet<Socket> = Collections.newSetFromMap(ConcurrentHashMap())
    @Volatile var lastError: String? = null; private set
    val viewers: Int get() = hub.hi.clients.get()

    fun start() {
        running = true
        thread(name = "mjpeg-accept", isDaemon = true) {
            try {
                val ss = ServerSocket()
                ss.reuseAddress = true
                ss.bind(InetSocketAddress(port))
                server = ss
                lastError = null
                while (running) {
                    val s = ss.accept()
                    sockets.add(s)
                    thread(isDaemon = true) { handle(s) }
                }
            } catch (e: IOException) {
                if (running) { lastError = e.message; Log.w(TAG, "server", e) }
            }
        }
    }

    fun stop() {
        running = false
        try { server?.close() } catch (_: IOException) {}
        sockets.forEach { try { it.close() } catch (_: IOException) {} }
        sockets.clear()
    }

    private fun handle(s: Socket) {
        try {
            s.use {
                s.tcpNoDelay = true
                s.soTimeout = 8000
                val input = BufferedInputStream(s.getInputStream())
                val req = readLine(input) ?: return
                var contentLength = 0
                while (true) {
                    val l = readLine(input) ?: break
                    if (l.isEmpty()) break
                    if (l.startsWith("Content-Length:", true)) contentLength = l.substringAfter(":").trim().toIntOrNull() ?: 0
                }
                val parts = req.split(" ")
                val method = parts.getOrNull(0) ?: "GET"
                val uri = Uri.parse("http://x" + (parts.getOrNull(1) ?: "/"))
                val path = uri.path ?: "/"
                val out = BufferedOutputStream(s.getOutputStream(), 64 * 1024)
                if (method == "OPTIONS") { respond(out, 204, "text/plain", ByteArray(0)); return }
                // halaman web boleh dibuka tanpa kunci, viewer akan meminta binding phrase
                when (path) {
                    "/", "/index.html" -> { asset(out, "index.html", "text/html; charset=utf-8"); return }
                    "/config.js" -> { respond(out, 200, "application/javascript; charset=utf-8", configJs().toByteArray()); return }
                }
                if (!path.startsWith("/stream") && !path.startsWith("/snapshot") && !path.startsWith("/status") &&
                    !path.startsWith("/telemetry") && !path.startsWith("/cmd") && !path.startsWith("/talk") &&
                    !path.startsWith("/listen")) {
                    val name = path.trimStart('/')
                    if (name.contains("..")) { respond(out, 404, "text/plain", "not found".toByteArray()); return }
                    asset(out, name, mime(name)); return
                }
                if (uri.getQueryParameter("k") != core.roverId || core.roverId.isEmpty()) {
                    respond(out, 403, "application/json", """{"error":"binding phrase tidak cocok"}""".toByteArray()); return
                }
                when (path) {
                    "/status" -> respond(out, 200, "application/json", """{"ok":true,"id":"${core.roverId}"}""".toByteArray())
                    "/telemetry" -> respond(out, 200, "application/json", core.telemetry().toString().toByteArray())
                    "/cmd" -> {
                        val j = try { JSONObject(uri.getQueryParameter("j") ?: "{}") } catch (e: Exception) { JSONObject() }
                        val r = core.command(j) ?: JSONObject().put("ok", true)
                        respond(out, 200, "application/json", r.toString().toByteArray())
                    }
                    "/talk" -> {
                        val buf = ByteArray(contentLength.coerceIn(0, 256 * 1024))
                        var off = 0
                        while (off < buf.size) { val n = input.read(buf, off, buf.size - off); if (n < 0) break; off += n }
                        core.talk(buf, off)
                        respond(out, 200, "application/json", "{}".toByteArray())
                    }
                    "/listen" -> listen(s, out)
                    "/snapshot.jpg" -> snapshot(out)
                    "/stream" -> stream(s, out)
                    else -> respond(out, 404, "text/plain", "not found".toByteArray())
                }
            }
        } catch (_: IOException) {
        } finally { sockets.remove(s) }
    }

    private fun stream(s: Socket, out: OutputStream) {
        hub.hi.clients.incrementAndGet()
        try {
            out.write(("HTTP/1.1 200 OK\r\n" +
                "Content-Type: multipart/x-mixed-replace; boundary=frame\r\n" +
                "Cache-Control: no-cache, no-store, must-revalidate\r\nPragma: no-cache\r\n" +
                "Access-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n").toByteArray())
            out.flush()
            s.soTimeout = 0
            var last = hub.hi.currentSeq()
            while (running && !s.isClosed) {
                val f = hub.hi.await(last, 2000) ?: continue
                last = f.first
                val jpg = f.second
                val t0 = SystemClock.elapsedRealtime()
                out.write("--frame\r\nContent-Type: image/jpeg\r\nContent-Length: ${jpg.size}\r\n\r\n".toByteArray())
                out.write(jpg)
                out.write("\r\n".toByteArray())
                out.flush()
                if (adaptive()) hub.reportSendTime(SystemClock.elapsedRealtime() - t0)
            }
        } finally { hub.hi.clients.decrementAndGet() }
    }

    private fun listen(s: Socket, out: OutputStream) {
        val m = mic
        if (m == null || !micLive() || !m.hasPerm()) {
            respond(out, 409, "application/json", """{"error":"Mic live di HP rover mati atau belum diizinkan"}""".toByteArray()); return
        }
        m.channel.clients.incrementAndGet()
        try {
            out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nCache-Control: no-store\r\n" +
                "Access-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n").toByteArray())
            out.flush()
            s.soTimeout = 0
            var last = m.channel.currentSeq()
            while (running && !s.isClosed && micLive()) {
                val f = m.channel.await(last, 1000) ?: continue
                last = f.first
                out.write(f.second); out.flush()
            }
        } finally { m.channel.clients.decrementAndGet() }
    }

    private fun snapshot(out: OutputStream) {
        hub.hi.clients.incrementAndGet()
        try {
            val f = hub.hi.await(hub.hi.currentSeq(), 2000)?.second ?: hub.hi.latest()
            if (f == null) respond(out, 503, "text/plain", "kamera belum siap".toByteArray())
            else respond(out, 200, "image/jpeg", f)
        } finally { hub.hi.clients.decrementAndGet() }
    }

    private fun mime(n: String) = when {
        n.endsWith(".js") -> "application/javascript; charset=utf-8"
        n.endsWith(".css") -> "text/css; charset=utf-8"
        n.endsWith(".png") -> "image/png"
        n.endsWith(".html") -> "text/html; charset=utf-8"
        else -> "application/octet-stream"
    }

    private fun asset(out: OutputStream, name: String, type: String) {
        val b = try { ctx.assets.open(name).use { it.readBytes() } } catch (e: IOException) { null }
        if (b == null) respond(out, 404, "text/plain", "asset $name tidak ada".toByteArray())
        else respond(out, 200, type, b)
    }

    private fun respond(out: OutputStream, code: Int, type: String, body: ByteArray) {
        val status = when (code) { 200 -> "OK"; 204 -> "No Content"; 403 -> "Forbidden"; 404 -> "Not Found"; 409 -> "Conflict"; else -> "Service Unavailable" }
        out.write(("HTTP/1.1 $code $status\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\n" +
            "Cache-Control: no-store\r\nAccess-Control-Allow-Origin: *\r\n" +
            "Access-Control-Allow-Methods: GET, POST, OPTIONS\r\nAccess-Control-Allow-Headers: *\r\n" +
            "Access-Control-Allow-Private-Network: true\r\nConnection: close\r\n\r\n").toByteArray())
        out.write(body)
        out.flush()
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val c = input.read()
            if (c == -1) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) break
            if (c != '\r'.code) sb.append(c.toChar())
            if (sb.length > 8192) throw IOException("baris terlalu panjang")
        }
        return sb.toString()
    }

    companion object { private const val TAG = "MjpegServer" }
}
