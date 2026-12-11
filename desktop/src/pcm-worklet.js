// Reproduce PCM 16 bits estéreo 48 kHz con una cola corta para no acumular retraso.
class PcmPlayer extends AudioWorkletProcessor {
  constructor() {
    super();
    this.size = 48000;                 // 1 s por canal
    this.buf = [new Float32Array(this.size), new Float32Array(this.size)];
    this.read = 0; this.write = 0; this.count = 0; this.primed = false;
    this.setRealtime(false);
    this.port.onmessage = (e) => {
      if (e.data instanceof ArrayBuffer) this.push(new Int16Array(e.data));
      else this.setRealtime(e.data.realtime);
    };
  }
  // Muestras en cola (48 por milisegundo): objetivo y máximo antes de saltar.
  setRealtime(on) {
    this.target = on ? 960 : 2880;     // 20 ms o 60 ms
    this.limit = on ? 2880 : 9600;     // 60 ms o 200 ms
  }
  push(pcm) {
    for (let i = 0; i + 1 < pcm.length; i += 2) {
      this.buf[0][this.write] = pcm[i] / 32768;
      this.buf[1][this.write] = pcm[i + 1] / 32768;
      this.write = (this.write + 1) % this.size;
      if (this.count < this.size) this.count++; else this.read = (this.read + 1) % this.size;
    }
    if (this.count > this.limit) {     // demasiado en cola: saltar al objetivo
      const drop = this.count - this.target;
      this.read = (this.read + drop) % this.size;
      this.count -= drop;
    }
  }
  process(_in, outputs) {
    const out = outputs[0];
    if (!this.primed && this.count >= this.target) this.primed = true;
    for (let i = 0; i < out[0].length; i++) {
      if (!this.primed || this.count === 0) { this.primed = false; break; }
      out[0][i] = this.buf[0][this.read];
      if (out[1]) out[1][i] = this.buf[1][this.read];
      this.read = (this.read + 1) % this.size;
      this.count--;
    }
    return true;
  }
}
registerProcessor('pcm-player', PcmPlayer);
