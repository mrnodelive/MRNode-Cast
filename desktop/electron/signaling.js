// Señalización local: solo intercambia SDP/ICE. Un único teléfono a la vez.
const { WebSocketServer } = require('ws');

const PROTOCOL = 1;
const MAX_FAILS = 5;
const BLOCK_MS = 60_000;

function startSignaling({ port = 8765, getCode, onMessage, onStatus, onMedia = () => {} }) {
  const wss = new WebSocketServer({ port, maxPayload: 8 * 1024 * 1024 });
  const fails = new Map(); // ip -> { n, until }
  let client = null;

  wss.on('connection', (ws, req) => {
    const ip = req.socket.remoteAddress;
    let paired = false;
    const timer = setTimeout(() => { if (!paired) ws.close(4000, 'timeout'); }, 5000);

    ws.on('message', (data, isBinary) => {
      // Vídeo y audio del motor directo: solo de un teléfono ya emparejado.
      if (isBinary) return paired ? onMedia(data) : ws.close(4001, 'binary');
      if (data.length > 256 * 1024) return ws.close(4001, 'size');
      let msg;
      try { msg = JSON.parse(data.toString()); } catch { return ws.close(4001, 'json'); }
      if (!msg || typeof msg.type !== 'string') return ws.close(4001, 'json');

      if (!paired) {
        const f = fails.get(ip);
        if (f && f.until > Date.now()) return reject(ws, 'Demasiados intentos. Espera un minuto.');
        if (msg.type !== 'hello' || msg.protocol !== PROTOCOL) return reject(ws, 'Versión incompatible.');
        if (String(msg.code) !== getCode()) {
          const n = (f?.n || 0) + 1;
          fails.set(ip, n >= MAX_FAILS ? { n: 0, until: Date.now() + BLOCK_MS } : { n, until: 0 });
          return reject(ws, 'Código incorrecto.');
        }
        if (client) return reject(ws, 'Ya hay un teléfono conectado.');
        paired = true;
        client = ws;
        clearTimeout(timer);
        fails.delete(ip);
        ws.send(JSON.stringify({ type: 'welcome' }));
        onStatus({ connected: true, device: String(msg.device || 'Android').slice(0, 60) });
        return;
      }
      if (['offer', 'ice', 'config', 'stats', 'bye'].includes(msg.type)) onMessage(msg);
    });

    ws.on('close', () => {
      clearTimeout(timer);
      if (client === ws) { client = null; onStatus({ connected: false }); }
    });
    ws.on('error', () => {});
  });

  // Detecta teléfonos que desaparecen sin cerrar (WiFi apagado, etc.)
  const ping = setInterval(() => {
    if (!client) return;
    if (client.isAlive === false) return client.terminate();
    client.isAlive = false;
    client.ping();
  }, 5000);
  wss.on('connection', (ws) => ws.on('pong', () => { ws.isAlive = true; }));
  wss.on('close', () => clearInterval(ping));

  return {
    wss,
    send: (msg) => client?.send(JSON.stringify(msg)),
    disconnect: () => client?.close(1000, 'bye'),
  };
}

function reject(ws, reason) {
  ws.send(JSON.stringify({ type: 'error', message: reason }));
  ws.close(4003, 'rejected');
}

module.exports = { startSignaling, PROTOCOL };
