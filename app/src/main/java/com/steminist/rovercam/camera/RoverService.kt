package com.steminist.rovercam.camera

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.net.wifi.WifiManager
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.util.Size
import android.view.Display
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.UseCase
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import com.steminist.rovercam.common.Fb
import com.steminist.rovercam.common.NetMonitor
import com.steminist.rovercam.common.Prefs
import com.steminist.rovercam.common.Rtc
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * Seluruh pipeline kamera berjalan di foreground service, sehingga tetap hidup saat layar mati (mode latar).
 * CameraActivity hanya menampilkan preview, status, dan tombol.
 */
class RoverService : LifecycleService(), RoverCore {
    inner class LocalBinder : Binder() { val service: RoverService get() = this@RoverService }
    private val binder = LocalBinder()

    lateinit var prefs: Prefs; private set
    val hub = FrameHub()
    private lateinit var analysisExec: ExecutorService
    lateinit var net: NetMonitor; private set
    private lateinit var nsd: NsdAdvertiser
    lateinit var tel: Telemetry; private set
    private lateinit var talkPlayer: TalkPlayer
    private val main = Handler(Looper.getMainLooper())

    var mjpeg: MjpegServer? = null; private set
    var bt: BtCamServer? = null; private set
    var rtc: WebRtcPublisher? = null; private set
    var btState = "mati"; private set

    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var previewProvider: Preview.SurfaceProvider? = null
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null
    private var recMode = false
    private var recStart = 0L
    @Volatile var torch = false; private set
    private var wake: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var started = false

    override val roverId: String get() = prefs.roverId

    override fun onBind(intent: Intent): IBinder { super.onBind(intent); return binder }

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        analysisExec = Executors.newSingleThreadExecutor()
        net = NetMonitor(this) { main.post { onNetChanged() } }
        nsd = NsdAdvertiser(this)
        tel = Telemetry(this)
        talkPlayer = TalkPlayer(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        goForeground()
        if (!started) {
            started = true
            Rtc.init(this)
            hub.targetFps = prefs.fps
            hub.jpegQuality = prefs.jpegQuality
            hub.btFps = prefs.btFps
            hub.userRotation = prefs.rotation
            net.start()
            tel.start()
            val f = ProcessCameraProvider.getInstance(this)
            f.addListener({ provider = f.get(); bindCamera() }, ContextCompat.getMainExecutor(this))
            applyConfig()
            applyBg()
        }
        return START_NOT_STICKY
    }

