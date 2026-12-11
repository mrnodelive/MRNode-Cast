package live.mrnode.cast

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Background = Color(0xFF111114)
private val Panel = Color(0xFF29292F)
private val Red = Color(0xFFB91C2C)
private val LightRed = Color(0xFFF05260)
private val Muted = Color(0xFFB5B5BD)
private val Connected = Color(0xFF16A36B)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Red, onPrimary = Color.White, background = Background,
                    surface = Panel, secondaryContainer = Red, onSecondaryContainer = Color.White,
                )
            ) {
                Surface(Modifier.fillMaxSize(), color = Background) { CastScreen() }
            }
        }
    }
}

@Composable
private fun CastScreen() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("cast", 0) }
    var host by remember { mutableStateOf(prefs.getString("host", "") ?: "") }
    var code by remember { mutableStateOf("") }
    var audio by remember { mutableStateOf(AudioMode.entries[prefs.getInt("audio", 1)]) }

    val metrics = remember { Screen.metrics(context) }
    val refreshRate = remember { Screen.maxRefreshRate(context) }
    val screenShort = minOf(metrics.widthPixels, metrics.heightPixels)
    val best = remember { Screen.recommend(metrics.widthPixels, metrics.heightPixels, refreshRate) }

    // Nunca se permite superar la pantalla del teléfono.
    fun resolutionAllowed(value: Int) = value == 0 || value <= screenShort
    fun fpsAllowed(value: Int) = value == 30 || value <= refreshRate + 1

    // Sin ajustes guardados (o si ya no son válidos) se usa lo recomendado.
    var shortSide by remember {
        mutableIntStateOf(prefs.getInt("res", best.shortSide).takeIf { resolutionAllowed(it) } ?: best.shortSide)
    }
    var fps by remember { mutableIntStateOf(prefs.getInt("fps", best.fps).takeIf { fpsAllowed(it) } ?: best.fps) }
    var bitrate by remember { mutableIntStateOf(prefs.getInt("bitrate", best.bitrateMbps)) }
    var mode by remember { mutableStateOf(VideoMode.entries[prefs.getInt("mode", best.mode.ordinal)]) }

    var realtime by remember { mutableStateOf(prefs.getBoolean("realtime", false)) }

    var direct by remember { mutableStateOf(prefs.getBoolean("direct", false)) }

    var audioKbps by remember { mutableIntStateOf(prefs.getInt("audioKbps", 96)) }

    val size = Screen.scale(metrics.widthPixels, metrics.heightPixels, shortSide)
    val supported = remember(size, fps) { Screen.h264Supports(size, fps) }

    val captureLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            CastStatus.warning = ""
            context.startForegroundService(
                CastService.intent(context, CastService.ACTION_START)
                    .putExtra(CastService.EXTRA_CODE, result.resultCode)
                    .putExtra(CastService.EXTRA_DATA, data)
            )
        } else {
            CastStatus.message = "No autorizaste la captura de pantalla"
        }
    }

    fun askCapture() {
        val manager = context.getSystemService(MediaProjectionManager::class.java)
        captureLauncher.launch(manager.createScreenCaptureIntent())
    }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val micOk = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (audio != AudioMode.NONE && !micOk) {
            CastStatus.message = "Falta el permiso de audio (o elige \"Sin audio\")"
        } else {
            askCapture()
        }
    }

    fun start() {
        prefs.edit().putString("host", host).putInt("res", shortSide).putInt("fps", fps)
            .putInt("bitrate", bitrate).putInt("audio", audio.ordinal)
            .putInt("mode", mode.ordinal).putBoolean("realtime", realtime).putBoolean("direct", direct).putInt("audioKbps", audioKbps).apply()
        CastService.pendingConfig = CastConfig(host.trim(), code, shortSide, fps, bitrate, audio, mode, realtime, direct, audioKbps)
        val needed = buildList {
            if (audio != AudioMode.NONE) add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (needed.isEmpty()) askCapture() else permissionLauncher.launch(needed.toTypedArray())
    }

    Column(
        Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Image(painterResource(R.drawable.logo), contentDescription = "Logo de MRNode", modifier = Modifier.size(56.dp))
            Text("MRNode Cast", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = Color.White)
        }
        Text(CastStatus.message, color = if (CastStatus.live) Connected else LightRed)
        if (CastStatus.warning.isNotEmpty()) Text(CastStatus.warning, color = LightRed)

        val editable = !CastStatus.running
        Section("Conexión") {
            OutlinedTextField(
                value = host, onValueChange = { host = it }, enabled = editable, singleLine = true,
                label = { Text("IP del PC") }, placeholder = { Text("192.168.1.20") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = code, onValueChange = { v -> code = v.filter { it.isDigit() }.take(6) },
                enabled = editable, singleLine = true, label = { Text("Código que muestra el PC") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Section(
            "Vídeo",
            trailing = {
                // Leyenda del punto verde; al tocarla se aplica todo lo recomendado.
                Row(
                    Modifier.clickable(enabled = editable, onClickLabel = "Aplicar lo recomendado") {
                        shortSide = best.shortSide
                        fps = best.fps
                        bitrate = best.bitrateMbps
                        mode = best.mode
                    }.padding(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    GreenDot()
                    Text("Recomendado", color = Connected, fontSize = 11.sp)
                }
            },
        ) {
            Text("Pantalla: ${metrics.widthPixels} × ${metrics.heightPixels} · hasta $refreshRate Hz", color = Muted)
            Choices(listOf(false to "Motor estándar", true to "Motor directo (juegos)"), direct, editable) { direct = it }
            if (direct) {
                Text("Menos trabajo para el teléfono y sin búfer. Nuevo: si falla, usa el estándar.", color = Muted, fontSize = 12.sp)
            } else {
                Choices(VideoMode.entries.map { it to it.label }, mode, editable, recommended = best.mode) { mode = it }
                Text(mode.hint, color = Muted, fontSize = 12.sp)
            }
            Choices(
                listOf(480 to "480p", 720 to "720p", 1080 to "1080p", 0 to "Nativa"), shortSide, editable,
                recommended = best.shortSide, allowed = { resolutionAllowed(it) },
            ) { shortSide = it }
            Choices(
                listOf(30, 60, 90, 120, 144).map { it to "$it FPS" }, fps, editable,
                recommended = best.fps, allowed = { fpsAllowed(it) },
            ) { fps = it }
            Choices(
                listOf(0 to "Bitrate auto") + listOf(2, 5, 8, 12, 20, 30, 50).map { it to "$it Mbps" }, bitrate, editable,
                recommended = best.bitrateMbps,
            ) { bitrate = it }
            if (!direct) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Tiempo real (opcional)", color = Color.White)
                        Text("Mínima latencia, sin guardar cuadros: puede dar saltos.", color = Muted, fontSize = 12.sp)
                    }
                    Switch(checked = realtime, onCheckedChange = { realtime = it }, enabled = editable)
                }
            }
            Text("Se enviará ${size.width} × ${size.height}", color = Muted)
            // 60 no divide exacto a 90 ni a 144 Hz: los cuadros salen desparejos.
            if (fps == 60 && (refreshRate == 90 || refreshRate == 144)) {
                Text("Para más fluidez, pon la pantalla del celular en 60 Hz al transmitir.", color = Muted, fontSize = 12.sp)
            }
            if (fps > 60) Text("Más de 60 FPS depende del teléfono; algunos limitan la captura a 60.", color = Muted, fontSize = 12.sp)
            if (!supported) Text("Tu codificador H.264 podría no soportar esta combinación.", color = LightRed)
        }
        Section("Audio") {
            Choices(AudioMode.entries.map { it to it.label }, audio, editable) { audio = it }
            if (audio != AudioMode.NONE) {
                Text("Calidad del audio", color = Muted, fontSize = 12.sp)
                Choices(listOf(64, 96, 128).map { it to "$it kbps" }, audioKbps, editable, recommended = 96) { audioKbps = it }
            }
        }

        if (CastStatus.running) {
            Button(
                onClick = { context.startService(CastService.intent(context, CastService.ACTION_PAUSE)) },
                enabled = CastStatus.live, modifier = Modifier.fillMaxWidth(),
            ) { Text(if (CastStatus.paused) "REANUDAR" else "PAUSAR") }
            OutlinedButton(
                onClick = { context.startService(CastService.intent(context, CastService.ACTION_STOP)) },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("DETENER") }
        } else {
            Button(onClick = { start() }, enabled = host.isNotBlank() && code.length == 6, modifier = Modifier.fillMaxWidth()) {
                Text("INICIAR TRANSMISIÓN")
            }
        }
        Promo()
        Text("MRNode Cast · Powered by MRNode", color = Muted, fontSize = 12.sp)
    }
}

@Composable
private fun Promo() {
    val browser = LocalUriHandler.current
    // runCatching: evita que la app se cierre si el teléfono no tiene navegador.
    fun open(url: String) { runCatching { browser.openUri(url) } }

    Section("MRNode Chat · Publicidad") {
        Text(
            "Mensajería descentralizada y cifrada de extremo a extremo, sin número ni correo. Para Windows y Android. Activar tu nodo cuesta 1 MRL.",
            color = Muted, fontSize = 13.sp,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { open("https://mrnode.live") }) { Text("Ir a la web", fontSize = 12.sp) }
            OutlinedButton(onClick = { open("https://www.paypal.com/donate/?hosted_button_id=3KN8HY4ECQQZA") }) { Text("Donar con PayPal", fontSize = 12.sp) }
        }
    }
}

@Composable
private fun Section(title: String, trailing: @Composable () -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(14.dp)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = LightRed, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            trailing()
        }
        content()
    }
}

@Composable
private fun GreenDot() {
    Box(Modifier.size(7.dp).background(Connected, CircleShape))
}

@Composable
private fun <T> Choices(
    options: List<Pair<T, String>>,
    selected: T,
    enabled: Boolean,
    recommended: T? = null,
    allowed: (T) -> Boolean = { true },
    onSelect: (T) -> Unit,
) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (value, label) ->
            val dot: (@Composable () -> Unit)? = if (value == recommended) ({ GreenDot() }) else null
            FilterChip(
                selected = value == selected,
                enabled = enabled && allowed(value),
                onClick = { onSelect(value) },
                label = { Text(label) },
                leadingIcon = dot,
            )
        }
    }
}
