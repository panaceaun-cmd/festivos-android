// Gives the page the same window.AndroidBridge it uses on Android, backed by the Windows app (main.js).
'use strict';
const { contextBridge, ipcRenderer } = require('electron');

const post = (m, ...a) => ipcRenderer.send('bridge', m, a);
const sync = m => ipcRenderer.sendSync('bridge-sync', m);

// "One-click voice reminder": records from the microphone, stops by itself after a pause,
// and the Windows app turns the speech into text offline (whisper.cpp, see main.js).
let voice = null;   // {stop(send)} while recording

function voiceOverlay(prompt) {
  const old = document.getElementById('__winVoice');
  if (old) old.remove();
  const box = document.createElement('div');
  box.id = '__winVoice';
  box.style.cssText = 'position:fixed;inset:0;z-index:99999;background:rgba(0,0,0,.45);display:flex;align-items:center;justify-content:center;padding:16px;';
  box.innerHTML = '<style>@keyframes vbPulse{0%,100%{transform:scale(1)}50%{transform:scale(1.15)}} @keyframes vbSpin{to{transform:rotate(360deg)}}</style>'
    + '<div style="background:var(--card,#fff);color:var(--ink,#1a1a1a);border-radius:18px;padding:20px 18px 14px;width:100%;max-width:420px;box-shadow:0 10px 40px rgba(0,0,0,.3);font-family:inherit;text-align:center">'
    + '<div class="vb-mic" style="font-size:3rem;animation:vbPulse 1s ease-in-out infinite">🎤</div>'
    + '<div class="vb-prompt" style="font-weight:700;margin:8px 0 12px"></div>'
    + '<div style="height:10px;border-radius:6px;background:rgba(127,127,127,.25);overflow:hidden"><div class="vb-level" style="height:100%;width:0;background:#c60b1e;transition:width .08s"></div></div>'
    + '<div class="vb-busy" style="display:none;margin:6px auto 0;width:34px;height:34px;border-radius:50%;border:4px solid rgba(127,127,127,.3);border-top-color:#c60b1e;animation:vbSpin .8s linear infinite"></div>'
    + '<div style="display:flex;gap:10px;margin-top:16px">'
    + '<button class="vb-no" style="flex:1;padding:12px;border-radius:12px;border:1px solid #ccc;background:none;color:inherit;font-size:1.2rem;cursor:pointer">✕</button>'
    + '<button class="vb-ok" style="flex:1;padding:12px;border-radius:12px;border:none;background:#c60b1e;color:#fff;font-size:1.3rem;font-weight:700;cursor:pointer">✓</button>'
    + '</div></div>';
  box.querySelector('.vb-prompt').textContent = prompt || '';
  document.body.appendChild(box);
  return box;
}

function closeVoice() {
  const box = document.getElementById('__winVoice');
  if (box) box.remove();
}

// 16-bit mono WAV at 16 kHz (what the recognizer wants) from the recorded float samples
function toWav16k(chunks, rate) {
  const len = chunks.reduce((n, c) => n + c.length, 0);
  const all = new Float32Array(len);
  let o = 0;
  for (const c of chunks) { all.set(c, o); o += c.length; }
  const outLen = Math.floor(len * 16000 / rate);
  const pcm = new Int16Array(outLen);
  for (let i = 0; i < outLen; i++) {
    const x = i * rate / 16000, i0 = Math.floor(x), f = x - i0;
    const v = (all[i0] || 0) * (1 - f) + (all[i0 + 1] || 0) * f;
    pcm[i] = Math.max(-1, Math.min(1, v)) * 32767;
  }
  const buf = new ArrayBuffer(44 + pcm.length * 2), dv = new DataView(buf);
  const w = (p, s) => { for (let i = 0; i < s.length; i++) dv.setUint8(p + i, s.charCodeAt(i)); };
  w(0, 'RIFF'); dv.setUint32(4, 36 + pcm.length * 2, true); w(8, 'WAVE'); w(12, 'fmt ');
  dv.setUint32(16, 16, true); dv.setUint16(20, 1, true); dv.setUint16(22, 1, true);
  dv.setUint32(24, 16000, true); dv.setUint32(28, 32000, true); dv.setUint16(32, 2, true); dv.setUint16(34, 16, true);
  w(36, 'data'); dv.setUint32(40, pcm.length * 2, true);
  new Int16Array(buf, 44).set(pcm);
  return new Uint8Array(buf);
}

