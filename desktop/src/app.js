const $ = (id) => document.getElementById(id);
const video = $('video');
const mic = $('mic');

let pc = null;
let pendingIce = [];
let audioCtx = null;
let pcmNode = null;
let pcmGain = null;
let statsTimer = null;
let last = null;
let queue = Promise.resolve();
let phone = {};
let savedSmooth = '50';
let direct = null;
let micNode = null;
let micGain = null;

const bufferMs = () => Number($('smooth').value) || 0; // "rt" cuenta como 0
function applySmoothing() {
  for (const r of pc?.getReceivers() || []) r.jitterBufferTarget = bufferMs();
}
const history = []; // último minuto de mediciones, se conserva al desconectar

async function initAudio() {
  audioCtx = new AudioContext({ sampleRate: 48000, latencyHint: 'interactive' });
  await audioCtx.audioWorklet.addModule('pcm-worklet.js');
  pcmNode = new AudioWorkletNode(audioCtx, 'pcm-player', { outputChannelCount: [2] });
  pcmGain = audioCtx.createGain();
  pcmGain.gain.value = $('volInternal').value / 100;
  pcmNode.connect(pcmGain).connect(audioCtx.destination);
  micNode = new AudioWorkletNode(audioCtx, 'pcm-player', { outputChannelCount: [2] });
  micGain = audioCtx.createGain();
  micGain.gain.value = $('volMic').value / 100;
  micNode.connect(micGain).connect(audioCtx.destination);
  applySmoothing();
}
const audioReady = initAudio().catch((e) => { $('error').textContent = `Audio no disponible: ${e.message}`; });

// Audio: el primer byte indica 4/5 PCM interno/micrófono y 6/7 Opus interno/micrófono.
const opus = [null, null]; // [interno, micrófono]
let audioTime = 0;
const nodeFor = (isMic) => (isMic ? micNode : pcmNode);

function playAudio(packet) {
  const type = packet[0];
  const isMic = type % 2;
  const data = packet.slice(1);
  if (type < 6) {
    nodeFor(isMic)?.port.postMessage(data.buffer, [data.buffer]);
    return;
  }
  if (opus[isMic]?.state !== 'configured') {
    opus[isMic] = new AudioDecoder({
      output: (audio) => {
        const pcm = new Int16Array(audio.numberOfFrames * 2);
        const plane = new Float32Array(audio.numberOfFrames);
        for (let channel = 0; channel < 2; channel++) {
          audio.copyTo(plane, { planeIndex: Math.min(channel, audio.numberOfChannels - 1), format: 'f32-planar' });
          for (let i = 0; i < plane.length; i++) pcm[i * 2 + channel] = Math.max(-32768, Math.min(32767, plane[i] * 32768));
        }
        audio.close();
        nodeFor(isMic)?.port.postMessage(pcm.buffer, [pcm.buffer]);
      },
      error: (e) => { $('error').textContent = `Audio: ${e.message}`; },
    });
    opus[isMic].configure({ codec: 'opus', sampleRate: 48000, numberOfChannels: 2 });
  }
  opus[isMic].decode(new EncodedAudioChunk({ type: 'key', timestamp: (audioTime += 20000), data }));
}

function closeAudio() {
  for (const i of [0, 1]) {
    if (opus[i] && opus[i].state !== 'closed') opus[i].close();
    opus[i] = null;
  }
}

function closePeer() {
  closeAudio();
  clearInterval(statsTimer);
  direct?.close();
  direct = null;
  $('canvas').hidden = true;
  video.hidden = false;
  pc?.close();
  pc = null; pendingIce = []; last = null; phone = {};
  video.srcObject = null; mic.srcObject = null;
  document.body.classList.remove('live');
  for (const id of ['sRes', 'sFps', 'sBitrate', 'sRtt', 'sBuffer', 'sLost', 'sCodec', 'sPhone']) $(id).textContent = '--';
}

function startDirect() {
  closePeer();
  audioCtx?.resume();
  direct = createDirectPlayer({
    canvas: $('canvas'),
    onAudio: playAudio,
    requestKeyFrame: () => window.cast.send({ type: 'keyframe' }),
    onError: (message) => { $('error').textContent = message; },
  });
  video.hidden = true;
  $('canvas').hidden = false;
  let before = { frames: 0, bytes: 0 };
  statsTimer = setInterval(() => {
    const s = direct.stats;
    const fps = s.frames - before.frames;
    const mbps = ((s.bytes - before.bytes) * 8) / 1e6;
    before = { frames: s.frames, bytes: s.bytes };
    $('sRes').textContent = `${s.width}×${s.height}`;
    $('sFps').textContent = fps;
    $('sBitrate').textContent = `${mbps.toFixed(1)} Mbps`;
    $('sCodec').textContent = 'H.264 directo';
    history.push(`directo | ${s.width}x${s.height} | rx=${fps}fps | ${mbps.toFixed(1)}Mbps | saltos=${s.dropped}`);
    history.splice(0, history.length - 60);
  }, 1000);
}

