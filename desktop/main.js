// Calendario Español for Windows: the same page as the Android/iPhone apps (app/index.html) in a window,
// with the phone functions done by Windows: reminder notifications (the app keeps running next to the clock
// and starts with Windows), birthdays from a contacts file, dictation, reminder sound. No server, no internet.
'use strict';
const { app, BrowserWindow, Tray, Menu, Notification, ipcMain, dialog, shell, nativeImage, powerMonitor, screen } = require('electron');
const path = require('path');
const fs = require('fs');
const { pathToFileURL } = require('url');
const os = require('os');
const core = require('./core');
const speech = require('./speech');

const APP_ID = 'com.festivosespana.app';
const MAX_LATE_MS = 24 * 3600 * 1000;   // reminders missed while the PC slept are shown up to one day late
const SOUND_MS = 8000;                   // longest playback, like the Android app

app.setAppUserModelId(APP_ID);           // needed for Windows notifications
// the reminder sound plays from the hidden window, without a click
app.commandLine.appendSwitch('autoplay-policy', 'no-user-gesture-required');

let win = null, tray = null, quitting = false, pageReady = false, pendingOpen = null, pendingSound = false;
const shownNotifications = new Set();   // keep references, otherwise a click on an old notification is lost

// ---------- files in %APPDATA%\Calendario Español ----------
const dataDir = () => app.getPath('userData');
const file = name => path.join(dataDir(), name);
function readJSON(name, fallback) {
  try { return JSON.parse(fs.readFileSync(file(name), 'utf8')); } catch (e) { return fallback; }
}
function writeJSON(name, value) {
  try {
    fs.mkdirSync(dataDir(), { recursive: true });
    const tmp = file(name + '.tmp');
    fs.writeFileSync(tmp, JSON.stringify(value));
    fs.renameSync(tmp, file(name));
  } catch (e) { /* disk full or locked: keep working with memory */ }
}

let alarms = {};          // id -> {title, note, anchor, time, recurrence, advance, openId}
let state = {};           // {lastCheck}
let sound = {};           // {kind: 'default'|'file', name, file, volume}

// ---------- single instance: a second start just shows the window ----------
if (!app.requestSingleInstanceLock()) {
  app.quit();
} else {
  app.on('second-instance', () => showWindow());
  app.whenReady().then(start);
}

function start() {
  alarms = readJSON('reminders.json', {});
  state = readJSON('state.json', { lastCheck: Date.now() });
  sound = Object.assign({ kind: 'default', name: '', file: '', volume: 80 }, readJSON('sound.json', {}));

  // start with Windows, hidden next to the clock (only for the installed app)
  if (app.isPackaged && !readJSON('state.json', {}).autostartSet) {
    app.setLoginItemSettings({ openAtLogin: true, args: ['--hidden'], name: APP_ID });
    state.autostartSet = true;
    writeJSON('state.json', state);
  }

  createWindow(!process.argv.includes('--hidden'));
  createTray();
  screen.on('display-metrics-changed', layoutPopups);
  screen.on('display-removed', layoutPopups);
  checkReminders();
  setInterval(checkReminders, 20 * 1000);
  powerMonitor.on('resume', () => setTimeout(checkReminders, 3000));
}

function createWindow(show) {
  win = new BrowserWindow({
    width: 520, height: 920, minWidth: 360, minHeight: 560,
    show, title: 'Calendario Español', backgroundColor: '#c60b1e', autoHideMenuBar: true,
    icon: path.join(__dirname, 'assets', 'icon.png'),
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: true, nodeIntegration: false, sandbox: true,
      backgroundThrottling: false, spellcheck: false
    }
  });
  win.removeMenu();
  // the page may use the microphone (one-click voice reminder) and notifications; nothing else (camera, location…)
  win.webContents.session.setPermissionRequestHandler((wc, permission, callback, details) => {
    if (permission === 'media') {
      const types = (details && details.mediaTypes) || [];
      callback(!types.includes('video'));
      return;
    }
    callback(permission === 'notifications');
  });
  win.loadFile(path.join(__dirname, 'app', 'index.html'));
  // closing the window keeps the app next to the clock, so reminders still come
  win.on('close', e => { if (!quitting) { e.preventDefault(); win.hide(); } });
  // Windows is shutting down or the user signs out: really close
  win.on('session-end', () => { quitting = true; flushReminders(); });
  win.webContents.on('did-finish-load', () => {
    pageReady = true;
    deliverOpen();
    if (pendingSound) { pendingSound = false; playSound(); }
  });
  // only the app page loads inside; web links (Wikipedia…) open in the normal browser
  win.webContents.setWindowOpenHandler(({ url }) => {
    if (/^(https?|mailto):/i.test(url)) shell.openExternal(url);
    return { action: 'deny' };
  });
  win.webContents.on('will-navigate', (e, url) => {
    if (!url.startsWith('file:')) {
      e.preventDefault();
      if (/^(https?|mailto):/i.test(url)) shell.openExternal(url);
    }
  });
}

