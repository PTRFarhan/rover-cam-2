package com.steminist.rovercam.camera

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.SystemClock

/** Memutar suara dari viewer (PCM 16 bit mono 16 kHz) ke speaker HP rover. Dipakai mode lokal. */
class TalkPlayer(ctx: Context) {
    private val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var track: AudioTrack? = null
    @Volatile var lastAudio = 0L; private set

    val active: Boolean get() = SystemClock.elapsedRealtime() - lastAudio < 1500

    @Synchronized
    fun play(pcm: ByteArray, len: Int) {
        if (len <= 0) return
        val t = track ?: create().also { track = it }
        lastAudio = SystemClock.elapsedRealtime()
        t.write(pcm, 0, len - (len % 2))
    }

    private fun create(): AudioTrack {
        val rate = 16000
        val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        @Suppress("DEPRECATION")
        am.isSpeakerphoneOn = true
        val t = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder()
                .setSampleRate(rate)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes((min * 4).coerceAtLeast(rate))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        t.play()
        return t
    }

    @Synchronized
    fun release() {
        try { track?.stop(); track?.release() } catch (_: Exception) {}
        track = null
    }
}
