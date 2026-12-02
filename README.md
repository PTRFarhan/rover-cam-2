<div align="center">

# 📷 RoverCam

**Ubah HP Android bekas menjadi kamera live untuk robot rover ArduRover.**
Streaming lewat WiFi, 4G, atau Bluetooth dengan pindah jalur otomatis, lengkap dengan HUD gaya game: kompas, minimap GPS, rekam, foto, flash, deteksi objek, dan kirim suara.

[![Build APK](https://github.com/PTRFarhan/rover-cam-2/actions/workflows/build-apk.yml/badge.svg)](https://github.com/PTRFarhan/rover-cam-2/actions/workflows/build-apk.yml)
[![Deploy Web Viewer](https://github.com/PTRFarhan/rover-cam-2/actions/workflows/deploy-web.yml/badge.svg)](https://github.com/PTRFarhan/rover-cam-2/actions/workflows/deploy-web.yml)
[![Release](https://img.shields.io/github/v/release/PTRFarhan/rover-cam-2?label=APK&color=2ea44f)](https://github.com/PTRFarhan/rover-cam-2/releases/latest)
![Android](https://img.shields.io/badge/Android-7.0%2B-3DDC84?logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-2.0-7F52FF?logo=kotlin&logoColor=white)
![WebRTC](https://img.shields.io/badge/WebRTC-P2P-333?logo=webrtc)
[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)

[**⬇️ Unduh APK**](https://github.com/PTRFarhan/rover-cam-2/releases/latest) · [**🌐 Buka Web Viewer**](https://ptrfarhan.github.io/rover-cam-2/) · [**📝 Changelog**](CHANGELOG.md)

</div>

---

## ✨ Fitur

| | Fitur | Keterangan |
|---|---|---|
| 🔀 | **3 jalur + auto switching** | Lokal (WiFi/hotspot), Online (WebRTC lewat internet/4G), Bluetooth. Pindah otomatis bila gambar terhenti, dan kembali ke jalur terbaik saat tersedia |
| 🧭 | **Kompas gaya PUBG** | Strip arah di atas layar dari sensor HP rover, lengkap dengan penanda arah Home |
| 🗺️ | **Minimap GPS** | Panah arah rover, jejak rute, titik Home, jarak ke Home. Peta satelit, gelap, atau OSM |
| 🎥 | **Rekam dan foto jarak jauh** | Disimpan di HP rover (`Movies/RoverCam`, `Pictures/RoverCam`) |
| 🔦 | **Flash, zoom, lensa wide** | Kontrol kamera HP rover dari viewer, termasuk kualitas rekaman SD sampai 4K |
| ⚡ | **Mode low latency** | Resolusi stream diturunkan supaya jeda sekecil mungkin |
| 🔄 | **Rotasi otomatis + kunci** | Di HP rover dan viewer |
| 📶 | **Bitrate adaptif + latensi** | Kualitas menyesuaikan sinyal, RTT tampil di layar |
| 🌙 | **Mode latar** | Kamera tetap jalan saat layar HP rover mati |
| 🔋 | **Baterai dan suhu** | Peringatan saat baterai rendah atau HP terlalu panas |
| 🧍 | **Deteksi objek** | Di HP rover (MediaPipe EfficientDet-Lite0, tanpa internet) tampil di layar rover dan viewer, atau di viewer (TensorFlow.js). Hanya deteksi, tidak mengontrol rover |
| 🖼️ | **HUD di foto dan video** | Kompas, kotak data GPS, radar mini (jejak rute dan Home), altitude relatif, waktu, dan kotak deteksi ditempel langsung ke hasil foto/video. Bisa ON/OFF |
| 🎧 | **Dengar suara rover** | Mic HP rover live ke viewer (online dan lokal), plus pilihan rekam suara di video |
| 🎙️ | **Kirim suara** | Bicara dari viewer, keluar di speaker HP rover |
| 🔐 | **Binding phrase** | Seperti ExpressLRS: hanya viewer dengan phrase yang sama yang bisa tersambung |

Setiap fitur opsional bisa dinyalakan dan dimatikan dari viewer.

## 🏗️ Arsitektur

```mermaid
flowchart LR
    subgraph Rover["🚙 Rover (ArduRover)"]
        HP["📱 HP Android<br/>Mode Kamera Rover"]
    end
    subgraph Viewer["👀 Viewer"]
        APP["📱 Aplikasi Android<br/>Mode Viewer"]
        WEB["💻 Browser<br/>GitHub Pages"]
    end
    FB[("🔥 Firebase<br/>Realtime Database<br/>signaling + status")]

    HP -->|"Lokal: MJPEG HTTP :8080"| APP
    HP -->|"Lokal: MJPEG HTTP :8080"| WEB
    HP <-->|"Online: WebRTC P2P<br/>video, data, suara"| APP
    HP <-->|"Online: WebRTC P2P"| WEB
    HP -.->|"Bluetooth RFCOMM"| APP
    HP <-.-> FB
    APP <-.-> FB
    WEB <-.-> FB
```

Firebase hanya dipakai untuk mempertemukan rover dan viewer (signaling) serta status rover. Video berjalan langsung dari HP ke HP dan tidak disimpan di server mana pun.

| Jalur | Butuh internet | Bisa dari | Catatan |
|---|---|---|---|
| Lokal | Tidak | Aplikasi, browser (via `http://IP:8080`), VLC | Latensi paling rendah |
| Online | Ya | Aplikasi, web GitHub Pages | Di 4G kadang perlu TURN server |
| Bluetooth | Tidak | Aplikasi Android | Setengah resolusi, 2 sampai 5 fps |

## 🚀 Mulai cepat

1. **Unduh APK** dari [Releases](https://github.com/PTRFarhan/rover-cam-2/releases/latest) lalu pasang di dua HP.
2. **HP rover:** buka *Mode Kamera Rover*, izinkan kamera, lokasi, Bluetooth, dan notifikasi, lalu isi **binding phrase** (contoh `1`).
3. **Viewer:** buka *Mode Viewer* di HP lain, atau [web viewer](https://ptrfarhan.github.io/rover-cam-2/) di laptop. Isi binding phrase yang sama.
4. Biarkan mode **Auto**. Gambar muncul dalam beberapa detik.

Pasang HP rover mendatar (landscape). Jika terpasang terbalik, isi *Putar gambar* = `180` di Pengaturan.

## 🛠️ Build sendiri

Proyek ini di-build sepenuhnya oleh GitHub Actions, tidak perlu Android Studio.

<details>
<summary><b>Cara cepat di Windows (sekali klik)</b></summary>

| File | Fungsi |
|---|---|
| `publish-github.bat` | Login GitHub, upload, build APK, deploy web, unduh APK ke `hasil-apk`. Menu: `[1]` publish, `[2]` ganti config Firebase, `[3]` ganti akun |
| `rilis-github.bat` | Sama seperti di atas, lalu membuat rilis versi baru di halaman Releases lengkap dengan APK |

</details>

<details>
<summary><b>Setup Firebase</b></summary>

1. Buat project di [Firebase Console](https://console.firebase.google.com).
2. **Realtime Database** > Create database (lokasi `asia-southeast1`), lalu tempel isi [`firebase/database.rules.json`](firebase/database.rules.json) di tab Rules.
3. **Authentication** > Sign-in method > **Anonymous** > Enable.
4. **Project settings** > Your apps > Web, salin `firebaseConfig` ke `firebase-config.txt`, atau ke secret GitHub `FIREBASE_WEB_CONFIG`.

`apiKey` Firebase bukan rahasia. Data dilindungi oleh rules dan login anonim.

</details>

<details>
<summary><b>GitHub Secrets (opsional)</b></summary>

| Nama | Isi |
|---|---|
| `FIREBASE_WEB_CONFIG` | Objek `firebaseConfig` dari Firebase Console |
| `TURN_URL`, `TURN_USERNAME`, `TURN_CREDENTIAL` | Server TURN untuk koneksi 4G yang sulit tembus |
| `DEBUG_KEYSTORE_BASE64` | Keystore tetap agar update APK bisa menimpa versi lama |

</details>

## 📂 Struktur

```
app/src/main/java/com/steminist/rovercam/
├── camera/   RoverService, FrameHub, MjpegServer, BtCamServer, WebRtcPublisher, Telemetry, TalkPlayer
├── viewer/   ViewerActivity (WebView + jembatan Bluetooth), Discovery (mDNS)
└── common/   Prefs, Bind (binding phrase), Fb (Firebase), Rtc, NetMonitor
web/          Viewer HUD: index.html, app.js, style.css, vendor/leaflet
firebase/     database.rules.json
.github/      build-apk.yml, deploy-web.yml
```

Endpoint HP rover (mode lokal, wajib `?k=ID`): `/stream`, `/snapshot.jpg`, `/telemetry`, `/cmd`, `/talk`, `/status`.

## ⚠️ Batasan

* Video saja dari rover, belum ada audio dari rover dan belum ada kontrol rover (MAVLink).
* Kirim suara di mode lokal hanya dari aplikasi Android, karena browser memblokir mikrofon di halaman `http`.
* Deteksi objek butuh internet untuk memuat model pertama kali.
* Firebase di Android membutuhkan Google Play Services.

## 📄 Lisensi

[MIT](LICENSE). Peta memakai [Leaflet](https://leafletjs.com) (BSD 2-Clause), tile dari Esri, CARTO, dan OpenStreetMap.
