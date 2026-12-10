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

/** shortSide = 0 significa resolución nativa. bitrateMbps = 0 significa automático. */
data class CastConfig(
    val host: String,
    val code: String,
    val shortSide: Int,
    val fps: Int,
    val bitrateMbps: Int,
    val audio: AudioMode,
) {
    val bitrateBps: Int
        get() = 1_000_000 * when {
            bitrateMbps > 0 -> bitrateMbps
            shortSide == 480 -> if (fps > 30) 2 else 1
            shortSide == 720 -> if (fps > 30) 5 else 3
            shortSide == 1080 -> if (fps > 30) 8 else 5
            else -> if (fps > 30) 12 else 8
        }
}

data class FrameSize(val width: Int, val height: Int)

object Screen {
    @Suppress("DEPRECATION")
    fun metrics(context: Context): DisplayMetrics {
        val dm = context.getSystemService(DisplayManager::class.java)
        return DisplayMetrics().also { dm.getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(it) }
    }

    /** Conserva la proporción y redondea a múltiplos de 16 (requisito habitual del codificador). */
    fun scale(width: Int, height: Int, shortSide: Int): FrameSize {
        val short = min(width, height)
        val factor = if (shortSide == 0 || shortSide >= short) 1.0 else shortSide.toDouble() / short
        fun align(v: Int) = max(16, (v * factor / 16).roundToInt() * 16)
        return FrameSize(align(width), align(height))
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
