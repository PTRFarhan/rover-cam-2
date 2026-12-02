package com.steminist.rovercam.camera

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.os.SystemClock
import android.util.Log
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

/** Satu hasil deteksi. Koordinat dinormalisasi 0..1 terhadap gambar tegak (upright). */
data class Det(val label: String, val score: Float, val x: Float, val y: Float, val w: Float, val h: Float) {
    val isPerson: Boolean get() = label == "orang"
}

/**
 * Deteksi objek di HP rover memakai MediaPipe (EfficientDet-Lite0, 80 kelas COCO termasuk orang).
 * Berjalan di thread sendiri sekitar 4 kali per detik pada gambar kecil, jadi tidak mengganggu stream.
 */
class Detector(private val ctx: Context) {
    private val exec = Executors.newSingleThreadExecutor()
    private var od: ObjectDetector? = null
    @Volatile private var busy = false
    @Volatile var error: String? = null; private set
    @Volatile var results: List<Det> = emptyList(); private set
    @Volatile private var resultsAt = 0L

    fun start() {
        exec.execute {
            if (od != null) return@execute
            try {
                val opts = ObjectDetector.ObjectDetectorOptions.builder()
                    .setBaseOptions(BaseOptions.builder().setModelAssetPath(MODEL).build())
                    .setRunningMode(RunningMode.IMAGE)
                    .setScoreThreshold(0.45f)
                    .setMaxResults(10)
                    .build()
                od = ObjectDetector.createFromOptions(ctx, opts)
                error = null
            } catch (e: Throwable) {
                error = "model deteksi tidak tersedia: ${e.message}"
                Log.w(TAG, "init", e)
            }
        }
    }

    fun stop() {
        exec.execute {
            try { od?.close() } catch (_: Throwable) {}
            od = null
            results = emptyList()
        }
    }

    val ready: Boolean get() = od != null

    /** Dipanggil FrameHub dengan NV21 kecil yang sudah tegak. Frame dibuang jika detektor masih sibuk. */
    fun submit(nv21: ByteArray, w: Int, h: Int) {
        if (busy || od == null) return
        busy = true
        exec.execute {
            try {
                val bos = ByteArrayOutputStream()
                YuvImage(nv21, ImageFormat.NV21, w, h, null).compressToJpeg(Rect(0, 0, w, h), 80, bos)
                val bytes = bos.toByteArray()
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@execute
                val r = od?.detect(BitmapImageBuilder(bmp).build()) ?: return@execute
                results = r.detections().mapNotNull { d ->
                    val c = d.categories().firstOrNull() ?: return@mapNotNull null
                    val b = d.boundingBox()
                    Det(label(c.categoryName()), c.score(), b.left / w, b.top / h, b.width() / w, b.height() / h)
                }
                resultsAt = SystemClock.elapsedRealtime()
                bmp.recycle()
            } catch (e: Throwable) {
                Log.w(TAG, "detect", e)
            } finally { busy = false }
        }
    }

    /** Hasil yang masih baru (kurang dari 1,5 detik). */
    fun fresh(): List<Det> = if (SystemClock.elapsedRealtime() - resultsAt < 1500) results else emptyList()

    fun json(): JSONArray {
        val a = JSONArray()
        fresh().forEach { d ->
            a.put(JSONObject().put("l", d.label).put("s", Math.round(d.score * 100))
                .put("x", r3(d.x)).put("y", r3(d.y)).put("w", r3(d.w)).put("h", r3(d.h)))
        }
        return a
    }

    private fun r3(v: Float) = Math.round(v * 1000) / 1000.0

    fun release() { stop(); exec.shutdown() }

    companion object {
        private const val TAG = "Detector"
        const val MODEL = "efficientdet_lite0.tflite"
        private val ID = mapOf(
            "person" to "orang", "car" to "mobil", "motorcycle" to "motor", "bicycle" to "sepeda", "truck" to "truk",
            "bus" to "bus", "dog" to "anjing", "cat" to "kucing", "bird" to "burung", "bottle" to "botol",
            "chair" to "kursi", "cow" to "sapi", "cell phone" to "HP", "backpack" to "tas", "umbrella" to "payung",
            "potted plant" to "tanaman", "bench" to "bangku", "traffic light" to "lampu lalin", "stop sign" to "rambu stop"
        )
        fun label(en: String) = ID[en] ?: en
    }
}
