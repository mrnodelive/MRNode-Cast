const { contextBridge, ipcRenderer } = require('electron');
const on = (channel) => (fn) => ipcRenderer.on(channel, (_e, data) => fn(data));

contextBridge.exposeInMainWorld('cast', {
  info: () => ipcRenderer.invoke('info'),
  send: (msg) => ipcRenderer.send('signal', msg),
  disconnect: () => ipcRenderer.send('disconnect'),
  openLink: (key) => ipcRenderer.send('open-link', key),
  usbStart: (options) => ipcRenderer.invoke('usb-start', options),
  usbStop: () => ipcRenderer.send('usb-stop'),
  onUsbStatus: on('usb-status'),
  onSignal: on('signal'),
  onStatus: on('status'),
  onServerError: on('server-error'),
});
