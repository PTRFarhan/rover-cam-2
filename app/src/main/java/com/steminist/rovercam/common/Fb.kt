package com.steminist.rovercam.common

import android.content.Context
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.database.ChildEventListener
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.DatabaseReference
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ValueEventListener
import com.steminist.rovercam.BuildConfig

/**
 * Firebase dipakai HANYA untuk signaling WebRTC (tukar offer/answer/ICE) dan status rover.
 * Video tidak lewat Firebase. Inisialisasi manual dari teks config Web App, jadi tidak perlu google-services.json.
 */
object Fb {
    private const val TAG = "Fb"

    data class Cfg(val apiKey: String, val appId: String, val dbUrl: String, val projectId: String)

    fun parse(text: String): Cfg? {
        fun g(k: String): String? =
            Regex("[\"']?$k[\"']?\\s*[:=]\\s*[\"']([^\"']+)[\"']").find(text)?.groupValues?.get(1)
        val api = g("apiKey") ?: return null
        val db = g("databaseURL") ?: return null
        val app = g("appId") ?: return null
        return Cfg(api, app, db, g("projectId") ?: "")
    }

    fun configText(p: Prefs): String = p.firebaseConfig.ifBlank { BuildConfig.FIREBASE_CONFIG }
    fun isConfigured(p: Prefs): Boolean = parse(configText(p)) != null

    fun app(ctx: Context, p: Prefs): FirebaseApp? {
        val c = parse(configText(p)) ?: return null
        val name = "rc" + Integer.toHexString((c.apiKey + c.dbUrl + c.appId).hashCode())
        FirebaseApp.getApps(ctx).firstOrNull { it.name == name }?.let { return it }
        return try {
            val b = FirebaseOptions.Builder()
                .setApiKey(c.apiKey)
                .setApplicationId(c.appId)
                .setDatabaseUrl(c.dbUrl)
            if (c.projectId.isNotBlank()) b.setProjectId(c.projectId)
            FirebaseApp.initializeApp(ctx.applicationContext, b.build(), name)
        } catch (e: Exception) {
            Log.e(TAG, "init gagal", e); null
        }
    }

    fun db(app: FirebaseApp): FirebaseDatabase = FirebaseDatabase.getInstance(app)

    fun roverRef(app: FirebaseApp, p: Prefs): DatabaseReference =
        db(app).getReference("rovers").child(p.roverId)

    /** Login anonim, supaya rules database bisa mewajibkan auth != null. */
    fun ensureAuth(app: FirebaseApp, cb: (Boolean, String?) -> Unit) {
        val a = FirebaseAuth.getInstance(app)
        if (a.currentUser != null) { cb(true, null); return }
        a.signInAnonymously().addOnCompleteListener { t -> cb(t.isSuccessful, t.exception?.message) }
    }
}

/** Adapter kecil agar listener Firebase lebih ringkas. */
open class ChildAdded(private val f: (DataSnapshot) -> Unit) : ChildEventListener {
    override fun onChildAdded(snapshot: DataSnapshot, previousChildName: String?) = f(snapshot)
    override fun onChildChanged(snapshot: DataSnapshot, previousChildName: String?) {}
    override fun onChildRemoved(snapshot: DataSnapshot) {}
    override fun onChildMoved(snapshot: DataSnapshot, previousChildName: String?) {}
    override fun onCancelled(error: DatabaseError) {}
}

class ValueL(private val f: (DataSnapshot) -> Unit) : ValueEventListener {
    override fun onDataChange(snapshot: DataSnapshot) = f(snapshot)
    override fun onCancelled(error: DatabaseError) {}
}
