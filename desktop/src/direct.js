// Motor directo: decodifica el H.264 con WebCodecs y pinta cada cuadro apenas está listo.
// eslint-disable-next-line no-unused-vars
function createDirectPlayer({ canvas, onAudio, requestKeyFrame, onError }) {
  const context = canvas.getContext('2d', { alpha: false, desynchronized: true });
  const stats = { frames: 0, bytes: 0, dropped: 0, width: 0, height: 0 };
  let decoder = null;
  let codec = '';
  let needKey = true;
  let timestamp = 0;

  // "avc1.PPCCLL" sale de los tres bytes que siguen a la cabecera del SPS.
  function codecFrom(data) {
    for (let i = 0; i + 7 < data.length; i++) {
      if (data[i] === 0 && data[i + 1] === 0 && data[i + 2] === 1 && (data[i + 3] & 0x1f) === 7) {
        return `avc1.${[4, 5, 6].map((n) => data[i + n].toString(16).padStart(2, '0')).join('')}`;
      }
    }
    return null;
  }

  function open(name) {
    if (decoder && decoder.state !== 'closed') decoder.close();
    decoder = new VideoDecoder({
      output: (frame) => {
        if (canvas.width !== frame.displayWidth || canvas.height !== frame.displayHeight) {
          canvas.width = frame.displayWidth;
          canvas.height = frame.displayHeight;
        }
        context.drawImage(frame, 0, 0);
        stats.frames++;
        stats.width = frame.displayWidth;
        stats.height = frame.displayHeight;
        frame.close();
      },
      error: (e) => { needKey = true; codec = ''; onError(`Decodificador: ${e.message}`); requestKeyFrame(); },
    });
    decoder.configure({ codec: name, optimizeForLatency: true });
    codec = name;
  }

  function video(data, key) {
    stats.bytes += data.length;
    if (key) {
      const name = codecFrom(data) || codec || 'avc1.42e01f';
      if (name !== codec || decoder?.state !== 'configured') open(name);
      needKey = false;
    }
    if (needKey) return;
    // Si el PC se retrasa, se salta hasta el próximo cuadro clave en vez de acumular cola.
    if (!key && decoder.decodeQueueSize > 8) {
      needKey = true;
      stats.dropped++;
      requestKeyFrame();
      return;
    }
    decoder.decode(new EncodedVideoChunk({ type: key ? 'key' : 'delta', timestamp: timestamp++, data }));
  }

  return {
    stats,
    push(packet) {
      const type = packet[0];
      const data = packet.subarray(1);
      if (type === 2 || type === 3) video(data, type === 2);
      else if (type === 4 || type === 5) onAudio(type === 5, data.slice().buffer);
    },
    close() { if (decoder && decoder.state !== 'closed') decoder.close(); },
  };
}
