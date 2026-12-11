package live.mrnode.cast

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import kotlin.concurrent.thread
import kotlin.math.max

/** PCM 48 kHz estéreo en bloques de 10 ms. Con proyección captura el audio interno; sin ella, el micrófono. */
class AudioPump(private val projection: MediaProjection?, private val send: (ByteArray) -> Unit) {
    @Volatile private var active = false
    @Volatile var paused = false
    private var record: AudioRecord? = null
    private var worker: Thread? = null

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
            .setBufferSizeInBytes(max(minBuffer * 2, CHUNK * 4))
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
            val buffer = ByteArray(CHUNK)
            while (active) {
                val read = rec.read(buffer, 0, buffer.size)
                if (read < 0) break
                if (read > 0 && !paused) send(buffer.copyOf(read - read % 4))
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

    private companion object { const val CHUNK = 1920 } // 10 ms
}
