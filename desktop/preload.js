// Gives the page the same window.AndroidBridge it uses on Android, backed by the Windows app (main.js).
'use strict';
const { contextBridge, ipcRenderer } = require('electron');

const post = (m, ...a) => ipcRenderer.send('bridge', m, a);
const sync = m => ipcRenderer.sendSync('bridge-sync', m);

// "One-click voice reminder": a text box where Windows dictation (Win + H) writes the words
function voiceBox(prompt) {
  const old = document.getElementById('__winVoice');
  if (old) old.remove();
  const box = document.createElement('div');
  box.id = '__winVoice';
  box.style.cssText = 'position:fixed;inset:0;z-index:99999;background:rgba(0,0,0,.45);display:flex;align-items:center;justify-content:center;padding:16px;';
  box.innerHTML = '<div style="background:var(--card,#fff);color:var(--ink,#1a1a1a);border-radius:18px;padding:18px;width:100%;max-width:440px;box-shadow:0 10px 40px rgba(0,0,0,.3);font-family:inherit">'
    + '<div style="font-size:2.4rem;text-align:center">🎤</div>'
    + '<div class="vb-prompt" style="font-weight:700;text-align:center;margin:6px 0 4px"></div>'
    + '<div style="text-align:center;font-size:.85rem;opacity:.75;margin-bottom:10px"><b>Win</b> + <b>H</b> 🎙️</div>'
    + '<textarea class="vb-text" rows="3" style="width:100%;box-sizing:border-box;font:inherit;font-size:1rem;padding:10px;border-radius:10px;border:2px solid #c60b1e;background:var(--bg,#fff);color:inherit"></textarea>'
    + '<div style="display:flex;gap:10px;margin-top:12px">'
    + '<button class="vb-no" style="flex:1;padding:12px;border-radius:12px;border:1px solid #ccc;background:none;color:inherit;font-size:1.2rem;cursor:pointer">✕</button>'
    + '<button class="vb-ok" style="flex:1;padding:12px;border-radius:12px;border:none;background:#c60b1e;color:#fff;font-size:1.3rem;font-weight:700;cursor:pointer">✓</button>'
    + '</div></div>';
  box.querySelector('.vb-prompt').textContent = prompt || '';
  document.body.appendChild(box);
  const ta = box.querySelector('.vb-text');
  const close = send => {
    const text = ta.value.trim();
    box.remove();
    if (send && text) post('voiceResult', text);
  };
  box.querySelector('.vb-ok').onclick = () => close(true);
  box.querySelector('.vb-no').onclick = () => close(false);
  ta.addEventListener('keydown', e => {
    if (e.key === 'Enter' && !e.shiftKey) { e.preventDefault(); close(true); }
    if (e.key === 'Escape') close(false);
  });
  setTimeout(() => ta.focus(), 50);
}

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
  startVoiceInput: () => voiceBox(''),
  startVoiceInputLang: (tag, prompt) => voiceBox(prompt),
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
