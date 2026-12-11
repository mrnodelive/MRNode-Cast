package live.mrnode.cast

import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.os.Bundle
import android.os.Handler
import android.view.Surface
import okhttp3.WebSocket
import okio.ByteString.Companion.toByteString

/**
 * Motor directo: la pantalla se dibuja en la superficie del codificador (sin copias intermedias)
 * y el H.264 viaja por la misma conexión local. Todo se llama desde el hilo "cast".
 * Cada mensaje lleva un byte de tipo: 2 cuadro clave, 3 cuadro normal, 4 a 7 audio (ver AudioPump).
 */
class DirectStream(
    private val context: Context,
    private val projection: MediaProjection,
    private val config: CastConfig,
    private val socket: WebSocket,
    private val handler: Handler,
    private val onLive: () -> Unit,
    private val fail: (String) -> Unit,
) {
    private var codec: MediaCodec? = null
    private var surface: Surface? = null
    private var display: VirtualDisplay? = null
    private var size: FrameSize? = null
    private val audio = mutableListOf<AudioPump>()
    private var parameterSets = ByteArray(0)
    private var waitingKey = false
    private var live = false

    @Volatile var paused = false
        set(value) {
            field = value
            audio.forEach { it.paused = value }
            if (!value) requestKeyFrame()
        }

    // Si la red se atasca se descartan cuadros en vez de acumular retraso (~150 ms de cola).
    private val queueLimit = config.bitrateBps / 8L * 150 / 1000 + 64_000

    fun start(width: Int, height: Int) {
        resize(width, height)
        if (config.audio.internal) startAudio(projection)
        if (config.audio.mic) startAudio(null)
    }

    private fun startAudio(source: MediaProjection?) {
        try {
            // El audio pesa poco: se descarta mucho más tarde que el vídeo para que no se corte.
            audio += AudioPump(source, config.audioKbps * 1000) { data ->
                if (socket.queueSize() < queueLimit + 512_000) socket.send(data.toByteString())
            }.also { it.start() }
        } catch (e: Exception) {
            CastStatus.warning = "Audio no disponible: ${e.message}"
        }
    }

    /** También se usa al girar el teléfono: el codificador necesita crearse con el tamaño nuevo. */
    fun resize(width: Int, height: Int) {
        val next = Screen.scale(width, height, config.shortSide)
        if (next == size) return
        size = next
        val old = codec
        val oldSurface = surface

        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, next.width, next.height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, config.bitrateBps)
            setInteger(MediaFormat.KEY_FRAME_RATE, config.fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            setInteger(MediaFormat.KEY_PRIORITY, 0)
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000)
            // Limita los FPS dentro del propio codificador.
            setFloat("max-fps-to-encoder", config.fps.toFloat())
        }
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        encoder.setCallback(callback, handler)
        encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val input = encoder.createInputSurface()
        encoder.start()
        codec = encoder
        surface = input
        waitingKey = false

        val dpi = Screen.metrics(context).densityDpi
        val current = display
        if (current == null) {
            display = projection.createVirtualDisplay(
                "MRNodeCast", next.width, next.height, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, input, null, handler
            )
        } else {
            current.resize(next.width, next.height, dpi)
            current.surface = input
        }
        release(old, oldSurface)
    }

    fun requestKeyFrame() {
        runCatching {
            codec?.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
        }
    }

    private val callback = object : MediaCodec.Callback() {
        override fun onInputBufferAvailable(codec: MediaCodec, index: Int) {}
        override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) {}

        override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
            if (codec !== this@DirectStream.codec) return
            runCatching {
                val buffer = codec.getOutputBuffer(index) ?: return
                buffer.position(info.offset)
                buffer.limit(info.offset + info.size)
                val data = ByteArray(info.size)
                buffer.get(data)
                codec.releaseOutputBuffer(index, false)
                deliver(data, info.flags)
            }.onFailure { fail("Error del codificador: ${it.message}") }
        }

        override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) {
            if (codec === this@DirectStream.codec) fail("Error del codificador: ${e.message}")
        }
    }

    private fun deliver(data: ByteArray, flags: Int) {
        if (flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
            parameterSets = data
            return
        }
        if (paused || data.isEmpty()) return
        val key = flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
        if (socket.queueSize() > queueLimit) {
            waitingKey = true
            return
        }
        // Tras descartar un cuadro, los siguientes no sirven hasta el próximo cuadro clave.
        if (waitingKey && !key) {
            requestKeyFrame()
            return
        }
        waitingKey = false
        socket.send(if (key) packet(2, parameterSets + data) else packet(3, data))
        if (!live) {
            live = true
            onLive()
        }
    }

    private fun packet(type: Int, data: ByteArray) = (byteArrayOf(type.toByte()) + data).toByteString()

    private fun release(encoder: MediaCodec?, input: Surface?) {
        runCatching { encoder?.stop() }
        runCatching { encoder?.release() }
        input?.release()
    }

    fun stop() {
        audio.forEach { it.stop() }
        audio.clear()
        display?.release()
        display = null
        val encoder = codec
        codec = null
        release(encoder, surface)
    }
}
