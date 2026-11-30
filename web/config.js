// Config web viewer. Saat di-deploy lewat GitHub Actions, file ini ditimpa otomatis dari GitHub Secrets.
// Saat dibuka dari HP rover (http://IP:8080) atau aplikasi viewer, file ini dibuat otomatis oleh aplikasi.
// Binding phrase TIDAK disimpan di sini, viewer akan memintanya saat dibuka.
window.ROVER_CONFIG = {
  firebaseText: "",             // tempel isi firebaseConfig dari Firebase Console di sini
  iceServers: [
    { urls: ["stun:stun.l.google.com:19302", "stun:stun1.l.google.com:19302"] }
    // { urls: ["turn:HOST:3478"], username: "USER", credential: "PASS" }
  ],
  local: { host: "" }           // contoh "192.168.1.20:8080" (hanya jika halaman dibuka via http)
};
