const { app, BrowserWindow, ipcMain, protocol, session, shell } = require('electron');
const fs = require('fs');
const os = require('os');
const path = require('path');
const crypto = require('crypto');
const { startSignaling } = require('./signaling');
const { createUsb } = require('./usb');

const PORT = 8765;
// Únicos enlaces que la interfaz puede abrir en el navegador.
const LINKS = {
  web: 'https://mrnode.live',
  donate: 'https://www.paypal.com/donate/?hosted_button_id=3KN8HY4ECQQZA',
};
// Sin esto Chromium oculta la IP local (candidatos mDNS) y Android puede no resolverla.
app.commandLine.appendSwitch('disable-features', 'WebRtcHideLocalIpsWithMdns');

// La interfaz se sirve desde app:// porque AudioWorklet no carga módulos desde file://.
protocol.registerSchemesAsPrivileged([{ scheme: 'app', privileges: { standard: true, secure: true, supportFetchAPI: true } }]);
const PAGES = { 'index.html': 'text/html', 'styles.css': 'text/css', 'app.js': 'text/javascript', 'pcm-worklet.js': 'text/javascript', 'logo.png': 'image/png' };

function servePage(request) {
  const name = new URL(request.url).pathname.slice(1);
  if (!Object.hasOwn(PAGES, name)) return new Response('No encontrado', { status: 404 });
  const body = fs.readFileSync(path.join(__dirname, '..', 'src', name));
  return new Response(body, { headers: { 'content-type': PAGES[name] } });
}

const newCode = () => String(crypto.randomInt(0, 1_000_000)).padStart(6, '0');
let code = newCode();
let win = null;
let server = null;
let serverError = null;
let usb = null;

const localIps = () =>
  Object.entries(os.networkInterfaces()).flatMap(([name, list]) =>
    (list || []).filter((i) => i.family === 'IPv4' && !i.internal).map((i) => ({ name, address: i.address })));

const emit = (channel, data) => { if (win && !win.isDestroyed()) win.webContents.send(channel, data); };

if (!app.requestSingleInstanceLock()) app.quit();
else app.whenReady().then(() => {
  protocol.handle('app', servePage);
  session.defaultSession.setPermissionRequestHandler((_wc, permission, cb) =>
    cb(permission === 'fullscreen' || permission === 'speaker-selection'));

  win = new BrowserWindow({
    width: 1180, height: 760, minWidth: 860, minHeight: 560,
    backgroundColor: '#111114', autoHideMenuBar: true,
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: true, nodeIntegration: false,
      autoplayPolicy: 'no-user-gesture-required',
      backgroundThrottling: false,
    },
  });
  win.webContents.setWindowOpenHandler(() => ({ action: 'deny' }));
  win.webContents.on('will-navigate', (e) => e.preventDefault());
  win.loadURL('app://cast/index.html');

  server = startSignaling({
    port: PORT,
    getCode: () => code,
    onMessage: (m) => emit('signal', m),
    onStatus: (s) => {
      if (!s.connected) code = newCode(); // código nuevo para cada sesión
      emit('status', { ...s, code });
    },
  });
  server.wss.on('error', (e) => { serverError = `No se pudo abrir el puerto ${PORT}: ${e.code || e.message}`; emit('server-error', serverError); });

  usb = createUsb({
    dir: app.isPackaged ? path.join(process.resourcesPath, 'scrcpy') : path.join(__dirname, '..', 'vendor', 'scrcpy'),
    onStatus: (s) => emit('usb-status', s),
  });
  ipcMain.handle('usb-start', (_e, options) => usb.start(options));
  ipcMain.on('usb-stop', () => usb.stop());

  ipcMain.handle('info', () => ({ ips: localIps(), port: PORT, code, error: serverError }));
  ipcMain.on('signal', (_e, msg) => server.send(msg));
  ipcMain.on('open-link', (_e, key) => { if (Object.hasOwn(LINKS, key)) shell.openExternal(LINKS[key]); });
  ipcMain.on('disconnect', () => server.disconnect());
});

app.on('second-instance', () => { if (win) { win.restore(); win.focus(); } });
app.on('will-quit', () => usb?.shutdown());
app.on('window-all-closed', () => app.quit());