async function startVoice(tag, prompt) {
  if (voice) return;
  const lang = String(tag || 'es').split('-')[0].toLowerCase();
  const box = voiceOverlay(prompt);
  let stream, ctx;
  try {
    stream = await navigator.mediaDevices.getUserMedia({ audio: { channelCount: 1, echoCancellation: true, noiseSuppression: true, autoGainControl: true } });
  } catch (e) {
    closeVoice();
    post('voiceError', 'mic');
    return;
  }
  ctx = new AudioContext();
  const src = ctx.createMediaStreamSource(stream);
  const proc = ctx.createScriptProcessor(4096, 1, 1);
  const frameSec = 4096 / ctx.sampleRate;
  const chunks = [];
  let noise = 0, frames = 0, loudFrames = 0, started = false, silentSec = 0, totalSec = 0, done = false;

  const finish = send => {
    if (done) return;
    done = true;
    voice = null;
    try { proc.disconnect(); src.disconnect(); } catch (e) {}
    stream.getTracks().forEach(t => t.stop());
    ctx.close().catch(() => {});
    if (!send || !started) { closeVoice(); if (send) post('voiceResult', ''); return; }
    box.querySelector('.vb-mic').style.animation = 'none';
    box.querySelector('.vb-level').parentElement.style.display = 'none';
    box.querySelector('.vb-busy').style.display = 'block';
    box.querySelector('.vb-ok').disabled = true;
    post('voiceAudio', lang, toWav16k(chunks, ctx.sampleRate));
  };
  voice = { stop: finish };
  box.querySelector('.vb-ok').onclick = () => finish(true);
  box.querySelector('.vb-no').onclick = () => { finish(false); post('voiceCancel'); };

  proc.onaudioprocess = e => {
    if (done) return;
    const d = e.inputBuffer.getChannelData(0);
    chunks.push(new Float32Array(d));
    let sum = 0;
    for (let i = 0; i < d.length; i++) sum += d[i] * d[i];
    const rms = Math.sqrt(sum / d.length);
    frames++; totalSec += frameSec;
    if (frames <= 4) noise = Math.max(noise, rms);                  // first ~0.3 s: room noise
    const threshold = Math.max(0.012, Math.min(noise, 0.03) * 2.5);  // if speech starts at once, the room is not that loud
    box.querySelector('.vb-level').style.width = Math.min(100, rms / threshold * 40) + '%';
    if (rms > threshold) { loudFrames++; silentSec = 0; if (loudFrames >= 2) started = true; }
    else { loudFrames = 0; if (started) silentSec += frameSec; }
    if (started && silentSec > 1.4) finish(true);                    // pause after speaking: done
    else if (!started && totalSec > 8) finish(true);                 // nothing said
    else if (totalSec > 25) finish(true);                            // long dictation: stop
  };
  src.connect(proc);
  proc.connect(ctx.destination);
}

ipcRenderer.on('voice-done', () => closeVoice());

contextBridge.exposeInMainWorld('__festivosPlatform', 'windows');
contextBridge.exposeInMainWorld('AndroidBridge', {
  hasNativeBridge: () => true,
  scheduleReminder: (...a) => post('scheduleReminder', ...a),
  cancelReminder: (...a) => post('cancelReminder', ...a),
  scheduleCustomReminder: (...a) => post('scheduleCustomReminder', ...a),
  cancelCustomReminder: (...a) => post('cancelCustomReminder', ...a),
  hasContactsPermission: () => !!sync('hasContactsPermission'),
  requestContactsPermission: () => post('requestContactsPermission'),
  getFriendsBirthdays: () => sync('getFriendsBirthdays') || '[]',
  startVoiceInput: () => startVoice('es', ''),
  startVoiceInputLang: (tag, prompt) => startVoice(tag, prompt),
  getSoundSettings: () => sync('getSoundSettings') || '{}',
  useDefaultSound: () => post('useDefaultSound'),
  pickSoundFile: () => post('pickSoundFile'),
  previewSound: () => post('previewSound'),
  setSoundVolume: v => post('setSoundVolume', v)
});

// reminder sound, played by the (possibly hidden) window
let player = null, stopTimer = null;
ipcRenderer.on('play-sound', (e, s) => {
  try {
    if (player) { player.pause(); player = null; }
    clearTimeout(stopTimer);
    player = new Audio(s.url);
    player.volume = Math.max(0, Math.min(1, s.volume));
    player.play().catch(() => {});
    stopTimer = setTimeout(() => { if (player) { player.pause(); player = null; } }, s.maxMs || 8000);
  } catch (err) { /* no audio device */ }
});
