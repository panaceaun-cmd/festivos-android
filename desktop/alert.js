// Reminder pop-up (bottom right of the screen): fills in the texts sent by main.js; stays until ✕.
'use strict';
window.alertApi.onData(d => {
  document.documentElement.lang = d.lang || 'es';
  document.documentElement.dir = d.dir === 'rtl' ? 'rtl' : 'ltr';
  document.getElementById('w').textContent = d.when || '';
  document.getElementById('t').textContent = d.title || '';
  document.getElementById('n').textContent = d.note || '';
  document.getElementById('x').title = d.closeLabel || '✕';
});
document.getElementById('x').addEventListener('click', e => { e.stopPropagation(); window.alertApi.close(); });
document.getElementById('body').addEventListener('click', () => window.alertApi.open());
document.addEventListener('keydown', e => { if (e.key === 'Escape') window.alertApi.close(); });
