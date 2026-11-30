// Config web viewer. Saat di-deploy lewat GitHub Actions, file ini ditimpa otomatis dari GitHub Secrets.
// Saat dibuka dari HP rover (http://IP:8080) atau aplikasi viewer, file ini dibuat otomatis oleh aplikasi.
// Binding phrase TIDAK disimpan di sini, viewer akan memintanya saat dibuka.
window.ROVER_CONFIG = {
  firebaseText: "const firebaseConfig = {\n  apiKey: \"AIzaSyCjo3a2wK3vAiOD1mI5iEfO4pvbyp6_ANc\",\n  authDomain: \"rovercam-555f5.firebaseapp.com\",\n  databaseURL: \"https://rovercam-555f5-default-rtdb.asia-southeast1.firebasedatabase.app\",\n  projectId: \"rovercam-555f5\",\n  storageBucket: \"rovercam-555f5.firebasestorage.app\",\n  messagingSenderId: \"61318519379\",\n  appId: \"1:61318519379:web:a87d3a6ba48e66225704a6\"\n};",
  iceServers: [
    { urls: ["stun:stun.l.google.com:19302", "stun:stun1.l.google.com:19302"] }
  ],
  local: { host: "" }
};
