package com.steminist.rovercam

import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.steminist.rovercam.common.Fb
import com.steminist.rovercam.common.Prefs

class SettingsActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        val p = Prefs(this)
        fun et(id: Int) = findViewById<EditText>(id)

        et(R.id.etRoverId).setText(p.bindPhrase)
        et(R.id.etFirebase).setText(p.firebaseConfig)
        et(R.id.etTurnUrl).setText(p.turnUrl)
        et(R.id.etTurnUser).setText(p.turnUser)
        et(R.id.etTurnPass).setText(p.turnPass)
        et(R.id.etRes).setText(p.resolution)
        et(R.id.etFps).setText(p.fps.toString())
        et(R.id.etBitrate).setText(p.bitrateKbps.toString())
        et(R.id.etQuality).setText(p.jpegQuality.toString())
        et(R.id.etBtFps).setText(p.btFps.toString())
        et(R.id.etRotation).setText(p.rotation.toString())
        et(R.id.etPort).setText(p.httpPort.toString())
        et(R.id.etManualHost).setText(p.manualHost)

        findViewById<Button>(R.id.btnSave).setOnClickListener {
            fun num(id: Int, def: Int) = et(id).text.toString().trim().toIntOrNull() ?: def
            val fbText = et(R.id.etFirebase).text.toString()
            if (fbText.isNotBlank() && Fb.parse(fbText) == null) {
                Toast.makeText(this, "Config Firebase tidak lengkap (butuh apiKey, appId, databaseURL)", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            p.bindPhrase = et(R.id.etRoverId).text.toString()
            p.firebaseConfig = fbText
            p.turnUrl = et(R.id.etTurnUrl).text.toString()
            p.turnUser = et(R.id.etTurnUser).text.toString()
            p.turnPass = et(R.id.etTurnPass).text.toString()
            p.resolution = et(R.id.etRes).text.toString()
            p.fps = num(R.id.etFps, 15)
            p.bitrateKbps = num(R.id.etBitrate, 800)
            p.jpegQuality = num(R.id.etQuality, 60)
            p.btFps = num(R.id.etBtFps, 4)
            val r = num(R.id.etRotation, 0)
            p.rotation = if (r in listOf(0, 90, 180, 270)) r else 0
            p.httpPort = num(R.id.etPort, 8080)
            p.manualHost = et(R.id.etManualHost).text.toString()
            Toast.makeText(this, "Tersimpan. Buka ulang mode kamera/viewer agar berlaku.", Toast.LENGTH_LONG).show()
            finish()
        }
    }
}
