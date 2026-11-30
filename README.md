# RoverCam

Kamera live untuk robot rover (ArduRover, skid steering) memakai HP Android sebagai kamera.
Satu APK punya dua peran:

* **Mode Kamera Rover**: dipasang di HP yang menempel di rover.
* **Mode Viewer**: dipasang di HP lain untuk menonton live.

Selain aplikasi, ada **web viewer** (folder `web/`) yang bisa dibuka di browser laptop atau HP.

## Fitur viewer (web dan aplikasi)

| Fitur | Keterangan | On/Off |
|---|---|---|
| Kompas gaya PUBG | Strip arah di atas layar dari sensor HP rover (bukan FC), penanda arah Home warna kuning | selalu |
| Minimap gaya PUBG | GPS HP rover, panah arah, jejak rute, titik Home, peta satelit/gelap/OSM. Klik tombol perbesar atau tekan `M` | selalu |
| Rekam video | Tersimpan di HP rover: `Movies/RoverCam` (HD) | tombol Rekam |
| Foto | Tersimpan di HP rover: `Pictures/RoverCam` (resolusi penuh). Tombol Tangkap menyimpan ke perangkat viewer | tombol Foto |
| Flash | Senter HP rover | tombol Flash |
| Bitrate adaptif + latensi | WebRTC boleh turunkan kualitas saat sinyal lemah, JPEG lokal ikut menyesuaikan. RTT tampil di status | Pengaturan |
| Mode latar | Kamera tetap jalan saat layar HP rover mati (foreground service + wake lock) | Pengaturan / tombol di HP rover |
| Baterai dan suhu | Panel kanan atas, peringatan jika baterai di bawah 20% atau suhu di atas 42 C | Pengaturan |
| Deteksi objek | Orang (kotak merah) dan objek lain (kuning), berjalan di viewer memakai TensorFlow.js COCO-SSD. Tidak mengontrol rover. Butuh internet untuk memuat model | tombol Deteksi |
| Kirim suara | Mikrofon viewer ke speaker HP rover. Online: web dan aplikasi. Lokal: hanya aplikasi viewer Android | tombol Bicara |

## Binding phrase

Seperti ExpressLRS: isi phrase yang sama di HP rover dan viewer (misalnya `1`). Phrase diubah menjadi ID 16 karakter
(hash FNV-1a), dan hanya viewer dengan phrase yang sama yang bisa tersambung di semua jalur
(lokal ditolak dengan 403, Bluetooth diputus, online memakai ruangan Firebase yang berbeda).
Phrase tidak disimpan di web GitHub Pages, viewer akan memintanya saat pertama dibuka.

* HP rover: diminta saat pertama membuka Mode Kamera, bisa diganti lewat tombol **Binding**.
* Viewer: diminta saat pertama dibuka, bisa diganti di Pengaturan (ikon gerigi). Bisa juga lewat URL `?bind=1`.

Config Firebase dan TURN juga bisa diganti di Pengaturan viewer, di Pengaturan aplikasi, atau lewat menu `[2]` di `publish-github.bat`.

## Jalur koneksi

| Jalur | Cara kerja | Butuh internet | Bisa dari | Kualitas |
|---|---|---|---|---|
| **Lokal** | HP kamera jadi server HTTP MJPEG `http://IP:8080` | Tidak | Aplikasi viewer, browser, VLC | Tinggi, latensi rendah |
| **Online** | WebRTC peer to peer, signaling lewat Firebase | Ya (WiFi atau 4G) | Aplikasi viewer, web (GitHub Pages) | Tinggi, hemat data (H264/VP8) |
| **Bluetooth** | RFCOMM, JPEG setengah resolusi | Tidak | Aplikasi viewer saja | Rendah (sekitar 2 sampai 5 fps) |

Mode lokal juga jalan kalau viewer tersambung ke **hotspot HP kamera**, atau ke **USB/Bluetooth tethering** dari HP kamera
(IP-nya otomatis muncul di layar kamera). Bluetooth tethering adalah cara agar browser laptop bisa menonton lewat Bluetooth.

### Auto switching dan manual

**Di HP kamera**
* `Auto`: ketiga jalur aktif bersamaan. Data seluler ditahan tetap hidup walaupun WiFi tersambung, jadi WebRTC punya
  cadangan 4G kalau WiFi putus atau WiFi tidak punya internet (misalnya WiFi router rover).
* `Manual`: centang jalur yang mau dipakai, dan pilih jalur online `Auto / WiFi saja / 4G saja`.
* Encoding hanya berjalan untuk jalur yang sedang ditonton, jadi baterai lebih awet.

**Di viewer (aplikasi dan web)**
* `Auto`: coba **Lokal** dulu, lalu **Online**, lalu **Bluetooth** (aplikasi). Jika gambar berhenti sekitar 6 detik,
  pindah ke jalur berikutnya. Saat memakai jalur cadangan, jalur yang lebih baik dicek berkala dan dipakai lagi
  begitu tersedia.
* Manual: pilih satu jalur dari dropdown.
* IP kamera untuk mode lokal ditemukan otomatis lewat mDNS (WiFi yang sama) atau dari status rover di Firebase.
  Bisa juga diisi manual di Pengaturan.

## Apakah perlu database?

Firebase **hanya dipakai untuk signaling** mode Online (tukar offer, answer, ICE candidate) dan status rover
(online, IP lokal, baterai). Video **tidak** lewat Firebase dan tidak disimpan. Paket gratis (Spark) sudah cukup.
Mode Lokal dan Bluetooth tetap jalan tanpa Firebase sama sekali.

## Setup

