package com.steminist.rovercam.camera

import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.os.SystemClock
import android.util.Log
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import org.webrtc.CapturerObserver
import org.webrtc.JavaI420Buffer
import org.webrtc.VideoFrame
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Menyimpan JPEG terbaru dan membangunkan klien yang menunggu frame baru. */
class JpegChannel {
    private val lock = ReentrantLock()
    private val cond = lock.newCondition()
    private var frame: ByteArray? = null
    private var seq = 0L
    val clients = AtomicInteger(0)

    fun publish(b: ByteArray) = lock.withLock { frame = b; seq++; cond.signalAll() }
    fun latest(): ByteArray? = lock.withLock { frame }
    fun currentSeq(): Long = lock.withLock { seq }

    fun await(lastSeq: Long, timeoutMs: Long): Pair<Long, ByteArray>? = lock.withLock {
        if (seq == lastSeq) cond.await(timeoutMs, TimeUnit.MILLISECONDS)
        val f = frame
        if (seq != lastSeq && f != null) seq to f else null
    }
}

/**
 * Satu sumber kamera (CameraX ImageAnalysis) dibagi ke tiga jalur:
 *  - WebRTC (I420 -> encoder H264/VP8)
 *  - MJPEG lokal (JPEG resolusi penuh)
 *  - Bluetooth (JPEG setengah resolusi, fps rendah)
 * Encoding hanya dikerjakan jika ada penonton di jalur itu, jadi hemat baterai.
 */
class FrameHub : ImageAnalysis.Analyzer {
    val hi = JpegChannel()
    val lo = JpegChannel()

    @Volatile var targetFps = 15
    @Volatile var jpegQuality = 60
    @Volatile var btFps = 4
    @Volatile var btQuality = 40
    @Volatile var userRotation = 0
    /** Kualitas JPEG efektif, diturunkan otomatis bila pengiriman lokal lambat (mode adaptif). */
    @Volatile var qualityEff = -1

    fun reportSendTime(ms: Long) {
        val base = jpegQuality
        var q = if (qualityEff < 0) base else qualityEff
        val budget = 1000L / targetFps.coerceIn(1, 30)
        if (ms > budget) q -= 5 else if (ms < budget / 3) q += 1
        qualityEff = q.coerceIn(20, base)
    }

    @Volatile var frameW = 0; private set
    @Volatile var frameH = 0; private set
    @Volatile var cameraFps = 0f; private set
    /** Ukuran gambar tegak (setelah rotasi), dipakai untuk menggambar kotak deteksi di layar HP rover. */
    @Volatile var uprightW = 4; private set
    @Volatile var uprightH = 3; private set
    /** Low latency: JPEG lokal dikirim setengah resolusi dan kualitas lebih rendah. */
    @Volatile var lowLat = false
    /** Diisi RoverService saat deteksi objek ON. */
    @Volatile var detector: Detector? = null
    private var lastDet = 0L

    private val rtcLock = Any()
    private var rtcObserver: CapturerObserver? = null
    fun setRtc(o: CapturerObserver?) = synchronized(rtcLock) { rtcObserver = o }

    private var lastRtc = 0L
    private var lastHi = 0L
    private var lastLo = 0L
    private var fpsCount = 0
    private var fpsStart = 0L
    private var row = ByteArray(0)

    override fun analyze(image: ImageProxy) {
        try { process(image) } catch (t: Throwable) { Log.w(TAG, "frame error", t) } finally { image.close() }
    }

    private fun due(now: Long, last: Long, fps: Int): Boolean =
        now - last >= (1000L / fps.coerceIn(1, 30)) * 85 / 100

    private fun process(image: ImageProxy) {
        val now = SystemClock.elapsedRealtime()
        frameW = image.width; frameH = image.height
        fpsCount++
        if (now - fpsStart >= 1000) {
            cameraFps = fpsCount * 1000f / (now - fpsStart); fpsCount = 0; fpsStart = now
        }
        val rotation = (((image.imageInfo.rotationDegrees + userRotation) % 360) + 360) % 360

        synchronized(rtcLock) {
            val obs = rtcObserver
            if (obs != null && due(now, lastRtc, targetFps)) {
                lastRtc = now
                val vf = VideoFrame(toI420(image), rotation, System.nanoTime())
                obs.onFrameCaptured(vf)
                vf.release()
            }
        }

        if (rotation % 180 == 0) { uprightW = image.width; uprightH = image.height }
        else { uprightW = image.height; uprightH = image.width }

        val det = detector
        val needDet = det != null && det.ready && due(now, lastDet, 4)
        val needHi = hi.clients.get() > 0 && due(now, lastHi, targetFps)
        val needLo = lo.clients.get() > 0 && due(now, lastLo, btFps)
        if (!needHi && !needLo && !needDet) return

        val w = image.width and 1.inv()
        val h = image.height and 1.inv()
        val nv21 = toNv21(image, w, h)
        if (needDet && det != null) {
            lastDet = now
            var small = downscaleNv21(nv21, w, h)
            if (small.w > 480) small = downscaleNv21(small.data, small.w, small.h)
            val r = rotateNv21(small.data, small.w, small.h, rotation)
            det.submit(r.data, r.w, r.h)
        }
        if (needHi) {
            lastHi = now
            val q = if (qualityEff > 0) qualityEff else jpegQuality
            if (lowLat) {
                val sm = downscaleNv21(nv21, w, h)
                val r = rotateNv21(sm.data, sm.w, sm.h, rotation)
                hi.publish(compress(r.data, r.w, r.h, minOf(q, 50)))
            } else {
                val r = rotateNv21(nv21, w, h, rotation)
                hi.publish(compress(r.data, r.w, r.h, q))
            }
        }
        if (needLo) {
            lastLo = now
            val s = downscaleNv21(nv21, w, h)
            val r = rotateNv21(s.data, s.w, s.h, rotation)
            lo.publish(compress(r.data, r.w, r.h, btQuality))
        }
    }

