package live.mrnode.cast

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.ServiceCompat

/** Servicio en primer plano que mantiene viva la captura. */
class CastService : Service() {
    private var session: CastSession? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> start(intent)
            ACTION_PAUSE -> session?.setPaused(!CastStatus.paused)
            else -> session?.stop() ?: stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun start(intent: Intent) {
        if (session != null) return
        val config = pendingConfig ?: return stopSelf()
        @Suppress("DEPRECATION")
        val data = intent.getParcelableExtra<Intent>(EXTRA_DATA) ?: return stopSelf()

        try {
            var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            if (config.audio.mic && Build.VERSION.SDK_INT >= 30) {
                type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            ServiceCompat.startForeground(this, 1, notification(), type)

            val projection = getSystemService(MediaProjectionManager::class.java)
                .getMediaProjection(intent.getIntExtra(EXTRA_CODE, Activity.RESULT_CANCELED), data)
                ?: error("Permiso de captura no concedido")

            CastStatus.running = true
            session = CastSession(applicationContext, projection, config) {
                Handler(Looper.getMainLooper()).post {
                    session = null
                    reset()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }.also { it.start() }
        } catch (e: Exception) {
            CastStatus.message = "No se pudo iniciar: ${e.message}"
            reset()
            stopSelf()
        }
    }

    private fun reset() {
        CastStatus.running = false
        CastStatus.live = false
        CastStatus.paused = false
    }

    override fun onDestroy() {
        session?.stop()
        super.onDestroy()
    }

    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Transmisión", NotificationManager.IMPORTANCE_LOW)
        )
        val stop = PendingIntent.getService(
            this, 0, Intent(this, CastService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("MRNode Cast")
            .setContentText("Compartiendo tu pantalla")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Detener", stop).build())
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL = "cast"
        const val ACTION_START = "start"
        const val ACTION_PAUSE = "pause"
        const val ACTION_STOP = "stop"
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        var pendingConfig: CastConfig? = null

        fun intent(context: Context, action: String) = Intent(context, CastService::class.java).setAction(action)
    }
}
