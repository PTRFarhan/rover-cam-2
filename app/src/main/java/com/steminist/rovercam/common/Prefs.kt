package com.steminist.rovercam.common

import android.content.Context
import com.steminist.rovercam.BuildConfig

/** Semua pengaturan aplikasi disimpan di SharedPreferences. */
class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("rovercam", Context.MODE_PRIVATE)

    private fun s(k: String, d: String): String = sp.getString(k, d) ?: d
    private fun i(k: String, d: Int): Int = sp.getInt(k, d)
    private fun b(k: String, d: Boolean): Boolean = sp.getBoolean(k, d)
    private fun put(k: String, v: Any) {
        val e = sp.edit()
        when (v) {
            is String -> e.putString(k, v)
            is Int -> e.putInt(k, v)
            is Boolean -> e.putBoolean(k, v)
        }
        e.apply()
    }

    /** Binding phrase: harus sama di kamera dan viewer. ID ruangan = hash dari phrase ini. */
    var bindPhrase: String
        get() = s("bind", BuildConfig.DEFAULT_BIND).trim()
        set(v) = put("bind", v.trim())
    val roverId: String get() = Bind.id(bindPhrase)

    var adaptive: Boolean get() = b("adaptive", true); set(v) = put("adaptive", v)
    var bgMode: Boolean get() = b("bgMode", false); set(v) = put("bgMode", v)

    // fitur HP rover
    var det: Boolean get() = b("det", false); set(v) = put("det", v)              // deteksi objek di HP rover
    var recDet: Boolean get() = b("recDet", true); set(v) = put("recDet", v)       // kotak deteksi ikut di foto/video
    var recHud: Boolean get() = b("recHud", true); set(v) = put("recHud", v)       // kompas + GPS ikut di foto/video
    var recMic: Boolean get() = b("recMic", true); set(v) = put("recMic", v)       // suara direkam di video
    var micLive: Boolean get() = b("micLive", false); set(v) = put("micLive", v)   // suara rover dikirim live ke viewer
    var lowLat: Boolean get() = b("lowLat", false); set(v) = put("lowLat", v)      // low latency: resolusi stream diturunkan
    var recQuality: String get() = s("recQ", "HD"); set(v) = put("recQ", v)       // SD / HD / FHD / UHD untuk rekaman
    var lensId: String get() = s("lensId", ""); set(v) = put("lensId", v)         // kosong = kamera belakang bawaan
    var rotLock: Boolean get() = b("rotLock", false); set(v) = put("rotLock", v)  // kunci rotasi layar HP rover
    var firebaseConfig: String get() = s("firebase", ""); set(v) = put("firebase", v)
    var turnUrl: String get() = s("turnUrl", ""); set(v) = put("turnUrl", v.trim())
    var turnUser: String get() = s("turnUser", ""); set(v) = put("turnUser", v.trim())
    var turnPass: String get() = s("turnPass", ""); set(v) = put("turnPass", v)

    var resolution: String get() = s("res", "640x480"); set(v) = put("res", v.trim())
    var fps: Int get() = i("fps", 15).coerceIn(1, 30); set(v) = put("fps", v)
    var bitrateKbps: Int get() = i("bitrate", 800).coerceIn(100, 8000); set(v) = put("bitrate", v)
    var jpegQuality: Int get() = i("quality", 60).coerceIn(10, 95); set(v) = put("quality", v)
    var btFps: Int get() = i("btFps", 4).coerceIn(1, 8); set(v) = put("btFps", v)
    var rotation: Int get() = i("rotation", 0); set(v) = put("rotation", v)
    var httpPort: Int get() = i("port", 8080).coerceIn(1024, 65535); set(v) = put("port", v)

    // Mode kamera: auto = semua jalur aktif. Manual = pilih jalur sendiri.
    var camAuto: Boolean get() = b("camAuto", true); set(v) = put("camAuto", v)
    var enLocal: Boolean get() = b("enLocal", true); set(v) = put("enLocal", v)
    var enOnline: Boolean get() = b("enOnline", true); set(v) = put("enOnline", v)
    var enBt: Boolean get() = b("enBt", false); set(v) = put("enBt", v)
    /** Jalur internet untuk WebRTC: AUTO / WIFI / CELL */
    var onlineNet: String get() = s("onlineNet", NET_AUTO); set(v) = put("onlineNet", v)

    // Viewer
    var viewerMode: String get() = s("viewerMode", "AUTO"); set(v) = put("viewerMode", v)
    var manualHost: String get() = s("manualHost", ""); set(v) = put("manualHost", v.trim())
    var btDevice: String get() = s("btDevice", ""); set(v) = put("btDevice", v)
    var btName: String get() = s("btName", ""); set(v) = put("btName", v)

    fun resolutionSize(): Pair<Int, Int> {
        val p = resolution.lowercase().split("x")
        val w = p.getOrNull(0)?.trim()?.toIntOrNull() ?: 640
        val h = p.getOrNull(1)?.trim()?.toIntOrNull() ?: 480
        return w.coerceIn(160, 1920) to h.coerceIn(120, 1080)
    }

    fun turnUrlEff() = turnUrl.ifBlank { BuildConfig.TURN_URL }
    fun turnUserEff() = if (turnUrl.isBlank()) BuildConfig.TURN_USER else turnUser
    fun turnPassEff() = if (turnUrl.isBlank()) BuildConfig.TURN_PASS else turnPass

    companion object {
        const val NET_AUTO = "AUTO"
        const val NET_WIFI = "WIFI"
        const val NET_CELL = "CELL"
    }
}
