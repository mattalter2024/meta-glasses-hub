package com.metaglasses.hub.core.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.metaglasses.hub.MainActivity
import com.metaglasses.hub.MetaGlassesHubApp

/**
 * Persistent Foreground Service keeping the Meta Glasses Hub DAT session, voice launcher,
 * TTS, MediaSession temple controls, and active applets alive while your phone stays locked in your pocket.
 */
class GlassesHubService : Service() {

    private var currentStatusText: String = "Standby — ready for glasses voice commands"

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val coordinator = (application as? MetaGlassesHubApp)?.coordinator

        when (intent?.action) {
            ACTION_STOP -> {
                coordinator?.onServiceRunningChanged(false)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_SUMMON_VOICE -> {
                coordinator?.summonVoiceLauncher()
            }
            ACTION_STOP_ACTIVE_APP -> {
                coordinator?.submitTextVoiceCommand("close app")
            }
            ACTION_UPDATE -> {
                intent.getStringExtra(EXTRA_STATUS_TEXT)?.let { currentStatusText = it }
            }
        }

        val notification = buildNotification(currentStatusText)
        startForegroundSafely(notification)
        coordinator?.onServiceRunningChanged(true)
        return START_STICKY
    }

    override fun onDestroy() {
        (application as? MetaGlassesHubApp)?.coordinator?.onServiceRunningChanged(false)
        super.onDestroy()
    }

    private fun startForegroundSafely(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            var fgsType = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT)
                == PackageManager.PERMISSION_GRANTED
            ) {
                fgsType = fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED
            ) {
                fgsType = fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            startForeground(NOTIFICATION_ID, notification, fgsType)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Meta Glasses Hub",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps your Meta smart glasses voice launcher and applets active hands-free."
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(statusText: String): Notification {
        val openUi = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val summonVoice = PendingIntent.getService(
            this,
            1,
            Intent(this, GlassesHubService::class.java).setAction(ACTION_SUMMON_VOICE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val closeApplet = PendingIntent.getService(
            this,
            2,
            Intent(this, GlassesHubService::class.java).setAction(ACTION_STOP_ACTIVE_APP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopHub = PendingIntent.getService(
            this,
            3,
            Intent(this, GlassesHubService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Meta Glasses Hub")
            .setContentText(statusText)
            .setOngoing(true)
            .setContentIntent(openUi)
            .addAction(android.R.drawable.ic_btn_speak_now, "Voice", summonVoice)
            .addAction(android.R.drawable.ic_media_pause, "Close App", closeApplet)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopHub)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "meta_glasses_hub_channel"
        private const val NOTIFICATION_ID = 7101
        private const val ACTION_START = "com.metaglasses.hub.ACTION_START"
        private const val ACTION_UPDATE = "com.metaglasses.hub.ACTION_UPDATE"
        private const val ACTION_SUMMON_VOICE = "com.metaglasses.hub.ACTION_SUMMON_VOICE"
        private const val ACTION_STOP_ACTIVE_APP = "com.metaglasses.hub.ACTION_STOP_ACTIVE_APP"
        private const val ACTION_STOP = "com.metaglasses.hub.ACTION_STOP"
        private const val EXTRA_STATUS_TEXT = "extra_status_text"

        fun start(context: Context) {
            val intent = Intent(context, GlassesHubService::class.java).setAction(ACTION_START)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, GlassesHubService::class.java).setAction(ACTION_STOP)
            context.startService(intent)
        }

        fun updateNotification(context: Context, statusText: String) {
            val intent = Intent(context, GlassesHubService::class.java)
                .setAction(ACTION_UPDATE)
                .putExtra(EXTRA_STATUS_TEXT, statusText)
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }
    }
}
