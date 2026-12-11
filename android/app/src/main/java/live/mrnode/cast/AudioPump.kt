package live.mrnode.cast

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.os.Process
import kotlin.concurrent.thread
import kotlin.math.max

/**
 * Captura audio (con proyección: interno; sin ella: micrófono) y lo comprime en Opus.
 * Cada paquete empieza con su tipo: 4/5 PCM interno/micrófono, 6/7 Opus interno/micrófono.
 * Si el teléfono no puede comprimir en Opus se envía PCM.
 */
class AudioPump(
    private val projection: MediaProjection?,
    private val bitrate: Int,
    private val send: (ByteArray) -> Unit,
) {
    @Volatile private var active = false
    @Volatile var paused = false
    private var record: AudioRecord? = null
    private var worker: Thread? = null
    private val base = if (projection != null) 4 else 5

    @SuppressLint("MissingPermission") // MainActivity ya pidió RECORD_AUDIO
    fun start() {
        val format = AudioFormat.Builder()
            .setSampleRate(48_000)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
            .build()
        val minBuffer = AudioRecord.getMinBufferSize(48_000, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val builder = AudioRecord.Builder()
            .setAudioFormat(format)
            // Margen amplio: si el juego retrasa este hilo, no se pierde sonido.
            .setBufferSizeInBytes(max(minBuffer * 4, CHUNK * 16))
        if (projection != null) {
            builder.setAudioPlaybackCaptureConfig(
                AudioPlaybackCaptureConfiguration.Builder(projection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build()
            )
        } else {
            builder.setAudioSource(MediaRecorder.AudioSource.MIC)
        }
        val rec = builder.build()
        rec.startRecording()
        record = rec
        active = true
        worker = thread(name = "audio-pump") {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            var encoder = createEncoder()
            val buffer = ByteArray(CHUNK)
            var samples = 0L
            while (active) {
                val read = rec.read(buffer, 0, buffer.size)
                if (read < 0) break
                if (read == 0 || paused) continue
                val current = encoder
                if (current != null) {
                    try {
                        encode(current, buffer, read, samples * 1_000_000 / 48_000)
                        samples += read / 4
                        continue
                    } catch (e: Exception) {
                        runCatching { current.release() }
                        encoder = null
                    }
                }
                send(packet(base, buffer.copyOf(read - read % 4)))
            }
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
        }
    }

    private fun createEncoder(): MediaCodec? = runCatching {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, 48_000, 2).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, CHUNK * 2)
        }
        MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS).apply {
            configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            start()
        }
    }.getOrNull()

    private fun encode(codec: MediaCodec, pcm: ByteArray, length: Int, timeUs: Long) {
        val input = codec.dequeueInputBuffer(10_000)
        if (input >= 0) {
            codec.getInputBuffer(input)!!.apply { clear(); put(pcm, 0, length) }
            codec.queueInputBuffer(input, 0, length, timeUs, 0)
        }
        val info = MediaCodec.BufferInfo()
        var output = codec.dequeueOutputBuffer(info, 0)
        while (output != MediaCodec.INFO_TRY_AGAIN_LATER) {
            if (output >= 0) {
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    val buffer = codec.getOutputBuffer(output)!!
                    buffer.position(info.offset)
                    buffer.limit(info.offset + info.size)
                    val data = ByteArray(info.size)
                    buffer.get(data)
                    send(packet(base + 2, data))
                }
                codec.releaseOutputBuffer(output, false)
            }
            output = codec.dequeueOutputBuffer(info, 0)
        }
    }

    private fun packet(type: Int, data: ByteArray) = byteArrayOf(type.toByte()) + data

    fun stop() {
        active = false
        runCatching { record?.stop() }
        worker?.join(500)
        record?.release()
        record = null
    }

    private companion object { const val CHUNK = 1920 } // 10 ms
}
