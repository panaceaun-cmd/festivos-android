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

// 16-bit mono WAV at 16 kHz (what the recognizer wants). OfflineAudioContext resamples properly (with filtering),
// which matters for recognition quality: plain sample dropping from 48 kHz garbles consonants.
async function toWav16k(samples, rate) {
  let pcmF = samples;
  if (rate !== 16000) {
    const outLen = Math.max(1, Math.ceil(samples.length * 16000 / rate));
    const off = new OfflineAudioContext(1, outLen, 16000);
    const buf = off.createBuffer(1, samples.length, rate);
    buf.copyToChannel(samples, 0);
    const src = off.createBufferSource(); src.buffer = buf; src.connect(off.destination); src.start();
    pcmF = (await off.startRendering()).getChannelData(0);
  }
  // even out the loudness (quiet microphones): peak to about -3 dB
  let peak = 0;
  for (let i = 0; i < pcmF.length; i++) peak = Math.max(peak, Math.abs(pcmF[i]));
  const gain = peak > 0.01 ? Math.min(8, 0.7 / peak) : 1;
  const pcm = new Int16Array(pcmF.length);
  for (let i = 0; i < pcmF.length; i++) pcm[i] = Math.max(-1, Math.min(1, pcmF[i] * gain)) * 32767;
  const out = new ArrayBuffer(44 + pcm.length * 2), dv = new DataView(out);
  const w = (p, s) => { for (let i = 0; i < s.length; i++) dv.setUint8(p + i, s.charCodeAt(i)); };
  w(0, 'RIFF'); dv.setUint32(4, 36 + pcm.length * 2, true); w(8, 'WAVE'); w(12, 'fmt ');
  dv.setUint32(16, 16, true); dv.setUint16(20, 1, true); dv.setUint16(22, 1, true);
  dv.setUint32(24, 16000, true); dv.setUint32(28, 32000, true); dv.setUint16(32, 2, true); dv.setUint16(34, 16, true);
  w(36, 'data'); dv.setUint32(40, pcm.length * 2, true);
  new Int16Array(out, 44).set(pcm);
  return new Uint8Array(out);
}

async function startVoice(tag, prompt) {
  if (voice) return;
  const lang = String(tag || 'es');
  const box = voiceOverlay(prompt);
  post('voiceStart');                       // the Windows app gets the speech model ready meanwhile (first use: download)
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
  const proc = ctx.createScriptProcessor(2048, 1, 1);
  const frameSec = 2048 / ctx.sampleRate;
  const chunks = [];
  let noise = 0, loudFrames = 0, started = false, firstLoud = -1, lastLoud = -1, silentSec = 0, totalSec = 0, done = false;

  const finish = async send => {
    if (done) return;
    done = true;
    voice = null;
    try { proc.disconnect(); src.disconnect(); } catch (e) {}
    stream.getTracks().forEach(t => t.stop());
    const rate = ctx.sampleRate;
    ctx.close().catch(() => {});
    if (!send || !started) { closeVoice(); if (send) post('voiceResult', ''); return; }
    box.querySelector('.vb-mic').style.animation = 'none';
    box.querySelector('.vb-level').parentElement.style.display = 'none';
    box.querySelector('.vb-busy').style.display = 'block';
    box.querySelector('.vb-ok').disabled = true;
    // from a quarter of a second before the speech to half a second after it
    const pre = Math.ceil(0.25 / frameSec), post_ = Math.ceil(0.5 / frameSec);
    const part = chunks.slice(Math.max(0, firstLoud - pre), Math.min(chunks.length, lastLoud + 1 + post_));
    const all = new Float32Array(part.reduce((n, c) => n + c.length, 0));
    let o = 0;
    for (const c of part) { all.set(c, o); o += c.length; }
    try { post('voiceAudio', lang, await toWav16k(all, rate)); }
    catch (e) { closeVoice(); post('voiceResult', ''); }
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
    totalSec += frameSec;
    if (totalSec <= 0.3) noise = Math.max(noise, rms);                // first 0.3 s: room noise
    const threshold = Math.max(0.012, Math.min(noise, 0.03) * 2.5);  // if speech starts at once, the room is not that loud
    box.querySelector('.vb-level').style.width = Math.min(100, rms / threshold * 40) + '%';
    if (rms > threshold) {
      loudFrames++; silentSec = 0; lastLoud = chunks.length - 1;
      if (loudFrames >= 2 && !started) { started = true; firstLoud = chunks.length - 2; }
    } else { loudFrames = 0; if (started) silentSec += frameSec; }
    if (started && silentSec > 1.4) finish(true);                    // pause after speaking: done
    else if (!started && totalSec > 8) finish(true);                 // nothing said
    else if (totalSec > 25) finish(true);                            // long dictation: stop
  };
  src.connect(proc);
  proc.connect(ctx.destination);
}

// first use: the speech model is being downloaded (one time, about 190 MB)
ipcRenderer.on('voice-progress', (e, p) => {
  const box = document.getElementById('__winVoice'); if (!box) return;
  let el = box.querySelector('.vb-dl');
  if (!el) {
    el = document.createElement('div'); el.className = 'vb-dl';
    el.style.cssText = 'margin-top:10px;font-size:.85rem;opacity:.8';
    box.querySelector('.vb-busy').after(el);
  }
  el.textContent = '⬇️ ' + Math.round(Math.max(0, Math.min(1, p)) * 100) + '% · 190 MB';
});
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
