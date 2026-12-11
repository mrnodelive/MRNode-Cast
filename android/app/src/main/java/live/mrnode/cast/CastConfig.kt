package live.mrnode.cast

import android.content.Context
import android.hardware.display.DisplayManager
import android.media.MediaCodecList
import android.util.DisplayMetrics
import android.view.Display
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class AudioMode(val label: String, val internal: Boolean, val mic: Boolean) {
    NONE("Sin audio", false, false),
    INTERNAL("Interno", true, false),
    MIC("Micrófono", false, true),
    BOTH("Ambos", true, true),
}

enum class VideoMode(val label: String, val hint: String) {
    BALANCED("Equilibrado", "Reparte la pérdida entre nitidez y fluidez."),
    GAMING("Juegos", "Más bitrate y prioridad a la fluidez. Necesita buena WiFi."),
    SHARP("Nitidez", "Mantiene la resolución; puede bajar los FPS."),
}

/** shortSide = 0 significa resolución nativa. bitrateMbps = 0 significa automático. */
data class CastConfig(
    val host: String,
    val code: String,
    val shortSide: Int,
    val fps: Int,
    val bitrateMbps: Int,
    val audio: AudioMode,
    val mode: VideoMode,
    val realtime: Boolean,
    val direct: Boolean,
    val audioKbps: Int,
) {
    val bitrateBps: Int
        get() {
            if (bitrateMbps > 0) return bitrateMbps * 1_000_000
            val base = when (shortSide) { 480 -> 2.0; 720 -> 4.0; 1080 -> 8.0; else -> 12.0 }
            val byFps = when { fps <= 30 -> 1.0; fps <= 60 -> 1.6; fps <= 90 -> 2.0; fps <= 120 -> 2.4; else -> 2.8 }
            val byMode = if (mode == VideoMode.GAMING) 1.25 else 1.0
            return (min(50.0, base * byFps * byMode) * 1_000_000).toInt()
        }
}

data class FrameSize(val width: Int, val height: Int)

data class Recommendation(val shortSide: Int, val fps: Int, val bitrateMbps: Int, val mode: VideoMode)

object Screen {
    @Suppress("DEPRECATION")
    fun metrics(context: Context): DisplayMetrics {
        val dm = context.getSystemService(DisplayManager::class.java)
        return DisplayMetrics().also { dm.getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(it) }
    }

    fun maxRefreshRate(context: Context): Int {
        val display = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        return display.supportedModes.maxOf { it.refreshRate }.roundToInt()
    }

    /** Conserva la proporción y redondea a múltiplos de 16 (requisito habitual del codificador). */
    fun scale(width: Int, height: Int, shortSide: Int): FrameSize {
        val short = min(width, height)
        val factor = if (shortSide == 0 || shortSide >= short) 1.0 else shortSide.toDouble() / short
        fun align(v: Int) = max(16, (v * factor / 16).roundToInt() * 16)
        return FrameSize(align(width), align(height))
    }

    /**
     * Estimación a partir de la pantalla y del codificador; no es una prueba de rendimiento.
     * 1080p solo si el codificador tiene margen (el doble de FPS), porque el juego también usa el teléfono.
     */
    fun recommend(width: Int, height: Int, refreshRate: Int): Recommendation {
        val short = min(width, height)
        val side = when {
            short >= 1080 && h264Supports(scale(width, height, 1080), 120) -> 1080
            short >= 720 -> 720
            short >= 480 -> 480
            else -> 0
        }
        val fps = if (refreshRate >= 59 && h264Supports(scale(width, height, side), 60)) 60 else 30
        return Recommendation(side, fps, 0, VideoMode.BALANCED)
    }

    fun h264Supports(size: FrameSize, fps: Int): Boolean {
        val long = max(size.width, size.height)
        val short = min(size.width, size.height)
        return MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .filter { it.isEncoder && it.supportedTypes.any { t -> t.equals("video/avc", true) } }
            .any {
                val caps = it.getCapabilitiesForType("video/avc").videoCapabilities
                caps.areSizeAndRateSupported(long, short, fps.toDouble()) ||
                    caps.areSizeAndRateSupported(short, long, fps.toDouble())
            }
    }
}

/** Estado que observa la interfaz. Solo dice "transmitiendo" cuando WebRTC está conectado. */
object CastStatus {
    var running by mutableStateOf(false)
    var live by mutableStateOf(false)
    var paused by mutableStateOf(false)
    var message by mutableStateOf("Listo para conectar")
    var warning by mutableStateOf("")
}
