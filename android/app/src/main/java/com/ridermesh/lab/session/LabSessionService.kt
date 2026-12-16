package com.ridermesh.lab.session

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import com.ridermesh.lab.MainActivity
import com.ridermesh.lab.ui.LabModel

/** Session engine survives Activity recreation; its protocol state is confined to a worker. */
object LabSession {
    private var instance: LabModel? = null
    fun model(app: Application): LabModel {
        check(Looper.myLooper() == Looper.getMainLooper())
        return instance ?: LabModel(app).also { instance = it }
    }
}

class LabSessionService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val model get() = LabSession.model(application)
    private var wake: PowerManager.WakeLock? = null
    private var active = false
    private var notification: Notification? = null
    private val expiration = Runnable {
        model.reset("20-minute lab session limit reached; start a new session")
        stopSelf()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            model.reset("Stopped from notification")
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_START_VOICE) {
            if (!active) {
                model.voiceError("Connect devices before starting voice")
                stopSelf()
                return START_NOT_STICKY
            }
            try {
                check(Build.VERSION.SDK_INT >= 29) { "Voice requires Android 10 or later" }
                check(checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    "Microphone permission required"
                }
                val n = requireNotNull(notification)
                // Promote only on an explicit visible-Activity request. The type
                // stays authorized until session end, but capture happens only on
                // Start voice; stop/mute are managed by the voice engine.
                if (Build.VERSION.SDK_INT >= 30) {
                    startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
                } else {
                    startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
                }
                model.startVoice()
            } catch (e: Exception) {
                model.voiceError("Microphone service unavailable: ${e.message}")
            }
            return START_NOT_STICKY
        }
        val role = intent?.getStringExtra(EXTRA_ROLE)
        if (role == null || (role != "Advertise" && role != "Discover")) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (active) return START_NOT_STICKY
        try {
            val channel = NotificationChannel(CHANNEL, "RiderMesh active connection", NotificationManager.IMPORTANCE_LOW)
            requireNotNull(getSystemService(NotificationManager::class.java)).createNotificationChannel(channel)
            val open = PendingIntent.getActivity(this, 1,
                Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val stop = PendingIntent.getService(this, 2,
                Intent(this, LabSessionService::class.java).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val n = Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("RiderMesh lab session")
                .setContentText("Active local session · open to control voice")
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel, "Stop session", stop).build())
                .build()
            notification = n
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            } else {
                startForeground(NOTIFICATION_ID, n)
            }
            val power = requireNotNull(getSystemService(PowerManager::class.java))
            wake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "com.ridermesh.lab:ActiveTest").apply {
                setReferenceCounted(false)
                acquire(SESSION_LIMIT_MS + 5_000L)
            }
            active = true
            model.serviceStarted(wake?.isHeld == true)
            handler.postDelayed(expiration, SESSION_LIMIT_MS)
            model.startRole(role)
        } catch (e: Exception) {
            releaseWake()
            model.reset("Unable to start background test: " + e.javaClass.simpleName + ": " + e.message)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun releaseWake() {
        val lock = wake
        wake = null
        if (lock?.isHeld == true) runCatching { lock.release() }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        releaseWake()
        active = false
        model.serviceStopped()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    companion object {
        const val EXTRA_ROLE = "role"
        const val ACTION_START_VOICE = "com.ridermesh.lab.START_VOICE"
        private const val ACTION_STOP = "com.ridermesh.lab.STOP_SESSION"
        private const val CHANNEL = "ridermesh_session"
        private const val NOTIFICATION_ID = 301
        private const val SESSION_LIMIT_MS = 20 * 60 * 1000L
    }
}
