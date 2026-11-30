package com.steminist.rovercam.camera

import org.json.JSONObject

/** Antarmuka yang dipakai semua jalur (lokal, online, Bluetooth) untuk telemetri dan perintah. */
interface RoverCore {
    /** ID hasil binding phrase. Viewer wajib mengirim ID yang sama. */
    val roverId: String
    fun telemetry(): JSONObject
    /** Jalankan perintah dari viewer. Balasan opsional (misalnya pong). */
    fun command(cmd: JSONObject): JSONObject?
    fun talk(pcm: ByteArray, len: Int)
}