### 1. Firebase (sekitar 5 menit)
1. Buka https://console.firebase.google.com, buat project baru (Analytics boleh dimatikan).
2. **Build > Realtime Database > Create database**, pilih lokasi `asia-southeast1` (Singapura), mode *locked*.
3. Tab **Rules**, ganti isinya dengan `firebase/database.rules.json`, lalu Publish.
4. **Build > Authentication > Get started > Sign-in method > Anonymous > Enable**.
5. **Project settings > General > Your apps > Web (`</>`)**, daftarkan app, salin objek `firebaseConfig`.
   Pastikan ada baris `databaseURL` (kalau tidak ada, buat database dulu lalu salin ulang).

Config web ini dipakai juga oleh aplikasi Android, jadi tidak perlu `google-services.json`.

### 2a. Cara cepat (Windows, sekali klik)
Klik dua kali **`publish-github.bat`**. File ini akan:
1. Memasang Git dan GitHub CLI lewat winget jika belum ada.
2. Membuka halaman login GitHub di browser. Jika akunnya salah, pilih `N` untuk logout dan login ulang.
3. Menampilkan menu: `[1]` publish (otomatis setelah 8 detik), `[2]` ganti config Firebase lewat Notepad lalu publish, `[3]` ganti akun.
   Repo publik `rover-cam` ditentukan otomatis (atau `rover-cam-2` dan seterusnya jika nama itu sudah dipakai). Semuanya disimpan di `.publish.cfg` agar tetap sama di klik berikutnya.
4. Membaca config Firebase dari `firebase-config.txt` jika sudah diisi (file ini tidak ikut di-upload).
5. Membuat repo, mengisi secrets, menyalakan GitHub Pages, lalu push.
6. Membuka halaman build di browser, menunggu sampai selesai, lalu mengunduh APK ke folder `hasil-apk`.
   Jika build gagal, log error disimpan ke `build-error.txt`.

Klik lagi kapan saja untuk publish dan build ulang setelah ada perubahan.

### 2b. Cara manual (GitHub)
1. Buat repo baru, upload seluruh isi folder ini, branch `main`.
2. **Settings > Secrets and variables > Actions**:
   * Secret `FIREBASE_WEB_CONFIG`: tempel seluruh objek `firebaseConfig` tadi.
   * Variable `ROVER_ID` (opsional): contoh `rover-7f3k9q`. Pakai ID yang sulit ditebak, karena ID ini berfungsi seperti nama ruangan.
   * Secret `TURN_URL`, `TURN_USERNAME`, `TURN_CREDENTIAL` (opsional, lihat bagian 4G).
   * Secret `DEBUG_KEYSTORE_BASE64` (opsional, supaya update APK bisa langsung menimpa tanpa uninstall):
     ```
     keytool -genkeypair -v -keystore debug.keystore -storepass android -alias androiddebugkey \
       -keypass android -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug,O=Android,C=US"
     base64 -w0 debug.keystore
     ```
3. **Settings > Pages > Source: GitHub Actions** (untuk web viewer).
4. Push. Tab **Actions > Build APK > artifact `RoverCam-apk`** berisi APK. Push tag `v1.0` untuk membuat Release.
5. Web viewer ada di `https://USERNAME.github.io/NAMA-REPO/` (tambahkan `?rover=ID` jika ID tidak diset di variable).

Semua isian di atas bisa juga diubah langsung di menu **Pengaturan** aplikasi, tanpa build ulang.

### 3. Pemakaian
1. HP rover: buka **Mode Kamera Rover**, beri izin kamera dan Bluetooth. Pasang HP mendatar (landscape).
   Jika terpasang terbalik, isi *Putar gambar* = 180.
2. HP viewer: buka **Mode Viewer**, biarkan `Auto`.
3. Browser:
   * Satu WiFi atau tersambung hotspot HP kamera: buka alamat `http://IP:8080` yang tampil di layar kamera.
   * Dari mana saja lewat internet: buka web GitHub Pages.
4. Bluetooth: pair dulu kedua HP lewat Pengaturan Bluetooth Android, lalu di viewer tekan **Pilih HP (BT)**.

## Catatan penting 4G

Operator seluler Indonesia umumnya memakai CGNAT. WebRTC dengan STUN saja kadang gagal tersambung kalau
kamera dan viewer sama sama di 4G. Solusinya isi **TURN server** (misalnya paket gratis Metered.ca, atau coturn
di VPS sendiri). Status di layar akan menulis "WebRTC gagal tersambung (di 4G biasanya perlu TURN)" jika ini terjadi.
Catatan: kredensial TURN yang dimasukkan ke web GitHub Pages ikut terbaca publik, jadi pakai akun TURN dengan kuota terbatas.

Pemakaian data online kira kira: 800 kbps = sekitar 360 MB per jam per penonton (atur di Pengaturan).
Maksimal 3 penonton online sekaligus.

## Struktur

```
app/src/main/java/com/steminist/rovercam/
  camera/   CameraActivity, FrameHub (YUV ke I420/JPEG), MjpegServer, BtCamServer, WebRtcPublisher, NsdAdvertiser
  viewer/   ViewerActivity (auto switching), Transports (MJPEG, Bluetooth, WebRTC), Discovery
  common/   Prefs, Fb (Firebase), Rtc (helper WebRTC), NetMonitor, Proto
web/        index.html, app.js, style.css, config.js (dipakai GitHub Pages dan disajikan HP kamera)
firebase/   database.rules.json
.github/workflows/  build-apk.yml, deploy-web.yml
```

Endpoint HP kamera: `/` web viewer, `/stream` MJPEG, `/snapshot.jpg`, `/status` JSON.

## Batasan versi ini
* Hanya video (tanpa audio dan tanpa kontrol rover/MAVLink).
* Kamera berjalan selama aplikasi terbuka di layar (layar dibuat tetap menyala, ada tombol redupkan layar).
* Firebase di Android membutuhkan Google Play Services.
