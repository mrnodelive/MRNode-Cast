package live.mrnode.cast

import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import org.webrtc.*
import org.webrtc.audio.JavaAudioDeviceModule
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit

/**
 * Una sesión: señalización + captura de pantalla + WebRTC.
 * Todo el estado se toca desde el hilo "cast".
 */
class CastSession(
    private val context: Context,
    private val projection: MediaProjection,
    private val config: CastConfig,
    private val onFinished: () -> Unit,
) {
    private val thread = HandlerThread("cast").apply { start() }
    private val handler = Handler(thread.looper)
    private var stopped = false

    private var socket: WebSocket? = null
    private var client: OkHttpClient? = null
    private var egl: EglBase? = null
    private var factory: PeerConnectionFactory? = null
    private var peer: PeerConnection? = null
    private var videoSource: VideoSource? = null
    private var videoTrack: VideoTrack? = null
    private var audioSource: AudioSource? = null
    private var audioTrack: AudioTrack? = null
    private var textureHelper: SurfaceTextureHelper? = null
    private var surface: Surface? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var dataChannel: DataChannel? = null
    private var internalAudio: AudioPump? = null
    private val pendingIce = mutableListOf<IceCandidate>()
    private var remoteReady = false
    private var contentSize: FrameSize? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var direct: DirectStream? = null

    // Cada segundo envía al PC cuántos FPS captura y codifica el teléfono (para diagnosticar tirones).
    private val statsTask: Runnable = object : Runnable {
        override fun run() {
            if (stopped) return
            peer?.getStats { report ->
                val data = JSONObject()
                for (stat in report.statsMap.values) {
                    val m = stat.members
                    if (m["kind"] != "video") continue
                    if (stat.type == "media-source") data.put("captureFps", m["framesPerSecond"])
                    if (stat.type == "outbound-rtp") {
                        data.put("sendFps", m["framesPerSecond"])
                        data.put("encoder", m["encoderImplementation"])
                        data.put("limit", m["qualityLimitationReason"])
                    }
                }
                handler.post { if (!stopped) send(JSONObject().put("type", "stats").put("data", data)) }
            }
            handler.postDelayed(this, 1000)
        }
    }

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() = finish("Android detuvo la captura")

        override fun onCapturedContentResize(width: Int, height: Int) {
            contentSize = FrameSize(width, height)
            resize(width, height)
        }
    }

    // Antes de Android 14 la rotación se detecta con DisplayListener.
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            val m = Screen.metrics(context)
            resize(m.widthPixels, m.heightPixels)
        }
    }

    fun start() {
        handler.post {
            projection.registerCallback(projectionCallback, handler)
            connect()
        }
    }

    fun stop() = finish("Transmisión detenida")

    fun setPaused(paused: Boolean) {
        handler.post {
            if (stopped) return@post
            videoTrack?.setEnabled(!paused)
            audioTrack?.setEnabled(!paused)
            internalAudio?.paused = paused
            direct?.paused = paused
            CastStatus.paused = paused
        }
    }

    // --- Señalización ---

    private fun connect() {
        CastStatus.message = "Conectando con ${config.host}…"
        val builder = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .pingInterval(5, TimeUnit.SECONDS)
        // Una WiFi sin Internet no es la red por defecto: hay que usarla explícitamente.
        val cm = context.getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        cm.allNetworks.firstOrNull { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
            ?.let { builder.socketFactory(it.socketFactory) }
        val http = builder.build()
        client = http

        val request = try {
            Request.Builder().url("ws://${config.host}:8765").build()
        } catch (e: IllegalArgumentException) {
            finish("La dirección IP no es válida")
            return
        }
        socket = http.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                send(
                    JSONObject().put("type", "hello").put("protocol", 1)
                        .put("code", config.code).put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
                )
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handler.post { if (!stopped) runCatching { handle(JSONObject(text)) }.onFailure { finish("Error: ${it.message}") } }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = finish("El PC cerró la conexión")

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) =
                finish("No se pudo conectar. Revisa IP, WiFi y firewall del PC")
        })
    }

    private fun send(message: JSONObject) {
        socket?.send(message.toString())
    }

    private fun handle(msg: JSONObject) {
        when (msg.getString("type")) {
            "welcome" -> {
                send(
                    JSONObject().put("type", "config").put("realtime", config.realtime && !config.direct)
                        .put("engine", if (config.direct) "direct" else "webrtc")
                )
                if (config.direct) startDirect() else startStreaming()
            }
            "keyframe" -> direct?.requestKeyFrame()
            "error" -> finish(msg.optString("message", "El PC rechazó la conexión"))
            "answer" -> peer?.setRemoteDescription(sdpObserver {
                handler.post {
                    remoteReady = true
                    pendingIce.forEach { peer?.addIceCandidate(it) }
                    pendingIce.clear()
                }
            }, SessionDescription(SessionDescription.Type.ANSWER, msg.getString("sdp")))
            "ice" -> {
                val c = msg.getJSONObject("candidate")
                val candidate = IceCandidate(c.getString("sdpMid"), c.getInt("sdpMLineIndex"), c.getString("candidate"))
                if (remoteReady) peer?.addIceCandidate(candidate) else pendingIce.add(candidate)
            }
        }
    }

    // --- Captura y WebRTC ---

    private fun startStreaming() {
        // Tiempo real: se pide al receptor mostrar cada cuadro apenas llega, sin guardarlo.
        @Suppress("DEPRECATION")
        val options = PeerConnectionFactory.InitializationOptions.builder(context)
            .setFieldTrials(if (config.realtime) "WebRTC-ForceSendPlayoutDelay/min_ms:0,max_ms:0/" else "")
            .createInitializationOptions()
        PeerConnectionFactory.initialize(options)
        val eglBase = EglBase.create()
        egl = eglBase
        val adm = JavaAudioDeviceModule.builder(context)
            .setAudioSource(MediaRecorder.AudioSource.MIC)
            .createAudioDeviceModule()
        // WebRTC codifica con MediaCodec (hardware) a través de esta fábrica.
        val f = PeerConnectionFactory.builder()
            .setAudioDeviceModule(adm)
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(eglBase.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(eglBase.eglBaseContext))
            .createPeerConnectionFactory()
        adm.release()
        factory = f

        val rtc = PeerConnection.RTCConfiguration(emptyList<PeerConnection.IceServer>()) // solo LAN
        rtc.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        val pc = f.createPeerConnection(rtc, observer) ?: return finish("No se pudo iniciar WebRTC")
        peer = pc

        keepWifiAwake()
        addVideo(f, pc, eglBase)
        handler.postDelayed(statsTask, 1000)

        if (config.audio.mic) {
            val source = f.createAudioSource(MediaConstraints())
            val track = f.createAudioTrack("mic", source)
            // En tiempo real el micrófono va aparte para que el vídeo no espere al audio.
            pc.addTrack(track, listOf(if (config.realtime) "mrnode-mic" else "mrnode"))
            audioSource = source
            audioTrack = track
        }
        if (config.audio.internal) {
            val init = DataChannel.Init().apply { ordered = true; maxRetransmits = 2 }
            val channel = pc.createDataChannel("mrnode-audio", init)
            dataChannel = channel
            try {
                internalAudio = AudioPump(projection, config.audioKbps * 1000) { data ->
                    // Si la red se atasca se descarta audio en vez de acumular retraso.
                    if (channel.state() == DataChannel.State.OPEN && channel.bufferedAmount() < 64_000) {
                        channel.send(DataChannel.Buffer(ByteBuffer.wrap(data), true))
                    }
                }.also { it.start() }
            } catch (e: Exception) {
                CastStatus.warning = "Audio interno no disponible: ${e.message}"
            }
        }

        pc.createOffer(object : SimpleSdpObserver() {
            override fun onCreateSuccess(description: SessionDescription) {
                handler.post {
                    if (stopped) return@post
                    pc.setLocalDescription(sdpObserver {
                        send(JSONObject().put("type", "offer").put("sdp", description.description))
                    }, description)
                }
            }
        }, MediaConstraints())
    }

    private fun startDirect() {
        val webSocket = socket ?: return
        keepWifiAwake()
        val metrics = Screen.metrics(context)
        val full = contentSize ?: FrameSize(metrics.widthPixels, metrics.heightPixels)
        val stream = DirectStream(context, projection, config, webSocket, handler, {
            CastStatus.live = true
            CastStatus.message = "Transmitiendo (motor directo)"
        }, { finish(it) })
        direct = stream
        stream.start(full.width, full.height)
        if (Build.VERSION.SDK_INT < 34) {
            context.getSystemService(DisplayManager::class.java).registerDisplayListener(displayListener, handler)
        }
    }

    // El ahorro de energía del WiFi provoca pausas periódicas.
    private fun keepWifiAwake() {
        @Suppress("DEPRECATION")
        val lockMode = if (Build.VERSION.SDK_INT >= 34) WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        else WifiManager.WIFI_MODE_FULL_HIGH_PERF
        wifiLock = context.getSystemService(WifiManager::class.java)
            .createWifiLock(lockMode, "mrnode:cast")
            .apply { acquire() }
    }

    private fun addVideo(f: PeerConnectionFactory, pc: PeerConnection, eglBase: EglBase) {
        val metrics = Screen.metrics(context)
        val full = contentSize ?: FrameSize(metrics.widthPixels, metrics.heightPixels)
        val size = Screen.scale(full.width, full.height, config.shortSide)

        // "Pantalla compartida" optimiza para texto quieto; para movimiento se trata como vídeo.
        val source = f.createVideoSource(config.mode == VideoMode.SHARP)
        source.adaptOutputFormat(size.width, size.height, config.fps)
        val helper = SurfaceTextureHelper.create("screen", eglBase.eglBaseContext)
        helper.setTextureSize(size.width, size.height)
        val target = Surface(helper.surfaceTexture)
        source.capturerObserver.onCapturerStarted(true)
        helper.startListening { frame -> source.capturerObserver.onFrameCaptured(frame) }
        virtualDisplay = projection.createVirtualDisplay(
            "MRNodeCast", size.width, size.height, metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, target, null, handler
        )
        videoSource = source
        textureHelper = helper
        surface = target
        if (Build.VERSION.SDK_INT < 34) {
            context.getSystemService(DisplayManager::class.java).registerDisplayListener(displayListener, handler)
        }

        val track = f.createVideoTrack("screen", source)
        videoTrack = track
        val sender = pc.addTrack(track, listOf("mrnode"))
        val parameters = sender.parameters
        parameters.degradationPreference = when (config.mode) {
            VideoMode.GAMING -> RtpParameters.DegradationPreference.MAINTAIN_FRAMERATE
            VideoMode.SHARP -> RtpParameters.DegradationPreference.MAINTAIN_RESOLUTION
            VideoMode.BALANCED -> RtpParameters.DegradationPreference.BALANCED
        }
        val max = config.bitrateBps
        // En "Juegos" se fija un suelo alto para que un movimiento brusco no hunda la calidad.
        val floor = if (config.mode == VideoMode.GAMING) max / 3 else 500_000
        parameters.encodings.forEach {
            it.maxBitrateBps = max
            it.minBitrateBps = floor
            it.maxFramerate = config.fps
        }
        sender.setParameters(parameters)
        pc.setBitrate(floor, if (config.mode == VideoMode.GAMING) max / 4 * 3 else max / 2, max)
    }

    private fun resize(width: Int, height: Int) {
        direct?.let {
            it.resize(width, height)
            return
        }
        val display = virtualDisplay ?: return
        val size = Screen.scale(width, height, config.shortSide)
        textureHelper?.setTextureSize(size.width, size.height)
        display.resize(size.width, size.height, Screen.metrics(context).densityDpi)
        display.surface = surface
        videoSource?.adaptOutputFormat(size.width, size.height, config.fps)
    }

    private val observer = object : PeerConnection.Observer {
        override fun onIceCandidate(candidate: IceCandidate) {
            val json = JSONObject().put("candidate", candidate.sdp)
                .put("sdpMid", candidate.sdpMid).put("sdpMLineIndex", candidate.sdpMLineIndex)
            handler.post { send(JSONObject().put("type", "ice").put("candidate", json)) }
        }

        override fun onConnectionChange(newState: PeerConnection.PeerConnectionState) {
            handler.post {
                if (stopped) return@post
                when (newState) {
                    PeerConnection.PeerConnectionState.CONNECTED -> {
                        CastStatus.live = true
                        CastStatus.message = "Transmitiendo"
                    }
                    PeerConnection.PeerConnectionState.DISCONNECTED -> {
                        CastStatus.live = false
                        CastStatus.message = "Reconectando…"
                    }
                    PeerConnection.PeerConnectionState.FAILED -> finish("Se perdió la conexión")
                    else -> {}
                }
            }
        }

        override fun onSignalingChange(state: PeerConnection.SignalingState) {}
        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {}
        override fun onIceConnectionReceivingChange(receiving: Boolean) {}
        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {}
        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) {}
        override fun onAddStream(stream: MediaStream) {}
        override fun onRemoveStream(stream: MediaStream) {}
        override fun onDataChannel(channel: DataChannel) {}
        override fun onRenegotiationNeeded() {}
    }

    private fun sdpObserver(onSet: () -> Unit) = object : SimpleSdpObserver() {
        override fun onSetSuccess() = onSet()
    }

    private open inner class SimpleSdpObserver : SdpObserver {
        override fun onCreateSuccess(description: SessionDescription) {}
        override fun onSetSuccess() {}
        override fun onCreateFailure(error: String?) = finish("Error WebRTC: $error")
        override fun onSetFailure(error: String?) = finish("Error WebRTC: $error")
    }

    private fun finish(reason: String) {
        handler.post {
            if (stopped) return@post
            stopped = true
            CastStatus.message = reason
            handler.removeCallbacks(statsTask)
            wifiLock?.let { if (it.isHeld) it.release() }
            socket?.close(1000, "bye")
            client?.dispatcher?.executorService?.shutdown()

            context.getSystemService(DisplayManager::class.java).unregisterDisplayListener(displayListener)
            internalAudio?.stop()
            direct?.stop()
            virtualDisplay?.release()
            textureHelper?.stopListening()
            videoSource?.capturerObserver?.onCapturerStopped()
            peer?.dispose() // también libera las pistas añadidas
            dataChannel?.dispose()
            videoTrack?.dispose()
            audioTrack?.dispose()
            videoSource?.dispose()
            audioSource?.dispose()
            surface?.release()
            textureHelper?.dispose()
            factory?.dispose()
            egl?.release()
            projection.unregisterCallback(projectionCallback)
            projection.stop()

            onFinished()
            thread.quitSafely()
        }
    }
}
