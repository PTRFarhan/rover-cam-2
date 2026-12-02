// RoverCam viewer (web dan aplikasi Android).
// Jalur: Lokal (MJPEG HTTP), Online (WebRTC + Firebase), Bluetooth (khusus aplikasi Android, lewat RoverBridge).
// HUD: kompas dan minimap gaya PUBG dari GPS HP rover, rekam, foto, flash, deteksi objek, kirim suara.

const C = window.ROVER_CONFIG || {};
const bridge = window.RoverBridge || null;
const qs = new URLSearchParams(location.search);
const $ = (id) => document.getElementById(id);
const FB_VER = '10.12.2';

// ---------- pengaturan (localStorage menimpa config.js) ----------
const S = (() => { try { return JSON.parse(localStorage.getItem('rc-settings') || '{}'); } catch (e) { return {}; } })();
function saveS() { try { localStorage.setItem('rc-settings', JSON.stringify(S)); } catch (e) {} }

const phrase = (qs.get('bind') || S.phrase || (bridge ? bridge.defaultPhrase() : '') || '').trim();
const roverId = bindId(phrase);
const fbConf = parseFb(S.firebaseText || C.firebase || C.firebaseText);
const iceServers = (() => {
  const l = (C.iceServers && C.iceServers.length) ? C.iceServers.slice() : [{ urls: ['stun:stun.l.google.com:19302'] }];
  const t = (S.turnUrl || '').split(',').map((x) => x.trim()).filter(Boolean);
  if (t.length) l.push({ urls: t, username: S.turnUser || '', credential: S.turnPass || '' });
  return l;
})();
let selection = qs.get('mode') || S.mode || 'auto';
if (selection === 'bt' && !bridge) selection = 'auto';
const showBat = S.showBat !== false;
const showLat = S.showLat !== false;

/** Binding phrase -> ID (FNV-1a 64 bit), sama persis dengan Bind.kt di aplikasi. */
function bindId(p) {
  p = (p || '').trim();
  if (!p) return '';
  let h = 0xcbf29ce484222325n;
  for (const b of new TextEncoder().encode('rovercam:' + p)) { h ^= BigInt(b); h = (h * 0x100000001b3n) & 0xffffffffffffffffn; }
  return h.toString(16).padStart(16, '0');
}

function parseFb(t) {
  if (!t) return null;
  if (typeof t === 'object') return t.apiKey && t.databaseURL ? t : null;
  const g = (k) => { const m = t.match(new RegExp(`["']?${k}["']?\\s*[:=]\\s*["']([^"']+)["']`)); return m ? m[1] : undefined; };
  const c = { apiKey: g('apiKey'), authDomain: g('authDomain'), databaseURL: g('databaseURL'), projectId: g('projectId'), appId: g('appId') };
  Object.keys(c).forEach((k) => c[k] === undefined && delete c[k]);
  return c.apiKey && c.databaseURL ? c : null;
}

// ---------- elemen ----------
const video = $('video'), img = $('img'), statusEl = $('status'), roverAudio = $('roverAudio');
let toastT = 0;
function toast(msg, ms = 2500) { const t = $('toast'); t.textContent = msg; t.classList.add('show'); clearTimeout(toastT); toastT = setTimeout(() => t.classList.remove('show'), ms); }

// ---------- state koneksi ----------
let active = null, activeMode = null, since = 0, lastFrame = 0, gotFirst = false;
let cooldown = {}, lastProbe = 0, lastErr = '', rover = {}, watching = false, lastWatchTry = 0;
let tel = {}, lastMsgId = 0, rtt = null, onlineFps = null;

// ---------- Firebase (dimuat jika perlu, agar mode lokal tetap jalan tanpa internet) ----------
let fbP = null;
function loadFb() {
  if (!fbConf) return Promise.reject(new Error('Firebase belum diatur'));
  if (!fbP) {
    fbP = (async () => {
      const base = `https://www.gstatic.com/firebasejs/${FB_VER}/`;
      const [a, au, d] = await Promise.all([import(base + 'firebase-app.js'), import(base + 'firebase-auth.js'), import(base + 'firebase-database.js')]);
      const app = a.initializeApp(fbConf, 'rovercam');
      await au.signInAnonymously(au.getAuth(app));
      return { ...d, db: d.getDatabase(app) };
    })();
    fbP.catch(() => { fbP = null; });
  }
  return fbP;
}
function watchRover() {
  lastWatchTry = Date.now();
  loadFb().then((F) => {
    watching = true;
    F.onValue(F.ref(F.db, `rovers/${roverId}/status`), (s) => { rover = s.val() || {}; rover._t = Date.now(); });
  }).catch((e) => { lastErr = 'Firebase: ' + e.message; });
}
const roverFresh = () => rover.online && Date.now() - (rover._t || 0) < 15000;

