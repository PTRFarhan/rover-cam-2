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
import kotlin.math.cos
import kotlin.math.floor

/**
 * Menggambar kotak deteksi dan HUD (kompas gaya PUBG + data GPS) ke Canvas.
 * Dipakai untuk video (OverlayEffect), foto, dan layar HP rover.
 */
object Overlay {

    /** full = area gambar penuh (koordinat tegak), deteksi dinormalisasi terhadap area ini. */
    @Synchronized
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
    @Synchronized
    fun drawHud(c: Canvas, vis: RectF, t: JSONObject?, s: Float, trail: Collection<DoubleArray> = emptyList(), home: DoubleArray? = null) {
        drawCompass(c, vis, t, s)
        drawGpsBox(c, vis, t, s, home)
        drawRadar(c, vis, t, s, trail, home)
        // waktu di kanan atas
        val now = SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.US).format(Date())
        text.textSize = 18f * s; text.typeface = Typeface.MONOSPACE; text.textAlign = Paint.Align.RIGHT
        text.color = Color.WHITE
        c.drawText(now, vis.right - 14f * s, vis.top + 30f * s, text)
        c.drawText("RoverCam", vis.right - 14f * s, vis.top + 54f * s, text)
        text.textAlign = Paint.Align.LEFT
    }

    // ---- paint dipakai ulang supaya ringan (tidak membuat objek baru tiap frame) ----
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { setShadowLayer(3f, 0f, 0f, Color.BLACK) }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    private fun panel(c: Canvas, r: RectF, s: Float) {
        fill.style = Paint.Style.FILL; fill.color = Color.argb(140, 0, 0, 0)
        c.drawRoundRect(r, 8f * s, 8f * s, fill)
        line.color = Color.argb(150, 255, 255, 255); line.strokeWidth = 2f * s
        c.drawRoundRect(r, 8f * s, 8f * s, line)
    }

    private fun drawCompass(c: Canvas, vis: RectF, t: JSONObject?, s: Float) {
        val hdg = if (t != null && t.has("hdg")) t.optDouble("hdg") else return
        val cw = vis.width() * 0.5f
        val cx = vis.centerX()
        val top = vis.top + 14f * s
        val span = 150.0
        val ppd = cw / span
        text.textAlign = Paint.Align.CENTER
        line.color = Color.WHITE
        var a = floor(hdg - span / 2).toInt()
        while (a <= hdg + span / 2) {
            val dd = ((a % 360) + 360) % 360
            if (dd % 5 == 0) {
                val x = (cx + (a - hdg) * ppd).toFloat()
                val alpha = (255 * (1 - abs(a - hdg) / (span / 2)).coerceIn(0.15, 1.0)).toInt()
                val big = dd % 15 == 0
                line.color = Color.argb(alpha, 255, 255, 255)
                line.strokeWidth = (if (big) 2.5f else 1.5f) * s
                c.drawLine(x, top, x, top + (if (big) 12f else 7f) * s, line)
                if (dd % 45 == 0) {
                    text.textSize = 22f * s; text.typeface = Typeface.DEFAULT_BOLD
                    text.color = if (dd == 0) Color.argb(alpha, 255, 213, 79) else Color.argb(alpha, 255, 255, 255)
                    c.drawText(CARD[dd] ?: "", x, top + 36f * s, text)
                } else if (big) {
                    text.textSize = 15f * s; text.typeface = Typeface.DEFAULT
                    text.color = Color.argb(alpha, 255, 255, 255)
                    c.drawText(dd.toString(), x, top + 32f * s, text)
                }
            }
            a++
        }
        text.color = Color.WHITE
        fill.style = Paint.Style.FILL; fill.color = Color.WHITE
        path.reset()
        path.moveTo(cx, top + 48f * s); path.lineTo(cx - 8f * s, top + 58f * s); path.lineTo(cx + 8f * s, top + 58f * s); path.close()
        c.drawPath(path, fill)
        text.textSize = 22f * s; text.typeface = Typeface.MONOSPACE
        val hs = String.format(Locale.US, "%03d", Math.round(hdg).toInt() % 360)
        val hw = text.measureText(hs) + 16f * s
        line.color = Color.WHITE; line.strokeWidth = 2f * s
        c.drawRect(cx - hw / 2, top + 62f * s, cx + hw / 2, top + 92f * s, line)
        c.drawText(hs, cx, top + 85f * s, text)
        text.textAlign = Paint.Align.LEFT
    }

    /** Kotak data GPS di kiri bawah, gaya panel HUD web. */
    private fun drawGpsBox(c: Canvas, vis: RectF, t: JSONObject?, s: Float, home: DoubleArray?) {
        val lines = mutableListOf<String>()
        if (t != null && t.has("lat")) {
            val lat = t.optDouble("lat"); val lon = t.optDouble("lon")
            lines += String.format(Locale.US, "GPS  %d sat  +-%.0f m", t.optInt("sats"), t.optDouble("acc"))
            lines += String.format(Locale.US, "%.6f, %.6f", lat, lon)
            lines += if (t.has("altRel")) String.format(Locale.US, "Alt %+.1f m", t.optDouble("altRel")) else "Alt -"
            lines += String.format(Locale.US, "Kecepatan %.1f km/j", t.optDouble("spd") * 3.6)
            if (home != null) {
                val r = FloatArray(1)
                android.location.Location.distanceBetween(home[0], home[1], lat, lon, r)
                lines += if (r[0] < 1000) String.format(Locale.US, "Home %.0f m", r[0]) else String.format(Locale.US, "Home %.2f km", r[0] / 1000)
            }
        } else lines += "GPS: menunggu sinyal"
        text.textSize = 18f * s; text.typeface = Typeface.MONOSPACE; text.color = Color.WHITE
        val lh = 24f * s
        val w = lines.maxOf { text.measureText(it) } + 24f * s
        val h = lines.size * lh + 16f * s
        val box = RectF(vis.left + 14f * s, vis.bottom - 14f * s - h, vis.left + 14f * s + w, vis.bottom - 14f * s)
        panel(c, box, s)
        var y = box.top + 8f * s + lh - 6f * s
        for (l in lines) { c.drawText(l, box.left + 12f * s, y, text); y += lh }
    }

    /** Radar mini gaya minimap PUBG di kanan bawah: utara di atas, jejak rute, titik Home, panah arah. */
    private fun drawRadar(c: Canvas, vis: RectF, t: JSONObject?, s: Float, trail: Collection<DoubleArray>, home: DoubleArray?) {
        if (t == null || !t.has("lat")) return
        val size = 210f * s
        val box = RectF(vis.right - 14f * s - size, vis.bottom - 14f * s - size, vis.right - 14f * s, vis.bottom - 14f * s)
        fill.style = Paint.Style.FILL; fill.color = Color.argb(150, 28, 38, 32)
        c.drawRoundRect(box, 8f * s, 8f * s, fill)
        // grid
        line.color = Color.argb(50, 255, 255, 255); line.strokeWidth = 1f * s
        for (i in 1..3) {
            val gx = box.left + box.width() * i / 4; val gy = box.top + box.height() * i / 4
            c.drawLine(gx, box.top, gx, box.bottom, line); c.drawLine(box.left, gy, box.right, gy, line)
        }
        val lat0 = t.optDouble("lat"); val lon0 = t.optDouble("lon")
        val kx = 111320.0 * cos(Math.toRadians(lat0)); val ky = 110540.0
        var maxD = 25.0
        trail.forEach { p -> maxD = maxOf(maxD, abs((p[1] - lon0) * kx), abs((p[0] - lat0) * ky)) }
        home?.let { maxD = maxOf(maxD, abs((it[1] - lon0) * kx), abs((it[0] - lat0) * ky)) }
        val radius = niceRadius(maxD * 1.15)
        val half = size / 2 - 10f * s
        fun px(lon: Double) = (box.centerX() + (lon - lon0) * kx / radius * half).toFloat()
        fun py(lat: Double) = (box.centerY() - (lat - lat0) * ky / radius * half).toFloat()
        c.save()
        c.clipRect(box)
        if (trail.size > 1) {
            path.reset()
            var first = true
            for (p in trail) { if (first) path.moveTo(px(p[1]), py(p[0])) else path.lineTo(px(p[1]), py(p[0])); first = false }
            line.color = Color.rgb(255, 213, 79); line.strokeWidth = 3f * s
            c.drawPath(path, line)
        }
        home?.let {
            fill.color = Color.rgb(255, 213, 79); c.drawCircle(px(it[1]), py(it[0]), 6f * s, fill)
            line.color = Color.BLACK; line.strokeWidth = 2f * s; c.drawCircle(px(it[1]), py(it[0]), 6f * s, line)
        }
        c.restore()
        // panah rover di tengah, berputar mengikuti arah kompas
        val hdg = if (t.has("hdg")) t.optDouble("hdg").toFloat() else 0f
        c.save()
        c.rotate(hdg, box.centerX(), box.centerY())
        path.reset()
        path.moveTo(box.centerX(), box.centerY() - 13f * s)
        path.lineTo(box.centerX() + 9f * s, box.centerY() + 11f * s)
        path.lineTo(box.centerX(), box.centerY() + 6f * s)
        path.lineTo(box.centerX() - 9f * s, box.centerY() + 11f * s)
        path.close()
        fill.color = Color.rgb(255, 213, 79); c.drawPath(path, fill)
        line.color = Color.BLACK; line.strokeWidth = 1.5f * s; c.drawPath(path, line)
        c.restore()
        // bingkai, penanda utara, skala
        line.color = Color.argb(150, 255, 255, 255); line.strokeWidth = 2f * s
        c.drawRoundRect(box, 8f * s, 8f * s, line)
        text.textSize = 15f * s; text.typeface = Typeface.DEFAULT_BOLD; text.color = Color.rgb(255, 213, 79)
        text.textAlign = Paint.Align.CENTER
        c.drawText("U", box.centerX(), box.top + 18f * s, text)
        text.typeface = Typeface.MONOSPACE; text.color = Color.WHITE; text.textSize = 13f * s
        c.drawText(if (radius < 1000) "r ${radius.toInt()} m" else String.format(Locale.US, "r %.1f km", radius / 1000), box.centerX(), box.bottom - 8f * s, text)
        text.textAlign = Paint.Align.LEFT
    }

    private fun niceRadius(m: Double): Double {
        val steps = doubleArrayOf(25.0, 50.0, 100.0, 200.0, 500.0, 1000.0, 2000.0, 5000.0, 10000.0, 20000.0)
        return steps.firstOrNull { it >= m } ?: m
    }

    private val CARD = mapOf(0 to "U", 45 to "TL", 90 to "T", 135 to "TG", 180 to "S", 225 to "BD", 270 to "B", 315 to "BL")
}
