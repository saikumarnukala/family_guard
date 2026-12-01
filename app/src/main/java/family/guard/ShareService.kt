package family.guard

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class ShareService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val app get() = application as GuardApp
    private var started = false
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") { app.repository.stopSharing(); stopSelf(); return START_NOT_STICKY }
        if (started || intent == null) return START_NOT_STICKY
        started = true
        val sessionId = intent.getStringExtra("sessionId") ?: run { stopSelf(); return START_NOT_STICKY }
        val kind = intent.getStringExtra("kind") ?: "screen"
        val notificationManager = getSystemService(NotificationManager::class.java)
        notificationManager.createNotificationChannel(NotificationChannel("sharing", "Visible live sharing", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 1, Intent(this, ShareService::class.java).setAction("STOP"), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = NotificationCompat.Builder(this, "sharing").setSmallIcon(family.guard.R.drawable.ic_shield)
            .setContentTitle("FamilyGuard • $kind sharing")
            .setContentText("Your parent can receive your $kind. Tap Stop to end sharing.")
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, "Stop sharing", stop).build()
        val type = when (kind) {
            "camera" -> if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA else 0
            "microphone" -> if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
            else -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        }
        try {
            startForeground(20, notification, type)
            val projection = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra("projection", Intent::class.java)
                else @Suppress("DEPRECATION") (intent.getParcelableExtra("projection") as? Intent)
            if (app.repository.state.value.live?.id != sessionId || !app.repository.respondShare(sessionId, true)) {
                stopSelf(); return START_NOT_STICKY
            }
            var mediaStarted = false
            scope.launch {
                app.repository.state.collect { state ->
                    val live = state.live
                    if (live?.id != sessionId || !state.connected) stopSelf()
                    else if (live.accepted && !mediaStarted) {
                        mediaStarted = true; app.rtc.startChild(sessionId, kind, projection)
                    }
                }
            }
            scope.launch {
                // Local ceiling also stops capture if signaling becomes unreachable.
                delay(600_000); app.repository.stopSharing(); stopSelf()
            }
        } catch (e: Exception) {
            app.repository.stopSharing(); app.repository.notice("Could not start sharing: ${e.message}"); stopSelf()
        }
        return START_NOT_STICKY
    }
    override fun onTaskRemoved(rootIntent: Intent?) { app.repository.stopSharing(); stopSelf() }
    override fun onDestroy() {
        scope.cancel(); app.rtc.stop()
        if (app.repository.state.value.live != null) app.repository.stopSharing()
        if (!app.repository.appVisible) app.repository.disconnect()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
