package com.example.image_back.transfer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.example.image_back.ImageBackApplication
import com.example.image_back.MainActivity
import com.example.image_back.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class UploadForegroundService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val engine: UploadEngine
        get() = (application as ImageBackApplication).container.uploadEngine
    private var started = false

    override fun onCreate() {
        super.onCreate()
        createChannel()
        engine.onServiceAvailable()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                engine.onServiceAvailable()
                scope.launch { engine.requestUserStopCurrent() }
            }
            else -> beginOrContinue()
        }
        return START_STICKY
    }

    private fun beginOrContinue() {
        engine.onServiceAvailable()
        val firstStartOfThisInstance = !started
        if (firstStartOfThisInstance) {
            started = true
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                buildNotification(engine.notification.value),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                } else {
                    0
                },
            )
            scope.launch {
                engine.notification.collect { state ->
                    if (started && state.active) {
                        getSystemService(NotificationManager::class.java)
                            .notify(NOTIFICATION_ID, buildNotification(state))
                    }
                }
            }
        }
        // Sets running=true synchronously before this call returns. The idle
        // watcher must be installed AFTER this call: before it, running is
        // still false and first { !it } would stop the service immediately.
        engine.start()
        if (firstStartOfThisInstance) {
            scope.launch {
                engine.running.first { !it }
                if (started) {
                    started = false
                    ServiceCompat.stopForeground(this@UploadForegroundService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
    }

    override fun onDestroy() {
        engine.onServiceDestroyed()
        scope.cancel()
        super.onDestroy()
    }

    /** Android 15+ dataSync time limit. Work stays resumable; never fake success. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        engine.onServiceDestroyed()
        started = false
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
        super.onTimeout(startId, fgsType)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                manager.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        "备份上传",
                        NotificationManager.IMPORTANCE_LOW,
                    ).apply {
                        description = "手动发起后持续上传原始照片与视频"
                        setShowBadge(false)
                        enableVibration(false)
                        setSound(null, null)
                    },
                )
            }
        }
    }

    private fun buildNotification(state: TransferNotificationState): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, UploadForegroundService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_backup)
            .setContentTitle(state.title.ifBlank { "正在备份" })
            .setContentText(state.text.ifBlank { "准备上传…" })
            .setStyle(NotificationCompat.BigTextStyle().bigText(state.text.ifBlank { "准备上传…" }))
            .setContentIntent(open)
            .setOngoing(state.active)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (state.progress != null) {
            builder.setProgress(100, state.progress.coerceIn(0, 100), false)
        } else {
            builder.setProgress(0, 0, state.active)
        }
        if (state.active) builder.addAction(0, "停止上传", stop)
        return builder.build()
    }

    companion object {
        private const val CHANNEL_ID = "backup_upload"
        private const val NOTIFICATION_ID = 4201
        private const val ACTION_STOP = "com.example.image_back.action.STOP_UPLOAD"

        fun start(context: Context) {
            val intent = Intent(context.applicationContext, UploadForegroundService::class.java).apply {
                action = "com.example.image_back.action.START_UPLOAD"
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ContextCompat.startForegroundService(context.applicationContext, intent)
            } else {
                context.applicationContext.startService(intent)
            }
        }
    }
}