    private fun goForeground() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26)
            nm.createNotificationChannel(NotificationChannel(CH, "RoverCam", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 1, Intent(this, RoverService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 2, Intent(this, CameraActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE)
        val n: Notification = NotificationCompat.Builder(this, CH)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("RoverCam aktif")
            .setContentText("Kamera rover sedang streaming")
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, "Stop", stop)
            .build()
        var types = 0
        if (Build.VERSION.SDK_INT >= 30) {
            types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            if (tel.hasLocPerm()) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        }
        ServiceCompat.startForeground(this, 7, n, types)
    }

    // ---------- kamera ----------

    fun setPreview(p: Preview.SurfaceProvider?) { previewProvider = p; bindCamera() }

    private fun displayRotation(): Int =
        (getSystemService(Context.DISPLAY_SERVICE) as DisplayManager).getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: 1

    private fun bindCamera() {
        val pv = provider ?: return
        val (w, h) = prefs.resolutionSize()
        val rot = displayRotation()
        val outRot = (rot + prefs.rotation / 90) % 4
        val analysis = ImageAnalysis.Builder()
            .setResolutionSelector(ResolutionSelector.Builder()
                .setResolutionStrategy(ResolutionStrategy(Size(w, h), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                .build())
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setTargetRotation(rot)
            .build()
        analysis.setAnalyzer(analysisExec, hub)
        val cases = mutableListOf<UseCase>(analysis)
        imageCapture = null; videoCapture = null
        if (recMode) {
            val rec = Recorder.Builder()
                .setQualitySelector(QualitySelector.from(Quality.HD, FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)))
                .build()
            videoCapture = VideoCapture.withOutput(rec).also { it.targetRotation = outRot; cases += it }
        } else {
            imageCapture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .setTargetRotation(outRot).build().also { cases += it }
        }
        val pp = previewProvider
        pv.unbindAll()
        camera = try {
            if (pp != null) {
                val preview = Preview.Builder().setTargetRotation(rot).build()
                preview.setSurfaceProvider(pp)
                try { pv.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, *(cases + preview).toTypedArray()) }
                catch (e: Exception) {
                    // sebagian HP tidak sanggup 3 use case sekaligus: lepas preview
                    Log.w(TAG, "bind dengan preview gagal", e)
                    pv.unbindAll()
                    pv.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, *cases.toTypedArray())
                }
            } else pv.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, *cases.toTypedArray())
        } catch (e: Exception) {
            tel.message("Kamera gagal: ${e.message}"); null
        }
        if (torch) camera?.cameraControl?.enableTorch(true)
    }

    private fun setTorch(on: Boolean) {
        val c = camera
        if (c == null || !c.cameraInfo.hasFlashUnit()) { tel.message("HP ini tidak punya flash"); torch = false; return }
        torch = on
        c.cameraControl.enableTorch(on)
    }

    private fun startRecording() {
        if (recording != null) return
        recMode = true
        bindCamera()
        val vc = videoCapture ?: run { recMode = false; bindCamera(); tel.message("Rekam tidak didukung"); return }
        val name = "RoverCam_" + System.currentTimeMillis()
        val cv = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= 29) put(MediaStore.MediaColumns.RELATIVE_PATH, "Movies/RoverCam")
        }
        val opts = MediaStoreOutputOptions.Builder(contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            .setContentValues(cv).build()
        try {
            recording = vc.output.prepareRecording(this, opts).start(ContextCompat.getMainExecutor(this)) { ev ->
                if (ev is VideoRecordEvent.Finalize) {
                    if (ev.hasError() && ev.error != VideoRecordEvent.Finalize.ERROR_NONE)
                        tel.message("Rekaman berhenti, kode ${ev.error}")
                    else tel.message("Video tersimpan di HP rover: Movies/RoverCam/$name.mp4")
                    recording = null
                    recMode = false
                    bindCamera()
                }
            }
            recStart = SystemClock.elapsedRealtime()
            tel.message("Mulai merekam")
        } catch (e: Exception) {
            recMode = false; bindCamera(); tel.message("Gagal merekam: ${e.message}")
        }
    }

    private fun stopRecording() { recording?.stop() }

    private fun takePhoto() {
        val name = "RoverCam_" + System.currentTimeMillis()
        val ic = imageCapture
        if (ic == null) { saveFrameAsPhoto(name); return }
        val cv = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= 29) put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/RoverCam")
        }
        val opts = ImageCapture.OutputFileOptions.Builder(contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv).build()
        ic.takePicture(opts, ContextCompat.getMainExecutor(this), object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(r: ImageCapture.OutputFileResults) { tel.message("Foto tersimpan di HP rover: Pictures/RoverCam/$name.jpg") }
            override fun onError(e: ImageCaptureException) { saveFrameAsPhoto(name) }
        })
    }

    /** Saat sedang merekam, foto diambil dari frame stream (resolusi stream). */
    private fun saveFrameAsPhoto(name: String) {
        thread(isDaemon = true) {
            hub.hi.clients.incrementAndGet()
            val jpg = try { hub.hi.await(hub.hi.currentSeq(), 2000)?.second ?: hub.hi.latest() } finally { hub.hi.clients.decrementAndGet() }
            if (jpg == null) { tel.message("Foto gagal: belum ada frame"); return@thread }
            try {
                val cv = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                    if (Build.VERSION.SDK_INT >= 29) put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/RoverCam")
                }
                val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv) ?: throw Exception("MediaStore")
                contentResolver.openOutputStream(uri)?.use { it.write(jpg) }
                tel.message("Foto tersimpan di HP rover: Pictures/RoverCam/$name.jpg")
            } catch (e: Exception) { tel.message("Foto gagal: ${e.message}") }
        }
    }

    // ---------- RoverCore: telemetri dan perintah ----------

    override fun telemetry(): JSONObject = tel.json(mapOf(
        "rec" to (recording != null),
        "recSec" to (if (recording != null) (SystemClock.elapsedRealtime() - recStart) / 1000 else 0),
        "flash" to torch,
        "adaptive" to prefs.adaptive,
        "bg" to prefs.bgMode,
        "talk" to talkPlayer.active,
        "w" to hub.frameW, "h" to hub.frameH,
        "fps" to Math.round(hub.cameraFps),
        "q" to (if (hub.qualityEff > 0) hub.qualityEff else prefs.jpegQuality),
        "net" to net.summary(),
        "vLocal" to (mjpeg?.viewers ?: 0), "vOnline" to (rtc?.viewers ?: 0), "vBt" to (bt?.viewers ?: 0)
    ))

    override fun command(cmd: JSONObject): JSONObject? {
        val v = cmd.optBoolean("v", false)
        when (cmd.optString("c")) {
            "ping" -> return JSONObject().put("type", "pong").put("t", cmd.opt("t"))
            "flash" -> main.post { setTorch(v) }
            "rec" -> main.post { if (v) startRecording() else stopRecording() }
            "photo" -> main.post { takePhoto() }
            "adaptive" -> main.post {
                prefs.adaptive = v; hub.qualityEff = -1; rtc?.reapplyBitrate()
                tel.message("Adaptif ${if (v) "ON" else "OFF"}")
            }
            "bg" -> main.post { prefs.bgMode = v; applyBg(); tel.message("Mode latar ${if (v) "ON" else "OFF"}") }
        }
        return null
    }

    override fun talk(pcm: ByteArray, len: Int) = talkPlayer.play(pcm, len)

    /** Mode latar: tahan CPU dan WiFi tetap hidup walau layar mati. */
    fun applyBg() {
        if (prefs.bgMode) {
            if (wake == null) {
                wake = (getSystemService(POWER_SERVICE) as PowerManager)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "rovercam:bg").apply { setReferenceCounted(false); acquire() }
            }
            if (wifiLock == null) {
                val wm = applicationContext.getSystemService(WIFI_SERVICE) as WifiManager
                @Suppress("DEPRECATION")
                val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF
                wifiLock = wm.createWifiLock(mode, "rovercam:wifi").apply { setReferenceCounted(false); acquire() }
            }
        } else {
            try { wake?.release() } catch (_: Exception) {}
            try { wifiLock?.release() } catch (_: Exception) {}
            wake = null; wifiLock = null
        }
    }

    // ---------- jalur ----------

    private fun btPermOk() = Build.VERSION.SDK_INT < 31 ||
        ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    fun applyConfig() {
        val auto = prefs.camAuto
        val wantLocal = auto || prefs.enLocal
        val wantOnline = auto || prefs.enOnline
        val wantBt = (auto || prefs.enBt) && btPermOk()
        val netMode = if (auto) Prefs.NET_AUTO else prefs.onlineNet

        if (wantLocal && mjpeg == null) {
            mjpeg = MjpegServer(this, prefs.httpPort, hub, this, ::configJs) { prefs.adaptive }.also { it.start() }
            nsd.register(prefs.roverId, prefs.httpPort)
        } else if (!wantLocal && mjpeg != null) { mjpeg?.stop(); mjpeg = null; nsd.unregister() }

        if (wantOnline) {
            if (rtc == null || rtc?.netMode != netMode) {
                rtc?.stop()
                rtc = WebRtcPublisher(this, prefs, hub, netMode, this, ::statusExtra).also { it.start() }
            }
        } else { rtc?.stop(); rtc = null }
        net.keepCellular(wantOnline && netMode != Prefs.NET_WIFI)

        if (wantBt && bt == null) {
            val s = BtCamServer(this, hub, this)
            if (s.start()) bt = s else btState = s.state
        } else if (!wantBt && bt != null) { bt?.stop(); bt = null }
    }

    /** Restart semua jalur, dipakai saat binding phrase atau Firebase diganti. */
    fun restartAll() {
        rtc?.stop(); rtc = null
        mjpeg?.stop(); mjpeg = null; nsd.unregister()
        bt?.stop(); bt = null
        applyConfig()
    }

    private fun onNetChanged() {
        if (mjpeg != null) nsd.register(prefs.roverId, prefs.httpPort)
        if (started && bt == null && (prefs.camAuto || prefs.enBt)) applyConfig()
    }

    private fun statusExtra(): Map<String, Any> {
        val ips = NetMonitor.localIps()
        val m = HashMap<String, Any>()
        m["ip"] = ips.firstOrNull() ?: ""
        m["ips"] = ips.joinToString(",")
        m["port"] = prefs.httpPort
        m["net"] = net.summary()
        val t = tel.json(emptyMap())
        if (t.has("bat")) m["bat"] = t.getInt("bat")
        m["local"] = mjpeg != null
        m["bt"] = bt != null
        return m
    }

    /** config.js untuk web viewer yang dibuka dari HP ini. Binding phrase TIDAK disertakan. */
    private fun configJs(): String {
        val ice = JSONArray().put(JSONObject().put("urls",
            JSONArray().put("stun:stun.l.google.com:19302").put("stun:stun1.l.google.com:19302")))
        val turn = prefs.turnUrlEff().split(",").map { it.trim() }.filter { it.isNotEmpty() }
        if (turn.isNotEmpty()) {
            val arr = JSONArray(); turn.forEach { arr.put(it) }
            ice.put(JSONObject().put("urls", arr).put("username", prefs.turnUserEff()).put("credential", prefs.turnPassEff()))
        }
        val o = JSONObject()
            .put("firebaseText", Fb.configText(prefs))
            .put("iceServers", ice)
            .put("local", JSONObject().put("sameOrigin", true))
        return "window.ROVER_CONFIG = $o;\n"
    }

    fun statusText(): String {
        val ips = NetMonitor.localIps()
        val ipText = if (ips.isEmpty()) "-" else ips.joinToString(", ") { "http://$it:${prefs.httpPort}" }
        val t = tel.json(emptyMap())
        val gps = tel.loc?.let { "%.6f, %.6f (+-%.0f m, %d sat)".format(it.latitude, it.longitude, it.accuracy, tel.satsUsed) }
            ?: if (tel.hasLocPerm()) "mencari sinyal GPS..." else "izin lokasi belum diberikan"
        val sb = StringBuilder()
        sb.append("Binding  : ${if (prefs.bindPhrase.isBlank()) "BELUM DIISI" else "\"${prefs.bindPhrase}\""}   Mode: ${if (prefs.camAuto) "AUTO" else "MANUAL"}\n")
        sb.append("Kamera   : ${hub.frameW}x${hub.frameH}  ${"%.0f".format(hub.cameraFps)} fps  ${if (recording != null) "REC" else ""} ${if (torch) "FLASH" else ""}\n")
        sb.append("GPS      : $gps   Arah ${if (tel.hasHeading) "%.0f".format(tel.heading) + " deg" else "-"}\n")
        sb.append("HP       : baterai ${t.optInt("bat", -1)}%  suhu ${t.optDouble("temp", 0.0)} C   latar ${if (prefs.bgMode) "ON" else "OFF"}  adaptif ${if (prefs.adaptive) "ON" else "OFF"}\n")
        sb.append("Jaringan : ${net.summary()}\n")
        sb.append("Lokal    : ").append(mjpeg?.let { m -> (m.lastError?.let { "error $it" } ?: ipText) + "  (${m.viewers} penonton)" } ?: "mati").append('\n')
        sb.append("Online   : ").append(rtc?.let { "${it.state} [${it.netMode}]" } ?: "mati").append('\n')
        sb.append("Bluetooth: ").append(bt?.let { "${it.state} (${it.viewers} penonton)" } ?: btState)
        return sb.toString()
    }

    override fun onDestroy() {
        recording?.stop()
        rtc?.stop(); rtc = null
        mjpeg?.stop(); mjpeg = null
        bt?.stop(); bt = null
        nsd.unregister()
        net.stop()
        tel.stop()
        talkPlayer.release()
        prefsBgRelease()
        provider?.unbindAll()
        analysisExec.shutdown()
        super.onDestroy()
    }

    private fun prefsBgRelease() {
        try { wake?.release() } catch (_: Exception) {}
        try { wifiLock?.release() } catch (_: Exception) {}
    }

    companion object {
        private const val TAG = "RoverService"
        private const val CH = "rovercam"
        const val ACTION_STOP = "com.steminist.rovercam.STOP"
    }
}
