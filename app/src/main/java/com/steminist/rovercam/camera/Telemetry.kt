package com.steminist.rovercam.camera

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.PowerManager
import androidx.core.content.ContextCompat
import org.json.JSONObject
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Data dari HP rover sendiri (bukan dari FC): GPS, arah kompas kamera, baterai, suhu.
 */
class Telemetry(private val ctx: Context) : SensorEventListener, LocationListener {
    private val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager

    @Volatile var loc: Location? = null; private set
    @Volatile var heading = 0.0; private set
    @Volatile var hasHeading = false; private set
    @Volatile var sats = 0; private set
    @Volatile var satsUsed = 0; private set
    private var declination = 0f
    private var sx = 0.0
    private var sy = 1.0
    private val rot = FloatArray(9)
    private var gnssCb: Any? = null

    // altitude relatif: 0 m saat aplikasi dinyalakan (atau saat di-reset)
    @Volatile private var alt0: Double? = null
    fun zeroAlt() { alt0 = loc?.takeIf { it.hasAltitude() }?.altitude }

    // jejak untuk radar mini di HUD foto/video
    val trail = java.util.concurrent.ConcurrentLinkedDeque<DoubleArray>()
    @Volatile var home: DoubleArray? = null; private set

    // pesan singkat untuk viewer, misalnya "Foto tersimpan"
    @Volatile private var msgId = 0
    @Volatile private var msgText = ""
    fun message(text: String) { msgText = text; msgId++ }

    @SuppressLint("MissingPermission")
    fun start() {
        val rv = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            ?: sm.getDefaultSensor(Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR)
        if (rv != null) sm.registerListener(this, rv, SensorManager.SENSOR_DELAY_UI)
        if (hasLocPerm()) {
            try {
                if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER))
                    lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this, Looper.getMainLooper())
                if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER))
                    lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 3000L, 0f, this, Looper.getMainLooper())
                if (Build.VERSION.SDK_INT >= 24) {
                    val cb = object : GnssStatus.Callback() {
                        override fun onSatelliteStatusChanged(status: GnssStatus) {
                            sats = status.satelliteCount
                            var u = 0
                            for (i in 0 until status.satelliteCount) if (status.usedInFix(i)) u++
                            satsUsed = u
                        }
                    }
                    lm.registerGnssStatusCallback(cb, android.os.Handler(Looper.getMainLooper()))
                    gnssCb = cb
                }
            } catch (_: Exception) {}
        }
    }

    fun stop() {
        sm.unregisterListener(this)
        try { lm.removeUpdates(this) } catch (_: Exception) {}
        if (Build.VERSION.SDK_INT >= 24) (gnssCb as? GnssStatus.Callback)?.let { lm.unregisterGnssStatusCallback(it) }
    }

    fun hasLocPerm() = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED

    override fun onLocationChanged(l: Location) {
        val cur = loc
        // GPS lebih diutamakan; lokasi network hanya dipakai bila GPS tidak baru
        if (cur != null && l.provider == LocationManager.NETWORK_PROVIDER &&
            cur.provider == LocationManager.GPS_PROVIDER && l.time - cur.time < 10_000) return
        loc = l
        if (alt0 == null && l.hasAltitude() && l.provider == LocationManager.GPS_PROVIDER) alt0 = l.altitude
        if (home == null && l.accuracy < 30) home = doubleArrayOf(l.latitude, l.longitude)
        val last = trail.peekLast()
        val moved = if (last == null) Float.MAX_VALUE else {
            val r = FloatArray(1); Location.distanceBetween(last[0], last[1], l.latitude, l.longitude, r); r[0]
        }
        if (moved > 1.5f) { trail.addLast(doubleArrayOf(l.latitude, l.longitude)); while (trail.size > 400) trail.pollFirst() }
        declination = GeomagneticField(l.latitude.toFloat(), l.longitude.toFloat(), l.altitude.toFloat(), l.time).declination
    }
    @Deprecated("deprecated di API 29")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) {}

    override fun onSensorChanged(e: SensorEvent) {
        SensorManager.getRotationMatrixFromVector(rot, e.values)
        // arah kamera belakang = sumbu -Z perangkat; kolom ketiga matriks = sumbu Z di koordinat dunia (X timur, Y utara)
        val east = -rot[2].toDouble()
        val north = -rot[5].toDouble()
        if (east * east + north * north < 0.01) return // HP menghadap lurus ke atas/bawah
        val a = Math.toRadians(Math.toDegrees(atan2(east, north)) + declination)
        // low pass melingkar agar jarum kompas halus
        sx = sx * 0.8 + sin(a) * 0.2
        sy = sy * 0.8 + cos(a) * 0.2
        heading = (Math.toDegrees(atan2(sx, sy)) + 360) % 360
        hasHeading = true
    }
    override fun onAccuracyChanged(s: Sensor?, accuracy: Int) {}

    fun json(extra: Map<String, Any?>): JSONObject {
        val o = JSONObject()
        o.put("type", "tel")
        o.put("t", System.currentTimeMillis())
        loc?.let { l ->
            o.put("lat", l.latitude); o.put("lon", l.longitude)
            o.put("acc", l.accuracy.toDouble()); o.put("alt", l.altitude)
            alt0?.let { a0 -> o.put("altRel", Math.round((l.altitude - a0) * 10) / 10.0) }
            o.put("spd", l.speed.toDouble())
            if (l.hasBearing()) o.put("brg", l.bearing.toDouble())
            o.put("gpsAge", (System.currentTimeMillis() - l.time) / 1000)
            o.put("prov", l.provider)
        }
        if (hasHeading) o.put("hdg", Math.round(heading * 10) / 10.0)
        o.put("sats", satsUsed); o.put("satsView", sats)
        val bi = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        if (bi != null) {
            val lvl = bi.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val sc = bi.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            if (lvl >= 0) o.put("bat", lvl * 100 / sc.coerceAtLeast(1))
            o.put("temp", bi.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0)
            val st = bi.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            o.put("chg", st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL)
        }
        if (Build.VERSION.SDK_INT >= 29) o.put("thermal", pm.currentThermalStatus)
        if (msgId > 0) { o.put("msgId", msgId); o.put("msg", msgText) }
        extra.forEach { (k, v) -> o.put(k, v) }
        return o
    }
}
