const test = require('node:test');
const assert = require('node:assert');
const WebSocket = require('ws');
const { startSignaling } = require('../electron/signaling');

function connect(port, code) {
  return new Promise((resolve) => {
    const ws = new WebSocket(`ws://127.0.0.1:${port}`);
    ws.on('open', () => ws.send(JSON.stringify({ type: 'hello', protocol: 1, code })));
    ws.once('message', (d) => resolve({ ws, reply: JSON.parse(d) }));
  });
}

test('empareja con el código, rechaza el resto y bloquea intentos repetidos', async () => {
  const messages = [];
  const server = startSignaling({ port: 0, getCode: () => '123456', onMessage: (m) => messages.push(m), onStatus: () => {} });
  await new Promise((r) => server.wss.on('listening', r));
  const { port } = server.wss.address();

  const good = await connect(port, '123456');
  assert.equal(good.reply.type, 'welcome');
  assert.equal((await connect(port, '123456')).reply.type, 'error'); // ya hay un teléfono

  good.ws.send(JSON.stringify({ type: 'offer', sdp: 'x' }));
  good.ws.send(JSON.stringify({ type: 'otra-cosa' }));
  await new Promise((r) => setTimeout(r, 100));
  assert.deepEqual(messages.map((m) => m.type), ['offer']);
  good.ws.close();
  await new Promise((r) => setTimeout(r, 100));

  for (let i = 0; i < 5; i++) assert.equal((await connect(port, '000000')).reply.type, 'error');
  assert.match((await connect(port, '123456')).reply.message, /Demasiados/);

  server.wss.clients.forEach((c) => c.terminate());
  server.wss.close();
});