async function handleOffer(sdp) {
  closePeer();
  await audioReady;
  await audioCtx?.resume();
  const peer = new RTCPeerConnection({ iceServers: [] }); // solo red local
  pc = peer;

  peer.onicecandidate = (e) => { if (e.candidate) window.cast.send({ type: 'ice', candidate: e.candidate.toJSON() }); };
  peer.ontrack = (e) => {
    e.receiver.jitterBufferTarget = bufferMs(); // más búfer = menos tirones
    if (e.track.kind === 'video') {
      video.srcObject = new MediaStream([e.track]);
      document.body.classList.add('live');
    } else {
      mic.srcObject = new MediaStream([e.track]);
      mic.volume = $('volMic').value / 100;
    }
  };
  peer.ondatachannel = (e) => {
    if (e.channel.label !== 'mrnode-audio') return;
    e.channel.binaryType = 'arraybuffer';
    e.channel.onmessage = (m) => playAudio(new Uint8Array(m.data));
  };
  peer.onconnectionstatechange = () => {
    if (peer === pc && peer.connectionState === 'failed') $('error').textContent = 'No se pudo conectar el vídeo. Revisa el firewall de Windows.';
  };

  await peer.setRemoteDescription({ type: 'offer', sdp });
  preferH264(peer);
  await peer.setLocalDescription(await peer.createAnswer());
  window.cast.send({ type: 'answer', sdp: peer.localDescription.sdp });
  for (const c of pendingIce.splice(0)) await peer.addIceCandidate(c);
  statsTimer = setInterval(updateStats, 1000);
}

function preferH264(peer) {
  const t = peer.getTransceivers().find((x) => x.receiver.track.kind === 'video');
  const codecs = RTCRtpReceiver.getCapabilities('video')?.codecs;
  if (!t?.setCodecPreferences || !codecs) return;
  const rank = (c) => (c.mimeType === 'video/H264' ? 0 : 1);
  t.setCodecPreferences([...codecs].sort((a, b) => rank(a) - rank(b)));
}

async function updateStats() {
  if (!pc) return;
  const stats = await pc.getStats();
  let inbound, pair;
  let mbps = 0;
  stats.forEach((r) => {
    if (r.type === 'inbound-rtp' && r.kind === 'video') inbound = r;
    if (r.type === 'candidate-pair' && r.nominated && r.state === 'succeeded') pair = r;
  });
  if (pair?.currentRoundTripTime != null) $('sRtt').textContent = `${Math.round(pair.currentRoundTripTime * 1000)} ms`;
  if (!inbound) return;
  if (inbound.frameWidth) $('sRes').textContent = `${inbound.frameWidth}×${inbound.frameHeight}`;
  $('sFps').textContent = Math.round(inbound.framesPerSecond || 0);
  $('sLost').textContent = inbound.packetsLost ?? 0;
  const codec = stats.get(inbound.codecId);
  if (codec) $('sCodec').textContent = codec.mimeType.split('/')[1];
  if (last) {
    const secs = (inbound.timestamp - last.timestamp) / 1000;
    mbps = ((inbound.bytesReceived - last.bytesReceived) * 8) / secs / 1e6;
    $('sBitrate').textContent = `${mbps.toFixed(1)} Mbps`;
    const n = inbound.jitterBufferEmittedCount - last.jitterBufferEmittedCount;
    if (n > 0) $('sBuffer').textContent = `${Math.round(((inbound.jitterBufferDelay - last.jitterBufferDelay) / n) * 1000)} ms`;
  }
  last = inbound;
  history.push([
    `${inbound.frameWidth || '?'}x${inbound.frameHeight || '?'}`, `rx=${Math.round(inbound.framesPerSecond || 0)}fps`,
    `${mbps.toFixed(1)}Mbps`, `rtt=${$('sRtt').textContent}`, `buf=${$('sBuffer').textContent}`,
    `perdidos=${inbound.packetsLost ?? 0}`, `descartados=${inbound.framesDropped ?? 0}`, `congelados=${inbound.freezeCount ?? 0}`,
    `${$('sCodec').textContent}/${inbound.decoderImplementation || '?'}`,
    `captura=${phone.captureFps ?? '?'}`, `envia=${phone.sendFps ?? '?'}`, `codificador=${phone.encoder ?? '?'}`, `limite=${phone.limit ?? '?'}`, `suavizado=${$('smooth').value}`,
  ].join(' | '));
  history.splice(0, history.length - 60);
}

