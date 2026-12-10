const test = require('node:test');
const assert = require('node:assert');
const { buildArgs, deviceProblem } = require('../electron/usb');

test('solo acepta opciones de la lista', () => {
  const args = buildArgs({ fps: 144, bitrate: 50, size: 1920, codec: 'h265', audio: 'mic', control: true });
  for (const a of ['--max-fps=144', '--video-bit-rate=50M', '--max-size=1920', '--video-codec=h265', '--audio-source=mic']) assert.ok(args.includes(a), a);
  assert.ok(!args.includes('--no-control'));
  const bad = buildArgs({ fps: '1 --record=x', codec: 'rm', audio: 'none' });
  assert.ok(bad.includes('--max-fps=60') && bad.includes('--video-codec=h264') && bad.includes('--no-audio') && bad.includes('--no-control'));
});

test('explica por qué no se puede usar el teléfono', () => {
  const list = (rows) => `List of devices attached\r\n${rows}\r\n`;
  assert.equal(deviceProblem(list('R58M123\tdevice')), null);
  assert.equal(deviceProblem(list('R58M123\tdevice\r\n192.168.1.5:5555\tdevice')), null);
  assert.match(deviceProblem(list('')), /No se detecta/);
  assert.match(deviceProblem(list('R58M123\tunauthorized')), /acepta/);
  assert.match(deviceProblem(list('a\tdevice\r\nb\tdevice')), /más de un/);
});
