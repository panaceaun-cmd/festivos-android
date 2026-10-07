// Offline speech recognition for the "one-click voice reminder" (whisper.cpp program, run as a separate process).
// The spoken language is detected by itself, so any of the app languages works whatever language the app is set to.
// Pure Node (no Electron): tested on the build machine with a real recording (see .github/workflows/build-windows.yml).
'use strict';
const fs = require('fs');
const os = require('os');
const path = require('path');
const https = require('https');
const { execFile } = require('child_process');

// the speech model is not in the installer (keeps it small): downloaded once, on the first use of the voice button
const MODEL_NAME = 'ggml-small-q5_1.bin';
const MODEL_URL = 'https://huggingface.co/ggerganov/whisper.cpp/resolve/main/' + MODEL_NAME;
const MODEL_MIN_BYTES = 150 * 1024 * 1024;   // the file is about 190 MB

// app language codes <-> whisper language codes (the rest are the same)
const TO_WHISPER = { fil: 'tl', nb: 'no' };
const FROM_WHISPER = { no: 'nb', nn: 'nb' };
const appToWhisper = l => TO_WHISPER[l] || l;
const whisperToApp = l => FROM_WHISPER[l] || l;

function cleanTranscript(out) {
  return String(out || '').split(/\r?\n/)
    .map(l => l.replace(/^\s*\[[^\]]*\]\s*/, '').trim())               // timestamps / [BLANK_AUDIO]
    .filter(l => l && !/^[\[(*♪].*[\])*♪]$/.test(l))                    // (music), *noise*, [Music]
    .join(' ').replace(/\s+/g, ' ').replace(/^[-–—\s]+/, '').trim();
}

// "whisper_full_with_state: auto-detected language: ru (p = 0.982913)" in the program's log
function detectedLanguage(log) {
  const m = /auto-detected language:\s*([a-z]{2,3})\s*\(p\s*=\s*([\d.]+)\)/i.exec(String(log || ''));
  return m ? { lang: m[1].toLowerCase(), p: parseFloat(m[2]) } : null;
}

function isModelFile(file) {
  try {
    const st = fs.statSync(file);
    if (st.size < MODEL_MIN_BYTES) return false;
    const fd = fs.openSync(file, 'r'); const b = Buffer.alloc(4);
    fs.readSync(fd, b, 0, 4, 0); fs.closeSync(fd);
    return b.readUInt32LE(0) === 0x67676d6c;                            // whisper.cpp model files start with "lmgg"
  } catch (e) { return false; }
}

// download with redirects (Hugging Face sends to its file servers); progress(0..1)
function download(url, dest, progress, redirects = 0) {
  return new Promise((resolve, reject) => {
    const req = (url.startsWith('http:') ? require('http') : https).get(url, { headers: { 'User-Agent': 'CalendarioEspanol' } }, res => {
      if ([301, 302, 303, 307, 308].includes(res.statusCode) && res.headers.location && redirects < 8) {
        res.resume();
        resolve(download(new URL(res.headers.location, url).href, dest, progress, redirects + 1));
        return;
      }
      if (res.statusCode !== 200) { res.resume(); reject(new Error('HTTP ' + res.statusCode)); return; }
      const total = parseInt(res.headers['content-length'], 10) || 0;
      let got = 0, lastPct = -1;
      const tmp = dest + '.part';
      const out = fs.createWriteStream(tmp);
      res.on('data', c => {
        got += c.length;
        const pct = total ? Math.floor(got / total * 100) : -1;
        if (pct !== lastPct) { lastPct = pct; try { progress && progress(total ? got / total : 0); } catch (e) {} }
      });
      res.on('error', reject);
      out.on('error', reject);
      res.pipe(out);
      out.on('finish', () => {
        out.close(() => {
          if (total && got !== total) { fs.rmSync(tmp, { force: true }); reject(new Error('incomplete')); return; }
          try { fs.renameSync(tmp, dest); } catch (e) { reject(e); return; }
          resolve(dest);
        });
      });
    });
    req.setTimeout(60000, () => req.destroy(new Error('timeout')));
    req.on('error', reject);
  });
}

let modelPromise = null;
let modelUrl = MODEL_URL;   // changed only by tests
const modelProgress = new Set();
// the model file in modelDir, downloaded if missing; the same download is shared by calls made meanwhile
function ensureModel(modelDir, progress) {
  const file = path.join(modelDir, MODEL_NAME);
  if (isModelFile(file)) return Promise.resolve(file);
  if (progress) modelProgress.add(progress);
  if (!modelPromise) {
    fs.mkdirSync(modelDir, { recursive: true });
    modelPromise = download(modelUrl, file, p => modelProgress.forEach(f => f(p)))
      .then(f => { if (!isModelFile(f)) { fs.rmSync(f, { force: true }); throw new Error('bad model file'); } return f; })
      .finally(() => { modelPromise = null; modelProgress.clear(); });
  }
  return modelPromise;
}

function runWhisper(exe, model, wav, lang, threads) {
  return new Promise(resolve => {
    execFile(exe, ['-m', model, '-f', wav, '-l', lang, '-nt', '-t', String(threads)],
      { windowsHide: true, timeout: 180000, maxBuffer: 8 * 1024 * 1024, cwd: path.dirname(exe), encoding: 'utf8' },
      (err, stdout, stderr) => resolve({ ok: !err, text: cleanTranscript(stdout), log: String(stderr || '') }));
  });
}

// -> {text, lang} (lang = app language code of what was said)
async function transcribe({ exe, model, wav, appLang, threads }) {
  const app = String(appLang || 'es').toLowerCase();
  threads = threads || Math.max(1, Math.min(8, os.cpus().length));
  const first = await runWhisper(exe, model, wav, 'auto', threads);
  const det = detectedLanguage(first.log);
  // unsure between close languages (Russian / Ukrainian, Spanish / Galician…): the app language is more likely
  if (det && det.lang !== appToWhisper(app) && det.p < 0.6) {
    const again = await runWhisper(exe, model, wav, appToWhisper(app), threads);
    if (again.ok && again.text) return { text: again.text, lang: app };
  }
  return { text: first.ok ? first.text : '', lang: det ? whisperToApp(det.lang) : app };
}

module.exports = { _setModelUrl: u => { modelUrl = u; }, MODEL_NAME, MODEL_URL, cleanTranscript, detectedLanguage, isModelFile, ensureModel, transcribe, appToWhisper, whisperToApp };