    // ---------- konversi YUV ----------

    private fun rowArray(n: Int): ByteArray {
        if (row.size < n) row = ByteArray(n)
        return row
    }

    private fun toI420(image: ImageProxy): JavaI420Buffer {
        val w = image.width; val h = image.height
        val buf = JavaI420Buffer.allocate(w, h)
        val cw = (w + 1) / 2; val ch = (h + 1) / 2
        copyPlane(image.planes[0], w, h, buf.dataY, buf.strideY)
        copyPlane(image.planes[1], cw, ch, buf.dataU, buf.strideU)
        copyPlane(image.planes[2], cw, ch, buf.dataV, buf.strideV)
        return buf
    }

    private fun copyPlane(p: ImageProxy.PlaneProxy, w: Int, h: Int, dst: ByteBuffer, dstStride: Int) {
        val src = p.buffer
        val rs = p.rowStride; val ps = p.pixelStride
        val r = rowArray(w)
        for (y in 0 until h) {
            if (ps == 1) {
                src.position(y * rs); src.get(r, 0, w)
            } else {
                val base = y * rs
                for (x in 0 until w) r[x] = src.get(base + x * ps)
            }
            dst.position(y * dstStride); dst.put(r, 0, w)
        }
    }

    private fun toNv21(image: ImageProxy, w: Int, h: Int): ByteArray {
        val out = ByteArray(w * h * 3 / 2)
        val yp = image.planes[0]
        val yb = yp.buffer
        for (y in 0 until h) { yb.position(y * yp.rowStride); yb.get(out, y * w, w) }
        val u = image.planes[1]; val v = image.planes[2]
        val ub = u.buffer; val vb = v.buffer
        val rs = u.rowStride; val ps = u.pixelStride
        var idx = w * h
        for (y in 0 until h / 2) {
            val base = y * rs
            for (x in 0 until w / 2) {
                val off = base + x * ps
                out[idx++] = vb.get(off)
                out[idx++] = ub.get(off)
            }
        }
        return out
    }

    class Img(val data: ByteArray, val w: Int, val h: Int)

    private fun downscaleNv21(src: ByteArray, w: Int, h: Int): Img {
        val nw = (w / 2) and 1.inv(); val nh = (h / 2) and 1.inv()
        val out = ByteArray(nw * nh * 3 / 2)
        for (y in 0 until nh) for (x in 0 until nw) out[y * nw + x] = src[(2 * y) * w + 2 * x]
        val cw = w / 2; val ncw = nw / 2; val nch = nh / 2
        for (y in 0 until nch) for (x in 0 until ncw) {
            val s = w * h + ((2 * y) * cw + 2 * x) * 2
            val d = nw * nh + (y * ncw + x) * 2
            out[d] = src[s]; out[d + 1] = src[s + 1]
        }
        return Img(out, nw, nh)
    }

    /** Putar NV21 searah jarum jam. */
    private fun rotateNv21(src: ByteArray, w: Int, h: Int, deg: Int): Img {
        if (deg == 0) return Img(src, w, h)
        val out = ByteArray(src.size)
        val ySize = w * h
        val cw = w / 2; val ch = h / 2
        when (deg) {
            180 -> {
                for (i in 0 until ySize) out[i] = src[ySize - 1 - i]
                val n = cw * ch
                for (j in 0 until n) {
                    val s = ySize + (n - 1 - j) * 2; val d = ySize + j * 2
                    out[d] = src[s]; out[d + 1] = src[s + 1]
                }
                return Img(out, w, h)
            }
            90 -> {
                for (y in 0 until h) for (x in 0 until w) out[x * h + (h - 1 - y)] = src[y * w + x]
                for (y in 0 until ch) for (x in 0 until cw) {
                    val s = ySize + (y * cw + x) * 2
                    val d = ySize + (x * ch + (ch - 1 - y)) * 2
                    out[d] = src[s]; out[d + 1] = src[s + 1]
                }
                return Img(out, h, w)
            }
            270 -> {
                for (y in 0 until h) for (x in 0 until w) out[(w - 1 - x) * h + y] = src[y * w + x]
                for (y in 0 until ch) for (x in 0 until cw) {
                    val s = ySize + (y * cw + x) * 2
                    val d = ySize + ((cw - 1 - x) * ch + y) * 2
                    out[d] = src[s]; out[d + 1] = src[s + 1]
                }
                return Img(out, h, w)
            }
            else -> return Img(src, w, h)
        }
    }

    private fun compress(nv21: ByteArray, w: Int, h: Int, q: Int): ByteArray {
        val bos = ByteArrayOutputStream(w * h / 4)
        YuvImage(nv21, ImageFormat.NV21, w, h, null).compressToJpeg(Rect(0, 0, w, h), q, bos)
        return bos.toByteArray()
    }

    companion object { private const val TAG = "FrameHub" }
}