function localBase() {
  if (C.local && C.local.sameOrigin) return location.origin;
  const h = qs.get('host') || S.host || (C.local && C.local.host);
  const mixedOk = location.protocol === 'http:' || !!bridge;   // halaman https biasa tidak boleh memuat http lokal
  if (!mixedOk) return null;
  if (h) return 'http://' + h.replace(/^https?:\/\//, '');
  if (bridge) { try { const m = JSON.parse(bridge.localHosts() || '{}'); if (m[roverId]) return 'http://' + m[roverId]; } catch (e) {} }
  if (rover.ip) return `http://${rover.ip}:${rover.port || 8080}`;
  return null;
}

// ---------- pesan dari rover ----------
function onMsg(o) {
  if (!o || typeof o !== 'object') return;
  if (o.type === 'pong') { rtt = Math.round(performance.now() - o.t); return; }
  if (o.type === 'tel') onTel(o);
}

// ---------- transport LOKAL ----------
class LocalT {
  constructor(base) { this.base = base; this.label = 'Lokal'; this.k = 'k=' + roverId; }
  start() {
    img.style.display = 'block'; video.style.display = 'none';
    img.crossOrigin = 'anonymous';
    img.src = `${this.base}/stream?${this.k}&t=${Date.now()}`;
    this.timer = setInterval(() => this.poll(), 500);
  }
  async poll() {
    try {
      const r = await fetch(`${this.base}/telemetry?${this.k}`, { cache: 'no-store', signal: AbortSignal.timeout(2500) });
      if (r.status === 403) { fail(this, 'binding phrase tidak cocok dengan HP rover'); return; }
      const j = await r.json();
      if (active !== this) return;
      onMsg(j);
      if (img.naturalWidth > 0) { gotFirst = true; lastFrame = Date.now(); }
    } catch (e) { /* watchdog yang memutuskan */ }
  }
  cmd(o) {
    fetch(`${this.base}/cmd?${this.k}&j=${encodeURIComponent(JSON.stringify(o))}`, { cache: 'no-store' })
      .then((r) => r.json()).then(onMsg).catch(() => {});
  }
  async talkStart() {
    if (!window.isSecureContext) throw new Error('Bicara di mode lokal hanya bisa dari aplikasi viewer Android, atau pakai mode Online');
    this.mic = await navigator.mediaDevices.getUserMedia({ audio: { echoCancellation: true, noiseSuppression: true } });
    const ac = new (window.AudioContext || window.webkitAudioContext)({ sampleRate: 16000 });
    const src = ac.createMediaStreamSource(this.mic);
    const proc = ac.createScriptProcessor(2048, 1, 1);
    const ratio = ac.sampleRate / 16000;
    let chunks = [];
    proc.onaudioprocess = (e) => {
      const f = e.inputBuffer.getChannelData(0);
      const n = Math.floor(f.length / ratio), out = new Int16Array(n);
      for (let i = 0; i < n; i++) { const v = Math.max(-1, Math.min(1, f[Math.floor(i * ratio)])); out[i] = v * 32767; }
      chunks.push(out);
    };
    src.connect(proc); proc.connect(ac.destination);
    this.talkTimer = setInterval(() => {
      if (!chunks.length) return;
      const len = chunks.reduce((a, c) => a + c.length, 0), all = new Int16Array(len);
      let o = 0; chunks.forEach((c) => { all.set(c, o); o += c.length; }); chunks = [];
      fetch(`${this.base}/talk?${this.k}`, { method: 'POST', body: all.buffer }).catch(() => {});
    }, 200);
    this.ac = ac;
  }
  talkStop() {
    clearInterval(this.talkTimer);
    if (this.mic) this.mic.getTracks().forEach((t) => t.stop());
    if (this.ac) this.ac.close().catch(() => {});
    this.mic = null; this.ac = null;
  }
  async listenStart() {
    this.listenStop();
    const ac = new (window.AudioContext || window.webkitAudioContext)();
    await ac.resume();
    const ctrl = new AbortController();
    this.lac = ac; this.lctrl = ctrl;
    let r = null;
    for (let i = 0; i < 3 && !r; i++) {   // rover butuh sesaat untuk menyalakan mic
      const res = await fetch(`${this.base}/listen?${this.k}`, { signal: ctrl.signal, cache: 'no-store' });
      if (res.ok) r = res; else await new Promise((ok) => setTimeout(ok, 600));
    }
    if (!r) throw new Error('Mic live di HP rover mati atau izin mikrofon belum diberikan');
    const reader = r.body.getReader();
    let next = 0, carry = null;
    (async () => {
      try {
        for (;;) {
          const { value, done } = await reader.read();
          if (done || this.lac !== ac) break;
          let bytes = value;
          if (carry) { const m = new Uint8Array(carry.length + bytes.length); m.set(carry); m.set(bytes, carry.length); bytes = m; carry = null; }
          const even = bytes.length - (bytes.length % 2);
          if (even < bytes.length) carry = bytes.slice(even);
          const n = even / 2;
          if (!n) continue;
          const dv = new DataView(bytes.buffer, bytes.byteOffset, even);
          const buf = ac.createBuffer(1, n, 16000), ch = buf.getChannelData(0);
          for (let i = 0; i < n; i++) ch[i] = dv.getInt16(i * 2, true) / 32768;
          const src = ac.createBufferSource(); src.buffer = buf; src.connect(ac.destination);
          const now = ac.currentTime;
          if (next < now + 0.05 || next > now + 0.6) next = now + 0.08;   // jaga jeda tetap kecil
          src.start(next); next += buf.duration;
        }
      } catch (e) { /* dihentikan */ }
    })();
  }
  listenStop() {
    if (this.lctrl) this.lctrl.abort();
    if (this.lac) this.lac.close().catch(() => {});
    this.lac = null; this.lctrl = null;
  }
  stop() { this.talkStop(); this.listenStop(); clearInterval(this.timer); img.removeAttribute('src'); img.style.display = 'none'; }
}

// ---------- transport ONLINE (WebRTC) ----------
class OnlineT {
  constructor() { this.label = 'Online'; this.unsubs = []; this.stopped = false; }
  async start() {
    img.style.display = 'none'; video.style.display = 'block';
    try {
      const F = await loadFb();
      if (this.stopped) return;
      this.F = F;
      const sref = F.push(F.ref(F.db, `rovers/${roverId}/sessions`));
      this.sref = sref;
      const pc = new RTCPeerConnection({ iceServers });
      this.pc = pc;
      pc.addTransceiver('video', { direction: 'recvonly' });
      this.audioTr = pc.addTransceiver('audio', { direction: 'sendrecv' });
      this.dc = pc.createDataChannel('ctl');
      this.dc.onmessage = (e) => { try { onMsg(JSON.parse(e.data)); } catch (x) {} };
      pc.ontrack = (e) => {
        if (e.track.kind === 'video') { video.srcObject = e.streams[0] || new MediaStream([e.track]); video.play().catch(() => {}); }
        else if (e.track.kind === 'audio') { roverAudio.srcObject = new MediaStream([e.track]); roverAudio.muted = !listenOn; if (listenOn) roverAudio.play().catch(() => {}); }
      };
      pc.onconnectionstatechange = () => { if (pc.connectionState === 'failed') fail(this, 'WebRTC gagal tersambung (di 4G biasanya perlu TURN)'); };
      let offerWritten = false, remoteSet = false;
      const localPending = [], remotePending = [];
      const pushVc = (c) => F.push(F.child(sref, 'vc'), c);
      pc.onicecandidate = (e) => {
        if (!e.candidate) return;
        const c = { candidate: e.candidate.candidate, sdpMid: e.candidate.sdpMid || '0', sdpMLineIndex: e.candidate.sdpMLineIndex || 0 };
        offerWritten ? pushVc(c) : localPending.push(c);
      };
      const offer = await pc.createOffer();
      await pc.setLocalDescription(offer);
      if (this.stopped) return;
      F.onDisconnect(sref).remove();
      await F.update(sref, { offer: { type: 'offer', sdp: offer.sdp }, ts: F.serverTimestamp() });
      offerWritten = true;
      localPending.splice(0).forEach(pushVc);
      this.unsubs.push(F.onValue(F.child(sref, 'answer'), async (s) => {
        const v = s.val();
        if (!v || pc.currentRemoteDescription || this.stopped) return;
        try {
          await pc.setRemoteDescription({ type: 'answer', sdp: v.sdp });
          remoteSet = true;
          remotePending.splice(0).forEach((c) => pc.addIceCandidate(c).catch(() => {}));
        } catch (e) { fail(this, 'answer: ' + e.message); }
      }));
      this.unsubs.push(F.onChildAdded(F.child(sref, 'cc'), (s) => {
        const c = s.val();
        if (!c || !c.candidate) return;
        remoteSet ? pc.addIceCandidate(c).catch(() => {}) : remotePending.push(c);
      }));
      this.unsubs.push(F.onValue(F.child(sref, 'error'), (s) => { if (s.val()) fail(this, 'rover: ' + s.val()); }));
      let lastDecoded = 0;
      this.timer = setInterval(async () => {
        if (!this.pc) return;
        this.pc.getReceivers().forEach((r) => {
          const target = tel.lowLat ? 0 : null;
          try { if ('jitterBufferTarget' in r) r.jitterBufferTarget = target; else if ('playoutDelayHint' in r) r.playoutDelayHint = tel.lowLat ? 0 : undefined; } catch (e) {}
        });
        const stats = await this.pc.getStats();
        stats.forEach((r) => {
          if (r.type === 'inbound-rtp' && r.kind === 'video') {
            if (r.framesPerSecond !== undefined) onlineFps = r.framesPerSecond;
            if (r.framesDecoded > lastDecoded) { lastDecoded = r.framesDecoded; if (active === this) { gotFirst = true; lastFrame = Date.now(); } }
          }
        });
      }, 1000);
    } catch (e) { fail(this, e.message); }
  }
  cmd(o) { if (this.dc && this.dc.readyState === 'open') this.dc.send(JSON.stringify(o)); }
  async listenStart() { roverAudio.muted = false; roverAudio.play().catch(() => {}); }
  listenStop() { roverAudio.muted = true; }
  async talkStart() {
    this.mic = await navigator.mediaDevices.getUserMedia({ audio: { echoCancellation: true, noiseSuppression: true } });
    await this.audioTr.sender.replaceTrack(this.mic.getAudioTracks()[0]);
  }
  talkStop() {
    if (this.audioTr) this.audioTr.sender.replaceTrack(null).catch(() => {});
    if (this.mic) this.mic.getTracks().forEach((t) => t.stop());
    this.mic = null;
  }
  stop() {
    this.stopped = true;
    this.talkStop();
    clearInterval(this.timer);
    this.unsubs.forEach((u) => u());
    if (this.F && this.sref) { this.F.onDisconnect(this.sref).cancel(); this.F.remove(this.sref).catch(() => {}); }
    if (this.pc) this.pc.close();
    this.pc = null; onlineFps = null;
    video.srcObject = null; video.style.display = 'none';
    roverAudio.srcObject = null;
  }
}

// ---------- transport BLUETOOTH (hanya di aplikasi Android) ----------
class BtT {
  constructor() { this.label = 'Bluetooth'; this.frames = 0; }
  start() {
    img.style.display = 'block'; video.style.display = 'none';
    img.removeAttribute('crossorigin');
    window.__btFrame = (b64) => {
      if (active !== this) return;
      img.src = 'data:image/jpeg;base64,' + b64;
      gotFirst = true; lastFrame = Date.now(); this.frames++;
    };
    window.__btTel = (o) => { if (active === this) onMsg(o); };
    window.__btState = (s) => { if (active === this && /^error/.test(s)) fail(this, s); };
    bridge.btConnect(bridge.btSelected(), roverId);
  }
  cmd(o) { bridge.btSend(JSON.stringify(o)); }
  async talkStart() { throw new Error('Kirim suara tidak tersedia lewat Bluetooth'); }
  async listenStart() { throw new Error('Dengar suara rover tidak tersedia lewat Bluetooth'); }
  listenStop() {}
  talkStop() {}
  stop() { bridge.btDisconnect(); img.removeAttribute('src'); img.style.display = 'none'; }
}

// ---------- auto switching ----------
const FIRST_TIMEOUT = { local: 6000, online: 20000, bt: 12000 };
function canStart(m) {
  if (!roverId) return false;
  if (m === 'local') return !!localBase();
  if (m === 'online') return !!fbConf;
  if (m === 'bt') return !!(bridge && bridge.btSelected());
  return false;
}
function startMode(m) {
  if (!canStart(m)) return false;
  const t = m === 'local' ? new LocalT(localBase()) : m === 'online' ? new OnlineT() : new BtT();
  active = t; activeMode = m; since = Date.now(); gotFirst = false; rtt = null;
  t.start();
  if (talkOn) startTalk();
  if (listenOn) setTimeout(startListen, 1500);
  return true;
}
function stopActive() { if (active) active.stop(); active = null; activeMode = null; gotFirst = false; }
function fail(t, reason) {
  if (active !== t) return;
  const m = activeMode;
  stopActive();
  lastErr = `${m}: ${reason}`;
  cooldown[m] = Date.now() + (selection === 'auto' ? 8000 : 3000);
}
function cmd(o) { if (active) active.cmd(o); else toast('Belum tersambung ke rover'); }

function tick() {
  const now = Date.now();
  if (fbConf && roverId && !watching && now - lastWatchTry > 15000) watchRover();
  if (!active) {
    const order = selection === 'auto' ? ['local', 'online', 'bt'] : [selection];
    for (const m of order) { if ((cooldown[m] || 0) > now) continue; if (startMode(m)) break; }
  } else {
    const limit = gotFirst ? 7000 : FIRST_TIMEOUT[activeMode];
    const ref = gotFirst ? lastFrame : since;
    if (now - ref > limit) fail(active, gotFirst ? 'stream terhenti' : 'tidak ada gambar (timeout)');
    else if (selection === 'auto' && activeMode !== 'local' && gotFirst && localBase() && now - lastProbe > 10000) {
      lastProbe = now;
      const cur = active, base = localBase();
      fetch(`${base}/status?k=${roverId}`, { cache: 'no-store', signal: AbortSignal.timeout(1500) })
        .then((r) => { if (r.ok && active === cur) { stopActive(); startMode('local'); } }).catch(() => {});
    } else if (selection === 'auto' && activeMode === 'bt' && roverFresh() && now - lastProbe > 60000) {
      lastProbe = now; stopActive(); startMode('online');
    }
  }
  renderStatus();
}
setInterval(() => { if (active && gotFirst) active.cmd({ c: 'ping', t: performance.now() }); }, 2000);

// ---------- HUD: status, baterai, rekam ----------
function renderStatus() {
  const l = [];
  const where = active ? `${active.label} ${gotFirst ? '' : '(menghubungkan...)'}` : 'mencari jalur...';
  l.push(`${selection.toUpperCase()} > ${where}`);
  if (gotFirst) {
    const fps = activeMode === 'online' && onlineFps != null ? onlineFps : (activeMode === 'bt' ? null : tel.fps);
    const parts = [];
    if (fps != null) parts.push(`${Math.round(fps)} fps`);
    if (showLat && rtt != null) parts.push(`RTT ${rtt} ms`);
    if (tel.adaptive !== undefined) parts.push(`adaptif ${tel.adaptive ? 'ON' : 'OFF'}`);
    if (parts.length) l.push(parts.join(' | '));
  }
  if (tel.lat !== undefined) l.push(`GPS ${tel.sats || 0} sat +-${Math.round(tel.acc)} m | ${((tel.spd || 0) * 3.6).toFixed(1)} km/j | Alt ${tel.altRel !== undefined ? (tel.altRel >= 0 ? '+' : '') + tel.altRel.toFixed(1) + ' m' : '-'}`);
  if (tel.lowLat) l.push('LOW LATENCY');
  if (!roverId) l.push('Binding phrase belum diisi');
  if (!fbConf) l.push('Firebase belum diatur: mode online nonaktif');
  if (location.protocol === 'https:' && !bridge && rover.ip) l.push(`Satu WiFi? Mode lokal: buka http://${rover.ip}:${rover.port || 8080}`);
  if (lastErr) l.push('Gagal: ' + lastErr);
  statusEl.textContent = l.join('\n');
}

let warned = {};
function renderBat() {
  const p = $('batPanel');
  if (!showBat || tel.bat === undefined) { p.classList.add('hidden'); return; }
  p.classList.remove('hidden');
  const bc = tel.bat <= 10 ? 'bad' : tel.bat <= 20 ? 'warn' : '';
  const tc = tel.temp >= 46 ? 'bad' : tel.temp >= 42 ? 'warn' : '';
  const th = ['normal', 'ringan', 'sedang', 'berat', 'kritis', 'darurat', 'shutdown'][tel.thermal] || '';
  p.innerHTML = `HP rover<br><span class="${bc}">Baterai ${tel.bat}%${tel.chg ? ' (cas)' : ''}</span><br>` +
    `<span class="${tc}">Suhu ${tel.temp} &deg;C</span>` + (th ? `<br><span class="${tel.thermal >= 3 ? 'bad' : ''}">Panas: ${th}</span>` : '');
  if (tc === 'bad' && !warned.t) { warned.t = 1; toast('PERINGATAN: HP rover terlalu panas', 5000); }
  if (bc === 'bad' && !warned.b) { warned.b = 1; toast('PERINGATAN: baterai HP rover hampir habis', 5000); }
}

function onTel(t) {
  tel = t;
  if (t.msgId && t.msgId !== lastMsgId) { if (lastMsgId) toast(t.msg, 4000); lastMsgId = t.msgId; }
  $('recInd').classList.toggle('hidden', !t.rec);
  if (t.rec) { const s = t.recSec || 0; $('recTime').textContent = `${String(Math.floor(s / 60)).padStart(2, '0')}:${String(s % 60).padStart(2, '0')}`; }
  $('bRec').classList.toggle('rec', !!t.rec); $('bRec').textContent = t.rec ? 'Stop rekam' : 'Rekam';
  $('bFlash').classList.toggle('on', !!t.flash);
  if (document.activeElement !== $('tAdaptive')) $('tAdaptive').checked = !!t.adaptive;
  if (document.activeElement !== $('tBg')) $('tBg').checked = !!t.bg;
  for (const [id, k] of [['tDet', 'det'], ['tRecDet', 'recDet'], ['tRecHud', 'recHud'], ['tRecMic', 'recMic'], ['tMicLive', 'micLive']])
    if (document.activeElement !== $(id) && t[k] !== undefined) $(id).checked = !!t[k];
  drawRoverDets();
  if (t.zoom !== undefined) $('zoomLbl').textContent = t.zoom.toFixed(1) + 'x';
  $('bWide').classList.toggle('on', !!t.wide);
  if (document.activeElement !== $('sRecQ') && t.recQ) $('sRecQ').value = t.recQ;
  if (document.activeElement !== $('tLowLat') && t.lowLat !== undefined) $('tLowLat').checked = !!t.lowLat;
  if (t.hdg !== undefined) heading = t.hdg;
  if (t.lat !== undefined) onGps(t.lat, t.lon, t.acc);
  renderBat();
}

// ---------- kompas gaya PUBG ----------
const cv = $('compass'), cx = cv.getContext('2d');
let heading = null, shownHdg = 0;
function drawCompass() {
  const dpr = window.devicePixelRatio || 1;
  const W = cv.clientWidth * dpr, H = cv.clientHeight * dpr;
  if (cv.width !== W || cv.height !== H) { cv.width = W; cv.height = H; }
  cx.clearRect(0, 0, W, H);
  if (heading !== null) {
    let d = ((heading - shownHdg + 540) % 360) - 180;       // animasi halus
    shownHdg = (shownHdg + d * 0.25 + 360) % 360;
  }
  const h = shownHdg, span = 150, ppd = W / span;
  cx.textAlign = 'center'; cx.textBaseline = 'top';
  cx.shadowColor = '#000'; cx.shadowBlur = 3 * dpr;
  for (let a = Math.floor(h - span / 2); a <= h + span / 2; a++) {
    const dd = ((a % 360) + 360) % 360;
    if (dd % 5) continue;
    const x = W / 2 + (a - h) * ppd;
    const fade = 1 - Math.abs(a - h) / (span / 2);
    cx.globalAlpha = Math.max(0.15, fade);
    cx.strokeStyle = '#fff'; cx.fillStyle = '#fff';
    const big = dd % 15 === 0;
    cx.lineWidth = (big ? 2 : 1) * dpr;
    cx.beginPath(); cx.moveTo(x, 0); cx.lineTo(x, (big ? 9 : 5) * dpr); cx.stroke();
    if (dd % 45 === 0) {
      const lab = { 0: 'U', 45: 'TL', 90: 'T', 135: 'TG', 180: 'S', 225: 'BD', 270: 'B', 315: 'BL' }[dd];
      cx.font = `700 ${15 * dpr}px system-ui`; cx.fillStyle = dd === 0 ? '#ffd54f' : '#fff';
      cx.fillText(lab, x, 11 * dpr);
    } else if (big) {
      cx.font = `${11 * dpr}px system-ui`; cx.fillText(String(dd), x, 12 * dpr);
    }
  }
  cx.globalAlpha = 1;
  // penanda arah Home
  const hb = homeBearing();
  if (hb !== null) {
    let rel = ((hb - h + 540) % 360) - 180;
    const x = W / 2 + Math.max(-span / 2, Math.min(span / 2, rel)) * ppd;
    cx.fillStyle = '#ffd54f';
    cx.beginPath(); cx.moveTo(x, 0); cx.lineTo(x - 5 * dpr, 7 * dpr); cx.lineTo(x + 5 * dpr, 7 * dpr); cx.closePath(); cx.fill();
  }
  // segitiga tengah
  cx.fillStyle = '#fff';
  cx.beginPath(); cx.moveTo(W / 2, H - 1); cx.lineTo(W / 2 - 6 * dpr, H - 8 * dpr); cx.lineTo(W / 2 + 6 * dpr, H - 8 * dpr); cx.closePath(); cx.fill();
  $('hdgBox').textContent = heading === null ? '---' : String(Math.round(h) % 360).padStart(3, '0');
  requestAnimationFrame(drawCompass);
}
requestAnimationFrame(drawCompass);

// ---------- minimap gaya PUBG ----------
let map = null, roverMarker = null, trail = null, homeMarker = null, home = S.home || null, follow = true, lastPt = null, layerIdx = 0, layers = [];
const ARROW = '<svg viewBox="0 0 26 26"><path d="M13 2 L22 23 L13 18 L4 23 Z" fill="#ffd54f" stroke="#000" stroke-width="1.5"/></svg>';
function initMap() {
  if (!window.L) { $('noGps').textContent = 'Peta tidak tersedia'; return; }
  map = L.map('map', { zoomControl: false, attributionControl: true }).setView([-5.36, 105.31], 17);
  layers = [
    L.tileLayer('https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}', { maxZoom: 19, attribution: 'Esri' }),
    L.tileLayer('https://{s}.basemaps.cartocdn.com/dark_all/{z}/{x}/{y}{r}.png', { maxZoom: 19, attribution: 'OSM, CARTO' }),
    L.tileLayer('https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png', { maxZoom: 19, attribution: 'OpenStreetMap' }),
  ];
  layers[layerIdx].addTo(map);
  trail = L.polyline([], { color: '#ffd54f', weight: 3, opacity: 0.8 }).addTo(map);
  roverMarker = L.marker([0, 0], { icon: L.divIcon({ className: 'rover-arrow', html: ARROW, iconSize: [26, 26] }) });
  map.on('dragstart', () => { follow = false; $('mapFollow').classList.remove('on'); });
  if (home) setHome(home.lat, home.lon, false);
}
function onGps(lat, lon, acc) {
  if (!map) return;
  $('noGps').classList.add('hidden');
  if (!map.hasLayer(roverMarker)) { roverMarker.addTo(map); map.setView([lat, lon], 18); }
  roverMarker.setLatLng([lat, lon]);
  const el = roverMarker.getElement();
  if (el && heading !== null) el.querySelector('svg').style.transform = `rotate(${heading}deg)`;
  if (!lastPt || dist(lastPt, { lat, lon }) > 1.5) { trail.addLatLng([lat, lon]); lastPt = { lat, lon }; const ll = trail.getLatLngs(); if (ll.length > 3000) trail.setLatLngs(ll.slice(-2000)); }
  if (follow) map.panTo([lat, lon], { animate: false });
  if (!home) setHome(lat, lon, false);
  const hd = home ? dist(home, { lat, lon }) : null;
  $('homeInfo').textContent = hd === null ? '' : `Home ${hd < 1000 ? Math.round(hd) + ' m' : (hd / 1000).toFixed(2) + ' km'}`;
}
function setHome(lat, lon, saveIt = true) {
  home = { lat, lon };
  if (saveIt) { S.home = home; saveS(); toast('Home diset ke posisi rover sekarang'); }
  if (!map) return;
  if (!homeMarker) homeMarker = L.circleMarker([lat, lon], { radius: 6, color: '#000', weight: 2, fillColor: '#ffd54f', fillOpacity: 1 }).addTo(map).bindTooltip('Home');
  else homeMarker.setLatLng([lat, lon]);
}
function dist(a, b) {
  const R = 6371000, toR = Math.PI / 180;
  const dLat = (b.lat - a.lat) * toR, dLon = (b.lon - a.lon) * toR;
  const x = Math.sin(dLat / 2) ** 2 + Math.cos(a.lat * toR) * Math.cos(b.lat * toR) * Math.sin(dLon / 2) ** 2;
  return 2 * R * Math.asin(Math.sqrt(x));
}
function homeBearing() {
  if (!home || tel.lat === undefined) return null;
  if (dist(home, { lat: tel.lat, lon: tel.lon }) < 3) return null;
  const toR = Math.PI / 180, f1 = tel.lat * toR, f2 = home.lat * toR, dl = (home.lon - tel.lon) * toR;
  const y = Math.sin(dl) * Math.cos(f2), x = Math.cos(f1) * Math.sin(f2) - Math.sin(f1) * Math.cos(f2) * Math.cos(dl);
  return (Math.atan2(y, x) / toR + 360) % 360;
}
$('mapFollow').onclick = () => { follow = !follow; $('mapFollow').classList.toggle('on', follow); if (follow && lastPt) map.panTo([lastPt.lat, lastPt.lon]); };
$('mapLayer').onclick = () => { if (!map) return; map.removeLayer(layers[layerIdx]); layerIdx = (layerIdx + 1) % layers.length; layers[layerIdx].addTo(map); };
$('mapHome').onclick = () => { if (tel.lat === undefined) return toast('GPS rover belum ada'); setHome(tel.lat, tel.lon); };
$('mapSize').onclick = () => { $('mapBox').classList.toggle('big'); setTimeout(() => map && map.invalidateSize(), 250); };
document.addEventListener('keydown', (e) => { if ((e.key === 'm' || e.key === 'M') && document.activeElement.tagName !== 'INPUT' && document.activeElement.tagName !== 'TEXTAREA') $('mapSize').onclick(); });
initMap();

// ---------- deteksi objek (di viewer, tidak mengontrol rover) ----------
let detOn = false, detModel = null, detBusy = false;
const detCv = $('det'), dcx = detCv.getContext('2d');
const LABEL = { person: 'orang', car: 'mobil', motorcycle: 'motor', bicycle: 'sepeda', truck: 'truk', bus: 'bus', dog: 'anjing', cat: 'kucing',
  bird: 'burung', bottle: 'botol', chair: 'kursi', cow: 'sapi', 'cell phone': 'HP', backpack: 'tas', umbrella: 'payung', 'potted plant': 'tanaman' };
function loadScript(src) { return new Promise((ok, no) => { const s = document.createElement('script'); s.src = src; s.onload = ok; s.onerror = () => no(new Error('gagal memuat ' + src)); document.head.appendChild(s); }); }
async function toggleDet() {
  detOn = !detOn;
  $('bDet').classList.toggle('on', detOn);
  $('detInfo').classList.toggle('hidden', !detOn);
  dcx.clearRect(0, 0, detCv.width, detCv.height);
  if (!detOn) return;
  if (!detModel) {
    $('detInfo').textContent = 'Memuat model deteksi (butuh internet)...';
    try {
      if (!window.tf) await loadScript('https://cdn.jsdelivr.net/npm/@tensorflow/tfjs@4.22.0/dist/tf.min.js');
      if (!window.cocoSsd) await loadScript('https://cdn.jsdelivr.net/npm/@tensorflow-models/coco-ssd@2.2.3/dist/coco-ssd.min.js');
      detModel = await cocoSsd.load({ base: 'lite_mobilenet_v2' });
    } catch (e) { toast('Deteksi gagal dimuat: ' + e.message, 5000); detOn = false; $('bDet').classList.remove('on'); $('detInfo').classList.add('hidden'); return; }
  }
  detLoop();
}
async function detLoop() {
  if (!detOn) return;
  const src = video.style.display === 'block' ? video : img;
  const sw = src.videoWidth || src.naturalWidth, sh = src.videoHeight || src.naturalHeight;
  if (sw && sh && !detBusy) {
    detBusy = true;
    try {
      const preds = await detModel.detect(src, 20, 0.5);
      const dpr = window.devicePixelRatio || 1;
      const W = detCv.clientWidth * dpr, H = detCv.clientHeight * dpr;
      detCv.width = W; detCv.height = H;
      const sc = Math.min(W / sw, H / sh), ox = (W - sw * sc) / 2, oy = (H - sh * sc) / 2;
      let people = 0, other = 0;
      dcx.lineWidth = 2 * dpr; dcx.font = `600 ${13 * dpr}px system-ui`; dcx.textBaseline = 'bottom';
      for (const p of preds) {
        const [x, y, w, h] = p.bbox;
        const isP = p.class === 'person';
        isP ? people++ : other++;
        dcx.strokeStyle = isP ? '#ff3b3b' : '#ffd54f';
        dcx.strokeRect(ox + x * sc, oy + y * sc, w * sc, h * sc);
        const t = `${LABEL[p.class] || p.class} ${Math.round(p.score * 100)}%`;
        dcx.fillStyle = dcx.strokeStyle;
        const tw = dcx.measureText(t).width + 6 * dpr;
        dcx.fillRect(ox + x * sc, oy + y * sc - 17 * dpr, tw, 17 * dpr);
        dcx.fillStyle = '#000'; dcx.fillText(t, ox + x * sc + 3 * dpr, oy + y * sc - 2 * dpr);
      }
      $('detInfo').textContent = `Orang: ${people} | Objek lain: ${other}`;
    } catch (e) { $('detInfo').textContent = 'Deteksi: ' + e.message; }
    detBusy = false;
  }
  setTimeout(detLoop, 200);
}

// kotak deteksi dari HP rover (jalan walau tanpa internet). Dipakai saat deteksi di viewer OFF.
function drawRoverDets() {
  if (detOn) return;
  const list = (tel.det && tel.dets) ? tel.dets : [];
  const src = video.style.display === 'block' ? video : img;
  const sw = src.videoWidth || src.naturalWidth, sh = src.videoHeight || src.naturalHeight;
  const dpr = window.devicePixelRatio || 1;
  const W = detCv.clientWidth * dpr, H = detCv.clientHeight * dpr;
  if (detCv.width !== W || detCv.height !== H) { detCv.width = W; detCv.height = H; }
  dcx.clearRect(0, 0, W, H);
  if (!list.length || !sw) { if (!detOn) $('detInfo').classList.add('hidden'); return; }
  const sc = Math.min(W / sw, H / sh), ox = (W - sw * sc) / 2, oy = (H - sh * sc) / 2;
  dcx.lineWidth = 2 * dpr; dcx.font = `600 ${13 * dpr}px system-ui`; dcx.textBaseline = 'bottom';
  let people = 0;
  for (const d of list) {
    const isP = d.l === 'orang'; if (isP) people++;
    const x = ox + d.x * sw * sc, y = oy + d.y * sh * sc, w = d.w * sw * sc, h = d.h * sh * sc;
    dcx.strokeStyle = isP ? '#ff3b3b' : '#ffd54f';
    dcx.strokeRect(x, y, w, h);
    const t = `${d.l} ${d.s}%`, tw = dcx.measureText(t).width + 6 * dpr;
    dcx.fillStyle = dcx.strokeStyle; dcx.fillRect(x, y - 17 * dpr, tw, 17 * dpr);
    dcx.fillStyle = '#000'; dcx.fillText(t, x + 3 * dpr, y - 2 * dpr);
  }
  $('detInfo').classList.remove('hidden');
  $('detInfo').textContent = `Deteksi HP rover | Orang: ${people} | Objek lain: ${list.length - people}`;
}

// ---------- dengar suara rover ----------
let listenOn = false;
async function startListen() {
  if (!active) return;
  try { await active.listenStart(); toast('Mendengarkan suara sekitar rover'); }
  catch (e) { listenOn = false; renderListen(); toast(e.message, 5000); }
}
function renderListen() { $('bListen').classList.toggle('on', listenOn); $('bListen').textContent = listenOn ? 'Dengar ON' : 'Dengar'; }
function setListen(on) {
  listenOn = on; renderListen();
  cmd({ c: 'micLive', v: on });
  if (on) {
    if (tel.micPerm === false) toast('Izin mikrofon HP rover belum diberikan', 5000);
    setTimeout(startListen, 500);
  } else if (active) active.listenStop();
}
$('bListen').onclick = () => setListen(!listenOn);

// ---------- kirim suara ----------
let talkOn = false;
async function startTalk() {
  if (!active) return;
  try { await active.talkStart(); toast('Mikrofon aktif, suara dikirim ke rover'); }
  catch (e) { talkOn = false; $('bTalk').classList.remove('on'); toast(e.message, 5000); }
}
$('bTalk').onclick = () => {
  talkOn = !talkOn;
  $('bTalk').classList.toggle('on', talkOn);
  $('bTalk').textContent = talkOn ? 'Bicara ON' : 'Bicara';
  if (talkOn) startTalk(); else if (active) active.talkStop();
};

// ---------- tombol ----------
$('bPhoto').onclick = () => { cmd({ c: 'photo' }); toast('Mengambil foto di HP rover...'); };
$('bRec').onclick = () => cmd({ c: 'rec', v: !tel.rec });
$('bFlash').onclick = () => cmd({ c: 'flash', v: !tel.flash });
$('bDet').onclick = toggleDet;
$('bFs').onclick = () => (document.fullscreenElement ? document.exitFullscreen() : document.documentElement.requestFullscreen()).catch(() => {});
$('bSnap').onclick = () => {
  const src = video.style.display === 'block' ? video : img;
  const w = src.videoWidth || src.naturalWidth, h = src.videoHeight || src.naturalHeight;
  if (!w) return toast('Belum ada gambar');
  const c = document.createElement('canvas'); c.width = w; c.height = h;
  try { c.getContext('2d').drawImage(src, 0, 0); const a = document.createElement('a'); a.href = c.toDataURL('image/jpeg', 0.92); a.download = `rover-${Date.now()}.jpg`; a.click(); }
  catch (e) { toast('Tidak bisa menyimpan gambar: ' + e.message); }
};
$('tAdaptive').onchange = (e) => cmd({ c: 'adaptive', v: e.target.checked });
$('tBg').onchange = (e) => cmd({ c: 'bg', v: e.target.checked });
for (const [id, k] of [['tDet', 'det'], ['tRecDet', 'recDet'], ['tRecHud', 'recHud'], ['tRecMic', 'recMic']])
  $(id).onchange = (e) => cmd({ c: k, v: e.target.checked });
$('tMicLive').onchange = (e) => setListen(e.target.checked);
$('tLowLat').onchange = (e) => cmd({ c: 'lowLat', v: e.target.checked });
$('sRecQ').onchange = (e) => cmd({ c: 'recQ', v: e.target.value });
$('sAltZero').onclick = () => cmd({ c: 'altZero' });

// zoom dan lensa wide
function zoomStep(f) {
  const z = tel.zoom || 1, lo = tel.zmin || 1, hi = tel.zmax || 1;
  const nz = Math.max(lo, Math.min(hi, Math.round(z * f * 10) / 10));
  cmd({ c: 'zoom', v: nz }); $('zoomLbl').textContent = nz.toFixed(1) + 'x';
}
$('bZoomIn').onclick = () => zoomStep(1.25);
$('bZoomOut').onclick = () => zoomStep(0.8);
$('bWide').onclick = () => cmd({ c: 'wide', v: !tel.wide });

// kunci rotasi: aplikasi Android lewat jembatan, browser lewat Screen Orientation API (perlu layar penuh)
let rotLocked = false;
if (bridge || (screen.orientation && screen.orientation.lock)) $('bRot').classList.remove('hidden');
$('bRot').onclick = async () => {
  rotLocked = !rotLocked;
  try {
    if (bridge) bridge.rotLock(rotLocked);
    else if (rotLocked) { if (!document.fullscreenElement) await document.documentElement.requestFullscreen(); await screen.orientation.lock(screen.orientation.type); }
    else screen.orientation.unlock();
  } catch (e) { rotLocked = false; toast('Browser ini tidak mendukung kunci rotasi'); }
  $('bRot').textContent = rotLocked ? 'Rotasi: KUNCI' : 'Rotasi: AUTO';
  $('bRot').classList.toggle('on', rotLocked);
};

// ---------- panel pengaturan ----------
function openPanel() {
  $('sPhrase').value = phrase; $('sMode').value = selection; $('sHost').value = S.host || '';
  $('sFb').value = S.firebaseText || ''; $('sTurnUrl').value = S.turnUrl || ''; $('sTurnUser').value = S.turnUser || ''; $('sTurnPass').value = S.turnPass || '';
  $('tBat').checked = showBat; $('tLat').checked = showLat;
  $('btRow').classList.toggle('hidden', !bridge);
  [...$('sMode').options].forEach((o) => { if (o.value === 'bt') o.disabled = !bridge; });
  $('sBtName').textContent = bridge ? (bridge.btSelectedName() || 'belum dipilih') : '';
  $('sInfo').textContent = `ID binding: ${roverId || '-'} | Firebase: ${fbConf ? 'siap' : 'belum diatur'}${S.firebaseText ? ' (dari pengaturan ini)' : ''}`;
  $('panel').classList.remove('hidden');
}
$('bSet').onclick = openPanel;
$('sClose').onclick = () => $('panel').classList.add('hidden');
$('sBtPick').onclick = () => bridge && bridge.pickBt();
window.__btPicked = (name) => { $('sBtName').textContent = name; cooldown.bt = 0; };
$('sSave').onclick = () => {
  const fb = $('sFb').value.trim();
  if (fb && !parseFb(fb)) return toast('Config Firebase tidak lengkap (butuh apiKey dan databaseURL)', 4000);
  S.phrase = $('sPhrase').value.trim(); S.mode = $('sMode').value; S.host = $('sHost').value.trim();
  S.firebaseText = fb; S.turnUrl = $('sTurnUrl').value.trim(); S.turnUser = $('sTurnUser').value.trim(); S.turnPass = $('sTurnPass').value;
  S.showBat = $('tBat').checked; S.showLat = $('tLat').checked;
  if (S.phrase !== phrase) delete S.home;
  saveS();
  if (bridge) bridge.savePhrase(S.phrase);
  location.reload();
};

// ---------- gerbang binding ----------
if (!roverId) {
  $('gate').classList.remove('hidden');
  $('gOk').onclick = () => {
    const v = $('gPhrase').value.trim();
    if (!v) return;
    S.phrase = v; saveS();
    if (bridge) bridge.savePhrase(v);
    location.reload();
  };
}

$('stage').onclick = () => { if (!$('panel').classList.contains('hidden')) $('panel').classList.add('hidden'); };
setInterval(tick, 1000);
tick();
