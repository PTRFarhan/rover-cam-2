package com.steminist.rovercam.camera

import android.Manifest
import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.RectF
import android.hardware.camera2.CameraCharacteristics
import android.os.HandlerThread
import androidx.camera.core.CameraEffect
import androidx.camera.core.ImageProxy
import androidx.camera.core.UseCaseGroup
import androidx.camera.effects.OverlayEffect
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

    // fitur baru: deteksi, overlay video, mic live
    val detector by lazy { Detector(this) }
    private lateinit var mic: MicStreamer
    private var overlayEffect: OverlayEffect? = null
    private var overlayThread: HandlerThread? = null
    private var activeArray: Rect? = null
    @Volatile private var videoRot = 0
    @Volatile private var hudSnap: JSONObject? = null
    @Volatile var overlayActive = false; private set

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
        mic = MicStreamer(this) { prefs.micLive }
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
            hub.lowLat = prefs.lowLat
            net.start()
            tel.start()
            val f = ProcessCameraProvider.getInstance(this)
            f.addListener({ provider = f.get(); scanLenses(); bindCamera() }, ContextCompat.getMainExecutor(this))
            applyConfig()
            applyBg()
            mic.start()
            applyDetection()
            main.post(hudTick)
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
            if (micPerm()) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        ServiceCompat.startForeground(this, 7, n, types)
    }

    // ---------- kamera ----------

    fun setPreview(p: Preview.SurfaceProvider?) { previewProvider = p; bindCamera() }

    private fun displayRotation(): Int =
        (getSystemService(Context.DISPLAY_SERVICE) as DisplayManager).getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: 1

    private fun micPerm() = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Data HUD diperbarui 2x per detik, dipakai saat menggambar setiap frame video. */
    private val hudTick = object : Runnable {
        override fun run() { hudSnap = tel.json(emptyMap()); main.postDelayed(this, 500) }
    }

    fun applyDetection() {
        if (prefs.det) { detector.start(); hub.detector = detector }
        else { hub.detector = null; detector.stop() }
    }

    @SuppressLint("UnsafeOptInUsageError")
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
                .setQualitySelector(QualitySelector.from(recQuality(), FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)))
                .build()
            videoCapture = VideoCapture.withOutput(rec).also { it.targetRotation = outRot; cases += it }
        } else {
            imageCapture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .setTargetRotation(outRot).build().also { cases += it }
        }
        val pp = previewProvider
        val preview = pp?.let { Preview.Builder().setTargetRotation(rot).build().also { p -> p.setSurfaceProvider(it) } }
        val wantFx = recMode && (prefs.recHud || prefs.recDet)
        val fx = if (wantFx) ensureEffect() else null

        // coba dari yang paling lengkap, turunkan jika HP tidak sanggup
        val attempts = mutableListOf<Pair<Boolean, Boolean>>()   // (pakai preview, pakai efek)
        if (preview != null && fx != null) attempts += true to true
        if (fx != null) attempts += false to true
        if (preview != null) attempts += true to false
        attempts += false to false
        camera = null
        overlayActive = false
        for ((usePrev, useFx) in attempts) {
            try {
                pv.unbindAll()
                val g = UseCaseGroup.Builder()
                cases.forEach { g.addUseCase(it) }
                if (usePrev) g.addUseCase(preview!!)
                if (useFx) g.addEffect(fx!!)
                camera = pv.bindToLifecycle(this, currentSelector(), g.build())
                overlayActive = useFx
                break
            } catch (e: Exception) { Log.w(TAG, "bind preview=$usePrev efek=$useFx gagal", e) }
        }
        if (camera == null) { tel.message("Kamera gagal dibuka"); return }
        if (wantFx && !overlayActive) tel.message("HP ini tidak mendukung HUD di video, video direkam tanpa HUD")
        camera?.let { c ->
            videoRot = c.cameraInfo.getSensorRotationDegrees(outRot)
            activeArray = try {
                androidx.camera.camera2.interop.Camera2CameraInfo.from(c.cameraInfo)
                    .getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            } catch (e: Exception) { null }
        }
        if (torch) camera?.cameraControl?.enableTorch(true)
        if (zoomWanted > 0f) camera?.cameraControl?.setZoomRatio(zoomWanted)
    }

    // ---------- lensa, zoom, kualitas rekaman ----------
    private class Lens(val id: String, val selector: CameraSelector, val fov: Double)
    private var lenses: List<Lens> = emptyList()
    private var zoomWanted = 0f

    @SuppressLint("UnsafeOptInUsageError")
    private fun scanLenses() {
        val pv = provider ?: return
        lenses = try {
            pv.availableCameraInfos.filter { it.lensFacing == CameraSelector.LENS_FACING_BACK }.mapNotNull { info ->
                val c2 = androidx.camera.camera2.interop.Camera2CameraInfo.from(info)
                val f = c2.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.minOrNull() ?: return@mapNotNull null
                val sw = c2.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.width ?: return@mapNotNull null
                Lens(c2.cameraId, info.cameraSelector, Math.toDegrees(2 * Math.atan(sw / (2.0 * f))))
            }.sortedByDescending { it.fov }
        } catch (e: Exception) { emptyList() }
    }

    private fun currentSelector(): CameraSelector =
        lenses.firstOrNull { it.id == prefs.lensId }?.selector ?: CameraSelector.DEFAULT_BACK_CAMERA

    private fun recQuality(): Quality = when (prefs.recQuality) {
        "SD" -> Quality.SD; "FHD" -> Quality.FHD; "UHD" -> Quality.UHD; else -> Quality.HD
    }

    private fun setZoom(ratio: Float) {
        val c = camera ?: return
        val z = c.cameraInfo.zoomState.value ?: return
        zoomWanted = ratio.coerceIn(z.minZoomRatio, z.maxZoomRatio)
        c.cameraControl.setZoomRatio(zoomWanted)
    }

    /** Wide: pakai zoom di bawah 1x jika HP mendukung, jika tidak pindah ke lensa dengan sudut pandang terlebar. */
    private fun setWide(on: Boolean) {
        val z = camera?.cameraInfo?.zoomState?.value
        if (on && z != null && z.minZoomRatio < 0.99f) { setZoom(z.minZoomRatio); tel.message("Mode wide (zoom ${"%.1f".format(z.minZoomRatio)}x)"); return }
        if (!on && z != null && z.minZoomRatio < 0.99f && prefs.lensId.isEmpty()) { setZoom(1f); tel.message("Lensa utama"); return }
        if (recording != null) { tel.message("Hentikan rekaman dulu sebelum ganti lensa"); return }
        val widest = lenses.firstOrNull()
        val target = if (on) widest?.id ?: "" else ""
        if (on && (widest == null || lenses.size < 2)) { tel.message("HP ini tidak membuka lensa wide untuk aplikasi"); return }
        prefs.lensId = target; zoomWanted = 0f
        bindCamera()
        tel.message(if (on) "Pindah ke lensa wide (${widest?.fov?.toInt()} derajat)" else "Lensa utama")
    }

    /** Dipanggil CameraActivity saat layar berputar. Saat merekam tidak di-rebind agar rekaman tidak putus. */
    fun onRotationChanged() { if (recording == null) bindCamera() }

    private fun ensureEffect(): OverlayEffect {
        overlayEffect?.let { return it }
        val th = HandlerThread("overlay").also { it.start() }
        overlayThread = th
        val fx = OverlayEffect(CameraEffect.VIDEO_CAPTURE, 0, Handler(th.looper)) { e -> Log.w(TAG, "overlay", e) }
        fx.setOnDrawListener { frame -> drawVideoOverlay(frame); true }
        overlayEffect = fx
        return fx
    }

    /** Gambar HUD dan deteksi pada setiap frame video, dalam koordinat gambar tegak. */
    private fun drawVideoOverlay(frame: androidx.camera.effects.Frame) {
        val c = frame.overlayCanvas
        c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        val aa = activeArray ?: return
        val sw = aa.width().toFloat(); val sh = aa.height().toFloat()
        // rotasi yang diterapkan CameraX ke buffer ini agar tegak (setelah crop)
        val r = ((frame.rotationDegrees % 360) + 360) % 360
        val (wu, hu) = if (r % 180 == 0) sw to sh else sh to sw
        // matriks: koordinat tegak -> koordinat sensor -> koordinat buffer
        val up = Matrix()
        when (r) {
            90 -> { up.setRotate(-90f); up.postTranslate(0f, sh) }
            180 -> { up.setRotate(180f); up.postTranslate(sw, sh) }
            270 -> { up.setRotate(90f); up.postTranslate(sw, 0f) }
        }
        val m = Matrix(frame.sensorToBufferTransform)
        m.preConcat(up)
        c.setMatrix(m)
        val inv = Matrix()
        if (!m.invert(inv)) return
        val vis = RectF(frame.cropRect)
        inv.mapRect(vis)
        val scale = vis.height() / 720f
        if (prefs.recDet && prefs.det) Overlay.drawDetections(c, RectF(0f, 0f, wu, hu), detector.fresh(), scale)
        if (prefs.recHud) Overlay.drawHud(c, vis, hudSnap, scale, tel.trail, tel.home)
    }

    private fun setTorch(on: Boolean) {
        val c = camera
        if (c == null || !c.cameraInfo.hasFlashUnit()) { tel.message("HP ini tidak punya flash"); torch = false; return }
        torch = on
        c.cameraControl.enableTorch(on)
    }

    @SuppressLint("MissingPermission")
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
            var pending = vc.output.prepareRecording(this, opts)
            val withMic = prefs.recMic && micPerm()
            if (withMic) pending = pending.withAudioEnabled()
            recording = pending.start(ContextCompat.getMainExecutor(this)) { ev ->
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
            val extra = listOfNotNull(
                if (withMic) "suara" else null,
                if (overlayActive && prefs.recHud) "HUD" else null,
                if (overlayActive && prefs.recDet && prefs.det) "deteksi" else null
            )
            tel.message("Mulai merekam" + if (extra.isEmpty()) "" else " (+ ${extra.joinToString(", ")})")
        } catch (e: Exception) {
            recMode = false; bindCamera(); tel.message("Gagal merekam: ${e.message}")
        }
    }

    private fun stopRecording() { recording?.stop() }

    private fun photoOverlayWanted() = prefs.recHud || (prefs.recDet && prefs.det)

    private fun takePhoto() {
        val name = "RoverCam_" + System.currentTimeMillis()
        val ic = imageCapture
        if (ic == null) { saveFrameAsPhoto(name); return }
        ic.takePicture(ContextCompat.getMainExecutor(this), object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(img: ImageProxy) {
                val buf = img.planes[0].buffer
                val bytes = ByteArray(buf.remaining()).also { buf.get(it) }
                val rot = img.imageInfo.rotationDegrees
                img.close()
                val dets = detector.fresh()
                val hud = hudSnap
                thread(isDaemon = true) { savePhoto(name, bytes, rot, dets, hud) }
            }
            override fun onError(e: ImageCaptureException) { saveFrameAsPhoto(name) }
        })
    }

    /** Simpan foto. Jika HUD/deteksi ON, foto digambari dulu lalu disimpan ulang sebagai JPEG. */
    private fun savePhoto(name: String, jpeg: ByteArray, rot: Int, dets: List<Det>, hud: JSONObject?) {
        try {
            val out = if (!photoOverlayWanted()) jpeg else {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
                val opts = BitmapFactory.Options().apply {
                    inMutable = true
                    inSampleSize = if (bounds.outWidth.toLong() * bounds.outHeight > 13_000_000L) 2 else 1
                }
                var bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, opts) ?: throw Exception("decode")
                if (rot != 0) {
                    val rm = Matrix().apply { postRotate(rot.toFloat()) }
                    val r = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, rm, true)
                    bmp.recycle(); bmp = r.copy(Bitmap.Config.ARGB_8888, true); r.recycle()
                }
                val c = Canvas(bmp)
                val full = RectF(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat())
                val sc = bmp.height / 720f
                if (prefs.recDet && prefs.det) Overlay.drawDetections(c, full, dets, sc)
                if (prefs.recHud) Overlay.drawHud(c, full, hud, sc, tel.trail, tel.home)
                val bos = java.io.ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.JPEG, 92, bos)
                bmp.recycle()
                bos.toByteArray()
            }
            val cv = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                if (Build.VERSION.SDK_INT >= 29) put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/RoverCam")
            }
            val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv) ?: throw Exception("MediaStore")
            contentResolver.openOutputStream(uri)?.use { it.write(out) }
            tel.message("Foto tersimpan di HP rover: Pictures/RoverCam/$name.jpg")
        } catch (e: Throwable) { tel.message("Foto gagal: ${e.message}") }
    }

    /** Saat sedang merekam, foto diambil dari frame stream (resolusi stream). */
    private fun saveFrameAsPhoto(name: String) {
        val dets = detector.fresh()
        val hud = hudSnap
        thread(isDaemon = true) {
            hub.hi.clients.incrementAndGet()
            val jpg = try { hub.hi.await(hub.hi.currentSeq(), 2000)?.second ?: hub.hi.latest() } finally { hub.hi.clients.decrementAndGet() }
            if (jpg == null) { tel.message("Foto gagal: belum ada frame"); return@thread }
            savePhoto(name, jpg, 0, dets, hud)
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
        "vLocal" to (mjpeg?.viewers ?: 0), "vOnline" to (rtc?.viewers ?: 0), "vBt" to (bt?.viewers ?: 0),
        "det" to prefs.det, "detOk" to (detector.error == null), "dets" to (if (prefs.det) detector.json() else org.json.JSONArray()),
        "recDet" to prefs.recDet, "recHud" to prefs.recHud, "recMic" to prefs.recMic,
        "micLive" to prefs.micLive, "micPerm" to micPerm(),
        "lowLat" to prefs.lowLat, "recQ" to prefs.recQuality,
        "zoom" to (camera?.cameraInfo?.zoomState?.value?.zoomRatio?.toDouble() ?: 1.0),
        "zmin" to (camera?.cameraInfo?.zoomState?.value?.minZoomRatio?.toDouble() ?: 1.0),
        "zmax" to (camera?.cameraInfo?.zoomState?.value?.maxZoomRatio?.toDouble() ?: 1.0),
        "wide" to (prefs.lensId.isNotEmpty() || (zoomWanted in 0.01f..0.99f)),
        "lenses" to lenses.size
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
            "zoom" -> main.post { setZoom(cmd.optDouble("v", 1.0).toFloat()) }
            "wide" -> main.post { setWide(v) }
            "recQ" -> main.post {
                prefs.recQuality = cmd.optString("v", "HD")
                tel.message("Kualitas rekaman ${prefs.recQuality} (berlaku untuk rekaman berikutnya)")
            }
            "lowLat" -> main.post {
                prefs.lowLat = v; hub.lowLat = v; hub.qualityEff = -1; rtc?.reapplyBitrate()
                tel.message(if (v) "Low latency ON: resolusi stream diturunkan" else "Low latency OFF")
            }
            "altZero" -> main.post { tel.zeroAlt(); tel.message("Altitude di-reset ke 0 m") }
            "det" -> main.post {
                prefs.det = v; applyDetection()
                tel.message(if (v) "Deteksi objek di HP rover ON" else "Deteksi objek di HP rover OFF")
            }
            "recDet" -> main.post { prefs.recDet = v; tel.message("Deteksi di foto/video ${if (v) "ON" else "OFF"} (berlaku untuk rekaman berikutnya)") }
            "recHud" -> main.post { prefs.recHud = v; tel.message("HUD di foto/video ${if (v) "ON" else "OFF"} (berlaku untuk rekaman berikutnya)") }
            "recMic" -> main.post {
                prefs.recMic = v
                tel.message(if (v && !micPerm()) "Izin mikrofon HP rover belum diberikan" else "Suara saat merekam ${if (v) "ON" else "OFF"}")
            }
            "micLive" -> main.post {
                prefs.micLive = v; rtc?.setMicLive(v)
                tel.message(if (v && !micPerm()) "Izin mikrofon HP rover belum diberikan" else "Mic live ${if (v) "ON" else "OFF"}")
            }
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
            mjpeg = MjpegServer(this, prefs.httpPort, hub, this, ::configJs, { prefs.adaptive }, mic, { prefs.micLive }).also { it.start() }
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
        sb.append("Deteksi  : ${if (!prefs.det) "OFF" else detector.error ?: "${detector.fresh().size} objek"}   Foto/Video: HUD ${if (prefs.recHud) "ON" else "OFF"}, deteksi ${if (prefs.recDet) "ON" else "OFF"}\n")
        sb.append("Mic      : rekam ${if (prefs.recMic) "ON" else "OFF"}, live ${if (prefs.micLive) "ON" else "OFF"}${if (!micPerm()) " (izin mic belum ada)" else ""}\n")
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
        mic.stop()
        hub.detector = null
        detector.release()
        main.removeCallbacks(hudTick)
        overlayEffect?.close()
        overlayThread?.quitSafely()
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
