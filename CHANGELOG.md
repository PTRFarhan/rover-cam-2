# Changelog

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
