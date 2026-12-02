package com.steminist.rovercam.viewer

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.webkit.WebViewAssetLoader
import com.steminist.rovercam.common.Fb
import com.steminist.rovercam.common.Prefs
import com.steminist.rovercam.common.Proto
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.IOException
import kotlin.concurrent.thread

/**
 * Viewer Android memakai tampilan web yang sama (folder /web) di dalam WebView,
 * ditambah jembatan native untuk Bluetooth dan pencarian kamera lokal (NSD).
 */
class ViewerActivity : AppCompatActivity() {
    private lateinit var prefs: Prefs
    private lateinit var web: WebView
    private lateinit var discovery: LocalDiscovery
    private val main = Handler(Looper.getMainLooper())
    private var pendingPerm: PermissionRequest? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        prefs = Prefs(this)
        discovery = LocalDiscovery(this)
        web = WebView(this)
        setContentView(web)

        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW   // agar bisa memuat http://IP:8080 lokal
        }
        web.addJavascriptInterface(Bridge(), "RoverBridge")
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, req: WebResourceRequest): WebResourceResponse? {
                if (req.url.host == "appassets.androidplatform.net" && req.url.path == "/assets/config.js")
                    return WebResourceResponse("application/javascript", "utf-8", configJs().byteInputStream())
                return loader.shouldInterceptRequest(req.url)
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) {
                main.post {
                    if (ContextCompat.checkSelfPermission(this@ViewerActivity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
                        request.grant(request.resources)
                    else { pendingPerm = request; requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 5) }
                }
            }
        }
        web.loadUrl("https://appassets.androidplatform.net/assets/index.html")
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        if (code == 5) {
            val p = pendingPerm; pendingPerm = null
            if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) p?.let { it.grant(it.resources) } else p?.deny()
        }
        if (code == 6 && btPermOk()) pickBt()
    }

    override fun onStart() { super.onStart(); discovery.start(); web.onResume() }
    override fun onStop() { super.onStop(); discovery.stop(); web.onPause() }
    override fun onDestroy() { btClose(); web.destroy(); super.onDestroy() }

    private fun configJs(): String {
        val ice = JSONArray().put(JSONObject().put("urls",
            JSONArray().put("stun:stun.l.google.com:19302").put("stun:stun1.l.google.com:19302")))
        val turn = prefs.turnUrlEff().split(",").map { it.trim() }.filter { it.isNotEmpty() }
        if (turn.isNotEmpty()) {
            val arr = JSONArray(); turn.forEach { arr.put(it) }
            ice.put(JSONObject().put("urls", arr).put("username", prefs.turnUserEff()).put("credential", prefs.turnPassEff()))
        }
        val o = JSONObject().put("firebaseText", Fb.configText(prefs)).put("iceServers", ice).put("app", true)
        return "window.ROVER_CONFIG = $o;\n"
    }

    private fun js(code: String) = main.post { web.evaluateJavascript(code, null) }

    // ---------- Bluetooth ----------
    @Volatile private var btSock: BluetoothSocket? = null
    @Volatile private var btRunning = false
    private val btLock = Any()

    private fun btPermOk() = Build.VERSION.SDK_INT < 31 ||
        ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    private fun pickBt() {
        if (!btPermOk()) {
            if (Build.VERSION.SDK_INT >= 31) requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 6)
            return
        }
        val ad = (getSystemService(BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        if (ad == null || !ad.isEnabled) { Toast.makeText(this, "Nyalakan Bluetooth dulu", Toast.LENGTH_LONG).show(); return }
        val devices = ad.bondedDevices.toList()
        if (devices.isEmpty()) {
            Toast.makeText(this, "Pair dulu HP rover di Pengaturan Bluetooth Android", Toast.LENGTH_LONG).show(); return
        }
        AlertDialog.Builder(this).setTitle("Pilih HP rover")
            .setItems(devices.map { "${it.name ?: "?"} (${it.address})" }.toTypedArray()) { _, i ->
                prefs.btDevice = devices[i].address
                prefs.btName = devices[i].name ?: devices[i].address
                js("window.__btPicked && window.__btPicked(${JSONObject.quote(prefs.btName)})")
            }.show()
    }

    @SuppressLint("MissingPermission")
    private fun btConnect(addr: String, id: String) {
        btClose()
        if (!btPermOk()) { js("window.__btState && window.__btState('error: izin Bluetooth belum diberikan')"); return }
        val ad = (getSystemService(BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        if (ad == null || !ad.isEnabled) { js("window.__btState && window.__btState('error: Bluetooth mati')"); return }
        btRunning = true
        thread(isDaemon = true) {
            try {
                val s = ad.getRemoteDevice(addr).createInsecureRfcommSocketToServiceRecord(Proto.BT_UUID)
                btSock = s
                s.connect()
                btWrite(JSONObject().put("c", "hello").put("k", id).toString())
                val din = DataInputStream(BufferedInputStream(s.inputStream, 32 * 1024))
                var pending = false
                while (btRunning) {
                    if (din.readUnsignedByte() != 'R'.code) continue
                    val type = din.readUnsignedByte()
                    val len = din.readInt()
                    if (len <= 0 || len > 3_000_000) continue
                    val buf = ByteArray(len)
                    din.readFully(buf)
                    when (type) {
                        'C'.code -> if (!pending) {
                            pending = true
                            val b64 = Base64.encodeToString(buf, Base64.NO_WRAP)
                            main.post { web.evaluateJavascript("window.__btFrame && window.__btFrame('$b64')") { pending = false } }
                        }
                        'T'.code -> js("window.__btTel && window.__btTel(${String(buf)})")
                    }
                }
            } catch (e: Exception) {
                if (btRunning) js("window.__btState && window.__btState(${JSONObject.quote("error: " + (e.message ?: "Bluetooth putus"))})")
            } finally { try { btSock?.close() } catch (_: IOException) {} }
        }
    }

    private fun btWrite(line: String) {
        synchronized(btLock) {
            try { btSock?.outputStream?.let { it.write((line + "\n").toByteArray()); it.flush() } } catch (_: IOException) {}
        }
    }

    private fun btClose() {
        btRunning = false
        try { btSock?.close() } catch (_: IOException) {}
        btSock = null
    }

    /** Dipanggil dari JavaScript (thread WebView), bukan thread UI. */
    inner class Bridge {
        @JavascriptInterface fun defaultPhrase(): String = prefs.bindPhrase
        @JavascriptInterface fun savePhrase(p: String) { prefs.bindPhrase = p }
        @JavascriptInterface fun localHosts(): String = JSONObject(discovery.found as Map<*, *>).toString()
        @JavascriptInterface fun btSelected(): String = prefs.btDevice
        @JavascriptInterface fun btSelectedName(): String = prefs.btName
        @JavascriptInterface fun pickBt() { main.post { this@ViewerActivity.pickBt() } }
        @JavascriptInterface fun btConnect(addr: String, id: String) { main.post { this@ViewerActivity.btConnect(addr, id) } }
        @JavascriptInterface fun btDisconnect() { main.post { btClose() } }
        @JavascriptInterface fun btSend(json: String) { thread(isDaemon = true) { btWrite(json) } }
        @JavascriptInterface fun rotLock(on: Boolean) {
            main.post {
                requestedOrientation = if (on) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LOCKED
                    else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
            }
        }
    }
}
