# Changelog

## v2.2.0
* APK lebih ringan: hanya membawa library untuk HP ARM (arm64-v8a, armeabi-v7a), HUD menggambar tanpa membuat objek baru tiap frame
* HUD foto/video: kotak data GPS dan radar mini gaya minimap (jejak rute, titik Home, panah arah, skala)
* Altitude relatif: 0 m saat aplikasi dinyalakan, bisa di-reset dari viewer
* Rotasi otomatis dan kunci rotasi di HP rover dan viewer
* Kualitas rekaman (SD, HD, Full HD, 4K) diatur dari viewer
* Zoom in/out dan pindah ke lensa wide dari viewer
* Mode low latency: resolusi stream diturunkan, frame rate dan jeda diutamakan

## v2.1.0
* Deteksi objek berjalan di HP rover (MediaPipe EfficientDet-Lite0), tampil di layar HP rover dan viewer tanpa internet
* Kotak deteksi dan HUD (kompas, GPS, kecepatan, waktu) bisa ditempel ke foto dan video, masing masing ON/OFF
* Mic HP rover: rekam suara di video (ON/OFF) dan dengar suara sekitar rover secara live dari viewer (ON/OFF)
* Tombol **Fitur** di layar HP rover dan saklar baru di pengaturan viewer

## v2.0.0
* Kompas gaya PUBG dan minimap GPS dari sensor HP rover (jejak rute, titik Home, jarak ke Home)
* Rekam video, foto, dan flash dari viewer
* Bitrate adaptif dan tampilan latensi (bisa on/off)
* Mode latar: kamera tetap jalan saat layar HP rover mati (bisa on/off)
* Info baterai dan suhu HP rover dengan peringatan (bisa on/off)
* Deteksi orang dan objek di viewer (bisa on/off)
* Kirim suara dari viewer ke speaker HP rover (bisa on/off)
* Binding phrase: kamera dan viewer harus memakai phrase yang sama
* Aplikasi viewer Android memakai tampilan yang sama dengan web viewer
* Config Firebase dan TURN bisa diganti dari viewer, aplikasi, atau menu bat

## v1.0.0
* Streaming kamera HP Android untuk rover ArduRover
* Tiga jalur: Lokal (MJPEG), Online (WebRTC + Firebase), Bluetooth
* Auto switching dan mode manual di sisi kamera dan viewer
* Build APK dan deploy web viewer otomatis lewat GitHub Actions
