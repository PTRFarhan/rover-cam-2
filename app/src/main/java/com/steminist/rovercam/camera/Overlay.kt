package com.steminist.rovercam.camera

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor

/**
 * Menggambar kotak deteksi dan HUD (kompas gaya PUBG + data GPS) ke Canvas.
 * Dipakai untuk video (OverlayEffect), foto, dan layar HP rover.
 */
object Overlay {

    /** full = area gambar penuh (koordinat tegak), deteksi dinormalisasi terhadap area ini. */
    fun drawDetections(c: Canvas, full: RectF, dets: List<Det>, s: Float) {
        if (dets.isEmpty()) return
        val box = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f * s }
        val bg = Paint(Paint.ANTI_ALIAS_FLAG)
        val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK; textSize = 20f * s; typeface = Typeface.DEFAULT_BOLD
        }
        for (d in dets) {
            val col = if (d.isPerson) Color.rgb(255, 59, 59) else Color.rgb(255, 213, 79)
            val r = RectF(full.left + d.x * full.width(), full.top + d.y * full.height(),
                full.left + (d.x + d.w) * full.width(), full.top + (d.y + d.h) * full.height())
            box.color = col
            c.drawRect(r, box)
            val label = "${d.label} ${Math.round(d.score * 100)}%"
            val tw = txt.measureText(label) + 10f * s
            val th = 26f * s
            bg.color = col
            val ty = if (r.top - th < full.top) r.top else r.top - th
            c.drawRect(r.left, ty, r.left + tw, ty + th, bg)
            c.drawText(label, r.left + 5f * s, ty + th - 7f * s, txt)
        }
    }

    /** vis = area yang benar benar terlihat di hasil (koordinat tegak). */
    fun drawHud(c: Canvas, vis: RectF, t: JSONObject?, s: Float) {
        val white = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; setShadowLayer(3f * s, 0f, 0f, Color.BLACK)
        }
        // ---- kompas di atas tengah ----
        val hdg = if (t != null && t.has("hdg")) t.optDouble("hdg") else Double.NaN
        val cw = vis.width() * 0.5f
        val cx = vis.centerX()
        val top = vis.top + 14f * s
        val span = 150.0
        val ppd = cw / span
        if (!hdg.isNaN()) {
            white.textAlign = Paint.Align.CENTER
            var a = floor(hdg - span / 2).toInt()
            while (a <= hdg + span / 2) {
                val dd = ((a % 360) + 360) % 360
                if (dd % 5 == 0) {
                    val x = (cx + (a - hdg) * ppd).toFloat()
                    val fade = 1 - abs(a - hdg) / (span / 2)
                    white.alpha = (255 * fade.coerceIn(0.15, 1.0)).toInt()
                    val big = dd % 15 == 0
                    white.strokeWidth = (if (big) 2.5f else 1.5f) * s
                    c.drawLine(x, top, x, top + (if (big) 12f else 7f) * s, white)
                    if (dd % 45 == 0) {
                        white.textSize = 22f * s; white.typeface = Typeface.DEFAULT_BOLD
                        white.color = if (dd == 0) Color.rgb(255, 213, 79) else Color.WHITE
                        white.alpha = (255 * fade.coerceIn(0.15, 1.0)).toInt()
                        c.drawText(CARD[dd] ?: "", x, top + 36f * s, white)
                        white.color = Color.WHITE
                    } else if (big) {
                        white.textSize = 15f * s; white.typeface = Typeface.DEFAULT
                        c.drawText(dd.toString(), x, top + 32f * s, white)
                    }
                }
                a++
            }
            white.alpha = 255
            // segitiga tengah dan kotak angka arah
            val tri = Path().apply {
                moveTo(cx, top + 48f * s); lineTo(cx - 8f * s, top + 58f * s); lineTo(cx + 8f * s, top + 58f * s); close()
            }
            white.style = Paint.Style.FILL
            c.drawPath(tri, white)
            white.textSize = 22f * s; white.typeface = Typeface.MONOSPACE
            val hs = String.format(Locale.US, "%03d", Math.round(hdg).toInt() % 360)
            val hw = white.measureText(hs) + 16f * s
            white.style = Paint.Style.STROKE; white.strokeWidth = 2f * s
            c.drawRect(cx - hw / 2, top + 62f * s, cx + hw / 2, top + 92f * s, white)
            white.style = Paint.Style.FILL
            c.drawText(hs, cx, top + 85f * s, white)
        }

        // ---- data GPS di kiri bawah ----
        white.textAlign = Paint.Align.LEFT
        white.textSize = 20f * s; white.typeface = Typeface.MONOSPACE
        val lines = mutableListOf<String>()
        if (t != null && t.has("lat")) {
            lines += String.format(Locale.US, "%.6f, %.6f", t.optDouble("lat"), t.optDouble("lon"))
            lines += String.format(Locale.US, "Alt %.0f m  Akurasi +-%.0f m  %d sat",
                t.optDouble("alt"), t.optDouble("acc"), t.optInt("sats"))
            lines += String.format(Locale.US, "Kecepatan %.1f km/j", t.optDouble("spd") * 3.6)
        } else lines += "GPS: menunggu sinyal"
        var y = vis.bottom - 16f * s - (lines.size - 1) * 26f * s
        for (l in lines) { c.drawText(l, vis.left + 16f * s, y, white); y += 26f * s }

        // ---- waktu di kanan bawah ----
        white.textAlign = Paint.Align.RIGHT
        val now = SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.US).format(Date())
        c.drawText(now, vis.right - 16f * s, vis.bottom - 42f * s, white)
        c.drawText("RoverCam", vis.right - 16f * s, vis.bottom - 16f * s, white)
    }

    private val CARD = mapOf(0 to "U", 45 to "TL", 90 to "T", 135 to "TG", 180 to "S", 225 to "BD", 270 to "B", 315 to "BL")
}