function showWindow() {
  if (!win) return;
  if (win.isMinimized()) win.restore();
  win.show();
  win.focus();
}

function createTray() {
  const img = nativeImage.createFromPath(path.join(__dirname, 'assets', 'tray.png'));
  tray = new Tray(img);
  tray.setToolTip('Calendario Español');
  tray.setContextMenu(Menu.buildFromTemplate([
    { label: '📅 Calendario Español', click: showWindow },
    { type: 'separator' },
    { label: 'Salir / Exit', click: () => { quitting = true; app.quit(); } }
  ]));
  tray.on('click', showWindow);
  tray.on('double-click', showWindow);
}

function flushReminders() { clearTimeout(saveTimer); writeJSON('reminders.json', alarms); }
app.on('before-quit', () => { quitting = true; flushReminders(); });
app.on('window-all-closed', () => { /* keep running next to the clock */ });

// ---------- page calls (window.AndroidBridge, see preload.js) ----------
function page(js) {
  if (win && !win.isDestroyed()) win.webContents.executeJavaScript(js).catch(() => {});
}

ipcMain.on('bridge-sync', (event, method) => {
  switch (method) {
    case 'hasContactsPermission': event.returnValue = readJSON('birthdays.json', []).length > 0; break;
    case 'getFriendsBirthdays': event.returnValue = JSON.stringify(readJSON('birthdays.json', [])); break;
    case 'getSoundSettings': event.returnValue = JSON.stringify({ kind: sound.kind, name: sound.name, volume: sound.volume }); break;
    default: event.returnValue = null;
  }
});

ipcMain.on('bridge', async (event, method, args) => {
  const a = Array.isArray(args) ? args : [];
  const s = i => (a[i] === undefined || a[i] === null ? '' : String(a[i]));
  const n = i => parseInt(a[i], 10) || 0;
  switch (method) {
    case 'scheduleCustomReminder':   // (id, title, note, dateISO, time, recurrence, advanceDays)
      setAlarm(s(0), { title: s(1), note: s(2), anchor: s(3), time: s(4) || '09:00', recurrence: s(5) || 'none', advance: Math.max(0, n(6)), openId: s(0) });
      break;
    case 'cancelCustomReminder': removeAlarm(s(0)); break;
    case 'scheduleReminder':         // (holidayId, name, dateISO, daysBefore)
      setAlarm('hol|' + s(0) + '|' + n(3), { title: s(1), note: '', anchor: s(2), time: '09:00', recurrence: 'none', advance: n(3), openId: '' });
      break;
    case 'cancelReminder': removeAlarm('hol|' + s(0) + '|' + n(1)); break;
    case 'requestContactsPermission': importContacts(); break;
    case 'voiceStart': prepareModel(); break;
    case 'voiceResult': voiceDone(s(0)); break;
    case 'voiceAudio': recognize(s(0), a[1]); break;
    case 'voiceError': voiceDone('', '', 'mic'); break;
    case 'voiceCancel': break;
    case 'useDefaultSound': sound.kind = 'default'; sound.name = ''; saveSound(); break;
    case 'pickSoundFile': pickSoundFile(); break;
    case 'previewSound': playSound(); break;
    case 'setSoundVolume': sound.volume = Math.max(0, Math.min(100, n(0))); writeJSON('sound.json', sound); break;
    default: break;
  }
});

