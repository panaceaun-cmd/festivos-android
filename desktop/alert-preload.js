// Bridge of the reminder pop-up window (alert.html) to main.js: texts in, "close" / "open the app" out.
'use strict';
const { contextBridge, ipcRenderer } = require('electron');

contextBridge.exposeInMainWorld('alertApi', {
  onData: cb => ipcRenderer.on('alert-data', (e, d) => cb(d)),
  close: () => ipcRenderer.send('alert-action', 'close'),
  open: () => ipcRenderer.send('alert-action', 'open')
});
