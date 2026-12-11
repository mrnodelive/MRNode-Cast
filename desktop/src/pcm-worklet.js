// Reproduce PCM 16 bits estéreo 48 kHz con una cola corta para no acumular retraso.
class PcmPlayer extends AudioWorkletProcessor {
  constructor() {
    super();
    this.size = 48000;                 // 1 s por canal
    this.buf = [new Float32Array(this.size), new Float32Array(this.size)];
    this.read = 0; this.write = 0; this.count = 0; this.primed = false;
    // Cola del audio (48 muestras por ms): no depende del suavizado de vídeo, para que no se entrecorte.
    this.target = 3840;                // 80 ms antes de empezar a sonar
    this.limit = 12000;                // con más de 250 ms en cola se salta al objetivo
    this.port.onmessage = (e) => this.push(new Int16Array(e.data));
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
