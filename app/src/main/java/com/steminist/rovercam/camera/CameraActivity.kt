package com.steminist.rovercam.camera

import android.Manifest
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.steminist.rovercam.R
import com.steminist.rovercam.common.Prefs
import org.json.JSONObject

/** Layar HP rover: preview, status, dan tombol. Kamera sendiri berjalan di RoverService. */
class CameraActivity : AppCompatActivity() {
    private lateinit var prefs: Prefs
    private var svc: RoverService? = null
    private val main = Handler(Looper.getMainLooper())
    private var previewOn = true
    private var dim = false
    private var ready = false

    private lateinit var previewView: PreviewView
    private lateinit var tvStatus: TextView
    private lateinit var swAuto: Switch
    private lateinit var cbLocal: CheckBox
    private lateinit var cbOnline: CheckBox
    private lateinit var cbBt: CheckBox
    private lateinit var spNet: Spinner
    private lateinit var btnBg: Button
    private lateinit var detView: DetectionView
    private val netValues = listOf(Prefs.NET_AUTO, Prefs.NET_WIFI, Prefs.NET_CELL)

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, b: IBinder?) {
            svc = (b as RoverService.LocalBinder).service
            if (previewOn) svc?.setPreview(previewView.surfaceProvider)
        }
        override fun onServiceDisconnected(name: ComponentName?) { svc = null }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_camera)
        prefs = Prefs(this)
        previewView = findViewById(R.id.preview)
        tvStatus = findViewById(R.id.tvStatus)
        swAuto = findViewById(R.id.swAuto)
        cbLocal = findViewById(R.id.cbLocal)
        cbOnline = findViewById(R.id.cbOnline)
        cbBt = findViewById(R.id.cbBt)
        spNet = findViewById(R.id.spNet)
        btnBg = findViewById(R.id.btnBg)
        detView = findViewById(R.id.detView)
        previewView.scaleType = PreviewView.ScaleType.FIT_CENTER
        findViewById<Button>(R.id.btnFeat).setOnClickListener { showFeatures() }
        val btnRot = findViewById<Button>(R.id.btnRot)
        fun applyRot() {
            requestedOrientation = if (prefs.rotLock) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LOCKED
                else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
            btnRot.text = if (prefs.rotLock) "Rotasi: KUNCI" else "Rotasi: AUTO"
        }
        applyRot()
        btnRot.setOnClickListener { prefs.rotLock = !prefs.rotLock; applyRot() }
        spNet.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item,
            listOf("Online: Auto", "Online: WiFi saja", "Online: 4G saja"))
        loadControls()
        val onChange = { _: Any -> if (ready) { saveControls(); svc?.applyConfig() } }
        swAuto.setOnCheckedChangeListener { _, _ -> onChange(0) }
        cbLocal.setOnCheckedChangeListener { _, _ -> onChange(0) }
        cbOnline.setOnCheckedChangeListener { _, _ -> onChange(0) }
        cbBt.setOnCheckedChangeListener { _, _ -> onChange(0) }
        spNet.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) = onChange(0)
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        findViewById<Button>(R.id.btnPreview).setOnClickListener { b ->
            previewOn = !previewOn
            (b as Button).text = if (previewOn) "Preview: ON" else "Preview: OFF"
            svc?.setPreview(if (previewOn) previewView.surfaceProvider else null)
        }
        findViewById<Button>(R.id.btnDim).setOnClickListener {
            dim = !dim
            val lp = window.attributes
            lp.screenBrightness = if (dim) 0.02f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            window.attributes = lp
        }
        findViewById<Button>(R.id.btnBind).setOnClickListener { askBinding(false) }
        btnBg.setOnClickListener {
            prefs.bgMode = !prefs.bgMode
            svc?.applyBg()
            if (prefs.bgMode) askBatteryExemption()
        }
        findViewById<Button>(R.id.btnStop).setOnClickListener {
            stopService(Intent(this, RoverService::class.java)); finish()
        }

        val need = mutableListOf(Manifest.permission.CAMERA, Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 31) need += Manifest.permission.BLUETOOTH_CONNECT
        if (Build.VERSION.SDK_INT >= 33) need += Manifest.permission.POST_NOTIFICATIONS
        if (Build.VERSION.SDK_INT <= 28) need += Manifest.permission.WRITE_EXTERNAL_STORAGE
        val missing = need.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) afterPermissions() else requestPermissions(missing.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) afterPermissions()
        else { Toast.makeText(this, "Izin kamera diperlukan", Toast.LENGTH_LONG).show(); finish() }
    }

    private fun afterPermissions() {
        if (prefs.bindPhrase.isBlank()) askBinding(true) else startRover()
    }

    private fun startRover() {
        if (ready) return
        ready = true
        ContextCompat.startForegroundService(this, Intent(this, RoverService::class.java))
        bindService(Intent(this, RoverService::class.java), conn, Context.BIND_AUTO_CREATE)
        main.post(tick)
        main.post(detTick)
    }

    /** Kotak deteksi di layar HP rover, diperbarui 5x per detik. */
    private val detTick = object : Runnable {
        override fun run() {
            val s = svc
            if (s != null && prefs.det && previewOn) detView.update(s.detector.fresh(), s.hub.uprightW, s.hub.uprightH)
            else detView.update(emptyList(), 0, 0)
            main.postDelayed(this, 200)
        }
    }

    /** Dialog fitur: semua bisa ON/OFF, sama seperti dari viewer. */
    private fun showFeatures() {
        val keys = arrayOf("det", "recDet", "recHud", "recMic", "micLive", "lowLat")
        val names = arrayOf(
            "Deteksi objek di HP rover",
            "Kotak deteksi ikut di foto/video",
            "HUD kompas + GPS di foto/video",
            "Mic: rekam suara di video",
            "Mic: suara live ke viewer",
            "Low latency (resolusi stream diturunkan)"
        )
        val checked = booleanArrayOf(prefs.det, prefs.recDet, prefs.recHud, prefs.recMic, prefs.micLive, prefs.lowLat)
        AlertDialog.Builder(this)
            .setTitle("Fitur HP rover")
            .setMultiChoiceItems(names, checked) { _, i, on ->
                svc?.command(JSONObject().put("c", keys[i]).put("v", on))
            }
            .setPositiveButton("Tutup", null)
            .show()
    }

    /** Dialog binding phrase. Viewer harus memakai phrase yang sama persis. */
    private fun askBinding(first: Boolean) {
        val et = EditText(this).apply { setText(prefs.bindPhrase); hint = "contoh: 1 atau roverku" }
        AlertDialog.Builder(this)
            .setTitle("Binding phrase")
            .setMessage("Isi phrase bebas. Viewer harus memakai phrase yang sama agar bisa terhubung.")
            .setView(et)
            .setCancelable(!first)
            .setPositiveButton("Simpan") { _, _ ->
                val v = et.text.toString().trim()
                if (v.isEmpty()) { askBinding(first); return@setPositiveButton }
                prefs.bindPhrase = v
                if (first) startRover() else svc?.restartAll()
            }
            .apply { if (!first) setNegativeButton("Batal", null) }
            .show()
    }

    @SuppressLint("BatteryLife")
    private fun askBatteryExemption() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        if (!pm.isIgnoringBatteryOptimizations(packageName)) {
            try {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            } catch (_: Exception) {}
        }
    }

    private fun loadControls() {
        swAuto.isChecked = prefs.camAuto
        cbLocal.isChecked = prefs.enLocal
        cbOnline.isChecked = prefs.enOnline
        cbBt.isChecked = prefs.enBt
        spNet.setSelection(netValues.indexOf(prefs.onlineNet).coerceAtLeast(0))
        updateControlEnable()
    }

    private fun saveControls() {
        prefs.camAuto = swAuto.isChecked
        prefs.enLocal = cbLocal.isChecked
        prefs.enOnline = cbOnline.isChecked
        prefs.enBt = cbBt.isChecked
        prefs.onlineNet = netValues[spNet.selectedItemPosition.coerceIn(0, 2)]
        updateControlEnable()
    }

    private fun updateControlEnable() {
        val manual = !swAuto.isChecked
        cbLocal.isEnabled = manual; cbOnline.isEnabled = manual; cbBt.isEnabled = manual; spNet.isEnabled = manual
    }

    private val tick = object : Runnable {
        override fun run() {
            svc?.let { tvStatus.text = it.statusText() }
            // mode latar ON: layar boleh mati, kamera tetap jalan di service
            if (prefs.bgMode) window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            btnBg.text = if (prefs.bgMode) "Mode latar: ON" else "Mode latar: OFF"
            main.postDelayed(this, 1000)
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        svc?.onRotationChanged()
    }

    override fun onStart() {
        super.onStart()
        if (previewOn) svc?.setPreview(previewView.surfaceProvider)
    }

    override fun onStop() {
        super.onStop()
        svc?.setPreview(null)
    }

    override fun onDestroy() {
        super.onDestroy()
        main.removeCallbacksAndMessages(null)
        if (ready) {
            try { unbindService(conn) } catch (_: Exception) {}
            // mode latar OFF: keluar dari layar kamera = berhenti streaming
            if (!prefs.bgMode) stopService(Intent(this, RoverService::class.java))
        }
    }
}