// ---------- reminders ----------
let saveTimer = null;
function setAlarm(id, a) {
  if (!id) return;
  alarms[id] = a;
  saveAlarmsSoon();
}
function removeAlarm(id) {
  if (alarms[id]) { delete alarms[id]; saveAlarmsSoon(); }
}
function saveAlarmsSoon() {
  clearTimeout(saveTimer);
  saveTimer = setTimeout(() => writeJSON('reminders.json', alarms), 500);
}

function checkReminders() {
  const now = Date.now();
  const last = Math.min(state.lastCheck || now, now);
  // look back at most one day: after a long break the newest occurrence of a repeating reminder is found
  const due = core.dueAlarms(alarms, new Date(Math.max(last + 1, now - MAX_LATE_MS)), new Date(now), MAX_LATE_MS);
  for (const d of due) notify(d);
  // one-off reminders that are over are forgotten
  let changed = false;
  for (const [id, a] of Object.entries(alarms)) {
    if ((a.recurrence || 'none') === 'none' && !core.nextFire(a, new Date(now + 1))) { delete alarms[id]; changed = true; }
  }
  if (changed) writeJSON('reminders.json', alarms);
  state.lastCheck = now;
  writeJSON('state.json', state);
}

function notify(d) {
  const a = d.alarm;
  const payload = { id: a.openId || '', date: core.isoDay(d.anchor), title: a.title };
  playSound();
  // a pop-up at the bottom right that stays until ✕; the Windows notification only if the pop-up cannot open
  try { showPopup(d, payload); return; } catch (e) { /* fall back to the Windows notification */ }
  if (Notification.isSupported()) {
    // no icon option: Windows takes the app icon from the Start menu shortcut (files inside app.asar are not readable by it)
    const nt = new Notification({ title: a.title, body: core.bodyFor(a), silent: true });
    nt.on('click', () => { showWindow(); pendingOpen = payload; deliverOpen(); shownNotifications.delete(nt); });
    shownNotifications.add(nt);
    if (shownNotifications.size > 50) shownNotifications.delete(shownNotifications.values().next().value);
    nt.show();
  }
}

// ---------- reminder pop-up: bottom right, 1/5 of the screen, stays until ✕ ----------
const popups = [];        // open pop-ups, the first one at the bottom
const popupQueue = [];    // more than fit on the screen: shown when one is closed
const POPUP_GAP = 0;      // the card inside alert.html has its own 8 px margin

function popupGeometry() {
  const wa = screen.getPrimaryDisplay().workArea;
  const w = Math.max(340, Math.round(wa.width / 5));
  const h = Math.max(190, Math.round(wa.height / 5));
  return { wa, w, h, max: Math.max(1, Math.floor(wa.height / (h + POPUP_GAP))) };
}

function layoutPopups() {
  for (let i = popups.length - 1; i >= 0; i--) if (popups[i].isDestroyed()) popups.splice(i, 1);
  const g = popupGeometry();
  while (popups.length < g.max && popupQueue.length) openPopup(popupQueue.shift(), g);
  popups.forEach((p, i) => {
    p.setBounds({ x: g.wa.x + g.wa.width - g.w, y: g.wa.y + g.wa.height - Math.min(i + 1, g.max) * (g.h + POPUP_GAP), width: g.w, height: g.h });
    // the screen became smaller: the ones that do not fit wait hidden until others are closed
    if (i >= g.max) { if (p.isVisible()) p.hide(); }
    else if (p.filled && !p.isVisible()) p.showInactive();
  });
}

