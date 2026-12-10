package live.mrnode.cast

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import org.webrtc.DataChannel
import java.nio.ByteBuffer
import kotlin.concurrent.thread
import kotlin.math.max

/** Captura el audio interno (PCM 48 kHz estéreo) y lo envía por un DataChannel. */
class InternalAudio(private val projection: MediaProjection, private val channel: DataChannel) {
    @Volatile private var active = false
    @Volatile var paused = false
    private var record: AudioRecord? = null
    private var worker: Thread? = null

    @SuppressLint("MissingPermission") // MainActivity ya pidió RECORD_AUDIO
    fun start() {
        val capture = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val format = AudioFormat.Builder()
            .setSampleRate(48_000)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
            .build()
        val minBuffer = AudioRecord.getMinBufferSize(48_000, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord.Builder()
            .setAudioFormat(format)
            .setBufferSizeInBytes(max(minBuffer * 2, CHUNK * 8))
            .setAudioPlaybackCaptureConfig(capture)
            .build()
        rec.startRecording()
        record = rec
        active = true
        worker = thread(name = "internal-audio") {
            val buffer = ByteArray(CHUNK)
            while (active) {
                val read = rec.read(buffer, 0, buffer.size)
                if (read < 0) break
                // Si la red se atasca se descarta audio en vez de acumular retraso.
                if (read == 0 || paused || channel.state() != DataChannel.State.OPEN || channel.bufferedAmount() > 64_000) continue
                channel.send(DataChannel.Buffer(ByteBuffer.wrap(buffer.copyOf(read - read % 4)), true))
            }
        }
    }

    fun stop() {
        active = false
        runCatching { record?.stop() }
        worker?.join(500)
        record?.release()
        record = null
    }

    private companion object { const val CHUNK = 960 } // 5 ms
}
