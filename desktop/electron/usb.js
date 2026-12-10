// Modo USB: usa scrcpy (Apache-2.0, Genymobile) incluido con el instalador.
const { spawn, execFile } = require('child_process');
const fs = require('fs');
const path = require('path');

const CHOICES = {
  fps: [60, 90, 120, 144],
  bitrate: [8, 16, 32, 50],
  size: [0, 1920, 1280],
  codec: ['h264', 'h265'],
  audio: ['output', 'mic', 'none'],
};

// Solo se aceptan valores de la lista: nada de la interfaz llega libre a la línea de comandos.
function buildArgs(options = {}) {
  const pick = (key, fallback) => (CHOICES[key].includes(options[key]) ? options[key] : fallback);
  const size = pick('size', 0);
  const audio = pick('audio', 'output');
  const args = [
    '--select-usb',
    '--window-title=MRNode Cast (USB)',
    `--max-fps=${pick('fps', 60)}`,
    `--video-bit-rate=${pick('bitrate', 16)}M`,
    `--video-codec=${pick('codec', 'h264')}`,
    '--print-fps',
  ];
  if (size) args.push(`--max-size=${size}`);
  args.push(audio === 'none' ? '--no-audio' : `--audio-source=${audio}`);
  if (options.control !== true) args.push('--no-control');
  else args.push('--stay-awake');
  return args;
}

// Devuelve un mensaje de error según la salida de "adb devices", o null si hay un teléfono listo.
function deviceProblem(output) {
  const usb = output.split(/\r?\n/).slice(1)
    .map((line) => line.trim().split(/\s+/))
    .filter(([serial, state]) => serial && state && !serial.includes(':') && !serial.startsWith('emulator-') && !serial.includes('._adb'));
  if (!usb.length) return 'No se detecta el teléfono. Conecta el cable y activa la depuración USB.';
  if (usb.length > 1) return 'Hay más de un teléfono por USB. Deja solo uno.';
  if (usb[0][1] === 'unauthorized') return 'Desbloquea el teléfono y acepta "Permitir depuración USB".';
  if (usb[0][1] !== 'device') return `El teléfono no está listo (${usb[0][1]}). Reconecta el cable.`;
  return null;
}

function createUsb({ dir, onStatus }) {
  let child = null;
  let starting = false;
  let usedAdb = false;
  const adb = path.join(dir, 'adb.exe');
  const exe = path.join(dir, 'scrcpy.exe');

  const devices = () => new Promise((resolve, reject) =>
    execFile(adb, ['devices'], { timeout: 15000, windowsHide: true }, (e, out) => (e ? reject(e) : resolve(out))));

  async function start(options) {
    if (child || starting) return { ok: false, error: 'El modo USB ya está abierto.' };
    if (!fs.existsSync(exe)) return { ok: false, error: 'Este instalador no incluye scrcpy.' };
    starting = true;
    try {
      usedAdb = true;
      const problem = deviceProblem(await devices());
      if (problem) return { ok: false, error: problem };

      const proc = spawn(exe, buildArgs(options), { cwd: dir, windowsHide: true, env: { ...process.env, ADB: adb } });
      child = proc;
      let lastError = '';
      const read = (data) => {
        for (const line of data.toString().split(/\r?\n/)) {
          const fps = line.match(/(\d+) fps/);
          if (fps) onStatus({ running: true, fps: Number(fps[1]) });
          if (line.includes('ERROR:')) lastError = line.slice(line.indexOf('ERROR:') + 6).trim();
        }
      };
      proc.stdout.on('data', read);
      proc.stderr.on('data', read);
      const end = (error) => {
        if (child !== proc) return;
        child = null;
        onStatus({ running: false, error });
      };
      proc.on('error', (e) => end(e.message));
      proc.on('exit', (code) => end(code ? lastError || (code === 2 ? 'Se desconectó el teléfono.' : 'No se pudo iniciar scrcpy.') : ''));
      onStatus({ running: true });
      return { ok: true };
    } catch (e) {
      return { ok: false, error: `No se pudo consultar el teléfono: ${e.message}` };
    } finally {
      starting = false;
    }
  }

  const stop = () => { child?.kill(); };

  // El servidor adb queda en segundo plano y bloquearía una actualización.
  function shutdown() {
    stop();
    if (usedAdb && fs.existsSync(adb)) execFile(adb, ['kill-server'], { windowsHide: true }, () => {});
  }

  return { start, stop, shutdown };
}

module.exports = { buildArgs, deviceProblem, createUsb };
