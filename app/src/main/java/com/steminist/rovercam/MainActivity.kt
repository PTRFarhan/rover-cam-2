package com.steminist.rovercam

import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.steminist.rovercam.camera.CameraActivity
import com.steminist.rovercam.common.Fb
import com.steminist.rovercam.common.Prefs
import com.steminist.rovercam.viewer.ViewerActivity

class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        findViewById<Button>(R.id.btnCamera).setOnClickListener { startActivity(Intent(this, CameraActivity::class.java)) }
        findViewById<Button>(R.id.btnViewer).setOnClickListener { startActivity(Intent(this, ViewerActivity::class.java)) }
        findViewById<Button>(R.id.btnSettings).setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
    }

    override fun onResume() {
        super.onResume()
        val p = Prefs(this)
        val fb = if (Fb.isConfigured(p)) "siap" else "BELUM diatur (mode online nonaktif, lokal dan Bluetooth tetap jalan)"
        val turn = if (p.turnUrlEff().isBlank()) "tidak ada (4G bisa gagal di sebagian operator)" else "ada"
        findViewById<TextView>(R.id.tvInfo).text =
            "Versi ${BuildConfig.VERSION_NAME}\nBinding phrase: ${p.bindPhrase.ifBlank { "belum diisi" }}\nFirebase: $fb\nTURN: $turn"
    }
}
