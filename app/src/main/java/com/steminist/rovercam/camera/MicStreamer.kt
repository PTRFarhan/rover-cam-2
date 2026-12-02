package com.steminist.rovercam.camera

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import androidx.core.content.ContextCompat
import kotlin.concurrent.thread

/**
 * Mic HP rover untuk didengar live di mode lokal (endpoint /listen).
 * PCM 16 bit mono 16 kHz, potongan 100 ms. Mic hanya menyala saat ada pendengar dan Mic Live ON.
 */
class MicStreamer(private val ctx: Context, private val enabled: () -> Boolean) {
    val channel = JpegChannel()   // dipakai ulang sebagai antrean potongan audio
    @Volatile private var running = false

    fun hasPerm() = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    fun start() {
        if (running) return
        running = true
        thread(name = "mic-live", isDaemon = true) {
            var rec: AudioRecord? = null
            val chunk = ByteArray(3200)
            while (running) {
                if (channel.clients.get() > 0 && enabled() && hasPerm()) {
                    if (rec == null) {
                        try {
                            val min = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                            rec = AudioRecord(MediaRecorder.AudioSource.MIC, 16000, AudioFormat.CHANNEL_IN_MONO,
                                AudioFormat.ENCODING_PCM_16BIT, (min * 2).coerceAtLeast(6400))
                            rec!!.startRecording()
                        } catch (e: Exception) { Log.w("MicStreamer", "start", e); rec = null; Thread.sleep(1000); continue }
                    }
                    var off = 0
                    while (off < chunk.size && running) {
                        val n = rec!!.read(chunk, off, chunk.size - off)
                        if (n <= 0) break
                        off += n
                    }
                    if (off > 0) channel.publish(chunk.copyOf(off))
                } else {
                    rec?.let { try { it.stop(); it.release() } catch (_: Exception) {} }
                    rec = null
                    Thread.sleep(200)
                }
            }
            rec?.let { try { it.stop(); it.release() } catch (_: Exception) {} }
        }
    }

    fun stop() { running = false }
}