async function onSignal(msg) {
  if (msg.type === 'offer') await handleOffer(msg.sdp);
  else if (msg.type === 'ice') {
    if (pc?.remoteDescription) await pc.addIceCandidate(msg.candidate);
    else pendingIce.push(msg.candidate);
  } else if (msg.type === 'config') {
    // El celular activó "Tiempo real": se usa en esta sesión sin cambiar la preferencia guardada.
    $('smooth').value = msg.realtime === true ? 'rt' : savedSmooth;
    applySmoothing();
    if (msg.engine === 'direct') {
      startDirect();
    }
  } else if (msg.type === 'stats') {
    phone = msg.data || {};
    $('sPhone').textContent = `${Math.round(phone.captureFps || 0)} / ${Math.round(phone.sendFps || 0)} fps`;
  } else if (msg.type === 'bye') closePeer();
}
// En serie: un candidato ICE no debe adelantarse a la oferta.
window.cast.onSignal((m) => { queue = queue.then(() => onSignal(m)).catch((e) => { $('error').textContent = e.message; }); });

window.cast.onMedia((packet) => {
  if (!direct) return;
  direct.push(packet);
  document.body.classList.add('live');
});

window.cast.onStatus((s) => {
  $('status').textContent = s.connected ? `Conectado: ${s.device}` : 'Desconectado';
  $('status').classList.toggle('on', s.connected);
  $('code').textContent = s.code;
  $('disconnect').disabled = !s.connected;
  if (s.connected) $('error').textContent = '';
  else {
    closePeer();
    $('smooth').value = savedSmooth;
    applySmoothing();
  }
});
window.cast.onServerError((e) => { $('error').textContent = e; });

async function showInfo() {
  const info = await window.cast.info();
  $('code').textContent = info.code;
  if (info.error) $('error').textContent = info.error;
  $('ips').replaceChildren(...info.ips.map(({ name, address }) => {
    const li = document.createElement('li');
    const b = document.createElement('b'); b.textContent = address;
    const small = document.createElement('small'); small.textContent = name;
    li.append(b, small);
    return li;
  }));
  if (!info.ips.length) $('ips').textContent = 'Sin red local';
}
showInfo();
setInterval(showInfo, 10000);

$('volInternal').oninput = (e) => { if (pcmGain) pcmGain.gain.value = e.target.value / 100; };
$('volMic').oninput = (e) => { mic.volume = e.target.value / 100; if (micGain) micGain.gain.value = e.target.value / 100; };
$('disconnect').onclick = () => window.cast.disconnect();
try { const v = localStorage.getItem('smooth'); if (['rt', '0', '50', '100'].includes(v)) savedSmooth = v; } catch {}
$('smooth').value = savedSmooth;
$('smooth').onchange = (e) => {
  savedSmooth = e.target.value;
  applySmoothing();
  try { localStorage.setItem('smooth', savedSmooth); } catch {}
};

$('copyDiag').onclick = async () => {
  const text = history.length ? history.join('\n') : 'Sin datos todavía: inicia una transmisión.';
  try {
    await navigator.clipboard.writeText(text);
    $('copyDiag').textContent = 'Copiado';
  } catch (e) { $('error').textContent = `No se pudo copiar: ${e.message}`; }
  setTimeout(() => { $('copyDiag').textContent = 'Copiar diagnóstico'; }, 2000);
};

for (const b of document.querySelectorAll('[data-link]')) b.onclick = () => window.cast.openLink(b.dataset.link);

const toggleFullscreen = () => (document.fullscreenElement ? document.exitFullscreen() : $('stage').requestFullscreen());
$('fullscreen').onclick = toggleFullscreen;
$('stage').ondblclick = toggleFullscreen;

async function listOutputs() {
  const outs = (await navigator.mediaDevices.enumerateDevices()).filter((d) => d.kind === 'audiooutput' && d.deviceId !== 'default');
  const selected = $('output').value;
  $('output').replaceChildren(new Option('Predeterminada', ''), ...outs.map((d, i) => new Option(d.label || `Salida ${i + 1}`, d.deviceId)));
  $('output').value = selected;
}
$('output').onchange = async (e) => {
  try {
    await mic.setSinkId(e.target.value);
    await audioCtx?.setSinkId(e.target.value);
  } catch (err) { $('error').textContent = `No se pudo cambiar la salida: ${err.message}`; }
};
navigator.mediaDevices.addEventListener('devicechange', listOutputs);
listOutputs();