// texts in the app language, made by the page itself (dates, "today", "in 3 days"); Spanish if the page is not ready
const PAGE_TEXTS = `(p => {
  const d = new Date(p.iso + 'T00:00:00');
  const date = ucFirst(fdate(d, { weekday: 'long', day: 'numeric', month: 'long' }));
  const rel = p.adv === 0 ? t('rel_today') : p.adv === 1 ? t('rel_tomorrow') : t('rel_in', { n: p.adv });
  return { lang: LANG_EFF, dir: document.documentElement.dir || 'ltr',
           when: p.adv === 0 ? p.time + ' · ' + rel : ucFirst(rel) + ' · ' + date };
})`;
// right after Windows starts the page may still be loading: wait for it a little
function waitPage(ms) {
  return new Promise(resolve => {
    const t0 = Date.now();
    const tick = () => (pageReady || Date.now() - t0 > ms) ? resolve() : setTimeout(tick, 100);
    tick();
  });
}
async function popupTexts(d) {
  const a = d.alarm, adv = a.advance || 0, time = a.time || '09:00';
  await waitPage(8000);
  const out = { lang: 'es', dir: 'ltr', when: adv === 0 ? time : core.bodyFor(a) + ' · ' + core.isoDay(d.anchor), title: a.title || '⏰', note: a.note || '' };
  if (!pageReady || !win || win.isDestroyed()) return out;
  try {
    const r = await win.webContents.executeJavaScript(PAGE_TEXTS + '(' + JSON.stringify({ iso: core.isoDay(d.anchor), time, adv }) + ')');
    if (r && typeof r === 'object') { out.lang = String(r.lang || 'es'); out.dir = r.dir === 'rtl' ? 'rtl' : 'ltr'; out.when = String(r.when || out.when); }
  } catch (e) { /* keep the Spanish texts */ }
  return out;
}

function showPopup(d, payload) {
  const item = { d, payload };
  const g = popupGeometry();
  for (let i = popups.length - 1; i >= 0; i--) if (popups[i].isDestroyed()) popups.splice(i, 1);
  if (popups.length >= g.max) { popupQueue.push(item); return; }
  openPopup(item, g);
  layoutPopups();
}

function openPopup(item, g) {
  const p = new BrowserWindow({
    width: g.w, height: g.h, x: g.wa.x + g.wa.width - g.w, y: g.wa.y + g.wa.height - g.h,
    show: false, frame: false, transparent: true, backgroundColor: '#00000000', hasShadow: false,
    resizable: false, movable: false, minimizable: false, maximizable: false, fullscreenable: false,
    skipTaskbar: true, alwaysOnTop: true, title: 'Calendario Español',
    webPreferences: { preload: path.join(__dirname, 'alert-preload.js'), contextIsolation: true, nodeIntegration: false, sandbox: true, spellcheck: false }
  });
  p.payload = item.payload;
  p.setAlwaysOnTop(true, 'screen-saver');        // above full-screen windows too
  p.webContents.setWindowOpenHandler(() => ({ action: 'deny' }));
  p.webContents.on('will-navigate', e => e.preventDefault());
  p.on('closed', () => setImmediate(layoutPopups));
  popups.push(p);
  p.loadFile(path.join(__dirname, 'alert.html'));
  p.webContents.once('did-finish-load', async () => {
    const texts = await popupTexts(item.d);
    if (p.isDestroyed()) return;
    p.webContents.send('alert-data', texts);
    p.filled = true;
    layoutPopups();                               // shows it (inactive: does not take the keyboard from what the user types)
  });
}

ipcMain.on('alert-action', (event, action) => {
  const p = BrowserWindow.fromWebContents(event.sender);
  if (!p || !popups.includes(p)) return;
  if (action === 'close') p.close();
  else if (action === 'open') { showWindow(); pendingOpen = p.payload; deliverOpen(); }
});

function deliverOpen() {
  if (!pageReady || !pendingOpen) return;
  const json = JSON.stringify(pendingOpen);
  pendingOpen = null;
  page('if(window.openFromNotification) window.openFromNotification(' + json + ')');
}

