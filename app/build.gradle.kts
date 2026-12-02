plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Nilai default diambil dari environment (GitHub Secrets). Semua bisa diubah lagi di menu Pengaturan aplikasi.
fun env(k: String): String = System.getenv(k) ?: ""
fun q(s: String): String =
    "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\r", "").replace("\n", "\\n") + "\""

val runNumber = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toIntOrNull() ?: 1

android {
    namespace = "com.steminist.rovercam"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.steminist.rovercam"
        minSdk = 24
        targetSdk = 34
        versionCode = runNumber
        versionName = "1.0.$runNumber"
        // hanya HP ARM (hampir semua HP Android). Membuang library x86 membuat APK jauh lebih kecil.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }

        // Cadangan: jika secret kosong, ambil config Firebase dari web/config.js
        val fbText = env("FIREBASE_WEB_CONFIG").ifBlank {
            rootProject.file("web/config.js").takeIf { it.exists() }?.readText()?.replace("\\\"", "\"") ?: ""
        }
        buildConfigField("String", "FIREBASE_CONFIG", q(fbText))
        buildConfigField("String", "DEFAULT_BIND", q(env("BIND_PHRASE")))
        buildConfigField("String", "TURN_URL", q(env("TURN_URL")))
        buildConfigField("String", "TURN_USER", q(env("TURN_USERNAME")))
        buildConfigField("String", "TURN_PASS", q(env("TURN_CREDENTIAL")))
    }

    buildFeatures { buildConfig = true }

    buildTypes {
        release { isMinifyEnabled = false }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    // Web viewer (folder /web) ikut dikemas sebagai asset, lalu disajikan oleh HP kamera di http://IP:8080
    sourceSets["main"].assets.srcDir("../web")
    androidResources { noCompress += "tflite" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")

    val camerax = "1.4.1"
    implementation("androidx.camera:camera-core:$camerax")
    implementation("androidx.camera:camera-camera2:$camerax")
    implementation("androidx.camera:camera-lifecycle:$camerax")
    implementation("androidx.camera:camera-view:$camerax")
    implementation("androidx.camera:camera-video:$camerax")
    implementation("androidx.camera:camera-effects:$camerax")
    // deteksi objek di HP rover (model efficientdet_lite0.tflite diunduh saat build di GitHub Actions)
    implementation("com.google.mediapipe:tasks-vision:0.10.21")
    implementation("androidx.lifecycle:lifecycle-service:2.8.7")
    implementation("androidx.webkit:webkit:1.12.1")

    implementation(platform("com.google.firebase:firebase-bom:33.5.1"))
    implementation("com.google.firebase:firebase-database")
    implementation("com.google.firebase:firebase-auth")

    // Build WebRTC Android (package org.webrtc) yang dipublish di Maven Central
    implementation("io.getstream:stream-webrtc-android:1.3.8")
}