// ---------- sound ----------
function soundFileURL() {
  if (sound.kind === 'file' && sound.file && fs.existsSync(file(path.join('sounds', sound.file)))) {
    return pathToFileURL(file(path.join('sounds', sound.file))).href;
  }
  return pathToFileURL(path.join(__dirname, 'assets', 'reminder_beep.wav')).href;
}
function playSound() {
  if (!win || win.isDestroyed() || sound.volume <= 0) return;
  if (!pageReady) { pendingSound = true; return; }
  win.webContents.send('play-sound', { url: soundFileURL(), volume: sound.volume / 100, maxMs: SOUND_MS });
}
function saveSound() {
  writeJSON('sound.json', sound);
  page('if(window.onSoundChanged) window.onSoundChanged(' + JSON.stringify({ kind: sound.kind, name: sound.name, volume: sound.volume }) + ')');
}
async function pickSoundFile() {
  const r = await dialog.showOpenDialog(win, {
    properties: ['openFile'],
    filters: [{ name: '♪', extensions: ['mp3', 'wav', 'ogg', 'm4a', 'aac', 'flac', 'opus', 'webm'] }]
  });
  if (!r.canceled && r.filePaths[0]) {
    try {
      const src = r.filePaths[0];
      const dir = file('sounds');
      fs.mkdirSync(dir, { recursive: true });
      const name = 'custom_' + Date.now() + path.extname(src).toLowerCase();
      fs.copyFileSync(src, path.join(dir, name));
      if (sound.file && sound.file !== name) { try { fs.unlinkSync(path.join(dir, sound.file)); } catch (e) {} }
      sound.kind = 'file'; sound.name = path.basename(src); sound.file = name;
    } catch (e) { /* could not copy: keep the previous sound */ }
  }
  saveSound();
}

// ---------- offline speech recognition (whisper.cpp program bundled in resources/whisper, see speech.js) ----------
function whisperDir() {
  const packed = path.join(process.resourcesPath || '', 'whisper');
  return fs.existsSync(packed) ? packed : path.join(__dirname, 'whisper');
}
const modelDir = () => path.join(dataDir(), 'speech');
// app language of the voice button ('ru-RU' -> 'ru'; Filipino is 'tl' in the app)
const appLangOf = tag => { const l = String(tag || 'es').split('-')[0].toLowerCase(); return l === 'fil' ? 'tl' : l; };

function voiceProgress(p) { if (win && !win.isDestroyed()) win.webContents.send('voice-progress', p); }

// first press of the voice button: the speech model (about 190 MB) is downloaded while the user speaks
function prepareModel() {
  speech.ensureModel(modelDir(), voiceProgress).catch(() => {});
}

function voiceDone(text, lang, error) {
  if (win && !win.isDestroyed()) win.webContents.send('voice-done');
  if (error === 'mic') { page("showToast('🎤 ✕  ' + t('toast_voice_none'), 4000)"); return; }
  if (error === 'model') { page("showToast('🎤 ⬇️ ✕  ' + ((VOICE_UI[LANG_EFF] || VOICE_UI.en || {}).no_service || ''), 6000)"); return; }
  page('window.onVoiceResult(' + JSON.stringify(text || '') + ', ' + JSON.stringify(lang || '') + ')');
}

async function recognize(tag, bytes) {
  const exe = path.join(whisperDir(), 'whisper-cli.exe');
  if (!bytes || !fs.existsSync(exe)) { voiceDone(''); return; }
  let model;
  try { model = await speech.ensureModel(modelDir(), voiceProgress); }
  catch (e) { voiceDone('', '', 'model'); return; }
  const wav = path.join(os.tmpdir(), 'calendario-voice-' + Date.now() + '.wav');
  try { fs.writeFileSync(wav, Buffer.from(bytes)); } catch (e) { voiceDone(''); return; }
  try {
    const r = await speech.transcribe({ exe, model, wav, appLang: appLangOf(tag) });
    voiceDone(r.text, r.lang);
  } catch (e) {
    voiceDone('');
  } finally {
    try { fs.unlinkSync(wav); } catch (e) {}
  }
}

// ---------- birthdays from a contacts file (the PC has no phone contacts) ----------
async function importContacts() {
  let title = 'Contacts (.vcf / .csv)';
  try { title = await win.webContents.executeJavaScript("typeof t==='function' ? t('win_vcf_title') : ''") || title; } catch (e) {}
  const r = await dialog.showOpenDialog(win, {
    title, properties: ['openFile'],
    filters: [{ name: 'vCard / CSV', extensions: ['vcf', 'vcard', 'csv'] }]
  });
  let ok = false;
  if (!r.canceled && r.filePaths[0]) {
    try {
      const list = core.parseContacts(core.decodeText(fs.readFileSync(r.filePaths[0])));
      if (list.length) { writeJSON('birthdays.json', list); ok = true; }
    } catch (e) { ok = false; }
  }
  page('if(window.onContactsPermissionResult) window.onContactsPermissionResult(' + (ok || readJSON('birthdays.json', []).length > 0) + ')');
}
