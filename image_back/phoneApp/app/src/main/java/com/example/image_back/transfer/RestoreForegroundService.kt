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

/**
 * Keeps the process alive only while a user-confirmed restore is running.
 * RestoreEngine owns state; this service mirrors it to a separate notification
 * channel and never reuses the upload engine's notification or stop requests.
 */
class RestoreForegroundService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val engine: RestoreEngine
        get() = (application as ImageBackApplication).container.restoreEngine
    private var started = false

    override fun onCreate() {
        super.onCreate()
        createChannel()
        engine.onServiceAvailable()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                engine.onServiceAvailable()
                val taskId = intent.getStringExtra(EXTRA_TASK_ID)
                scope.launch { if (!taskId.isNullOrBlank()) engine.cancelTask(taskId) }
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
                } else 0,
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
        engine.start()
        if (firstStartOfThisInstance) {
            scope.launch {
                engine.running.first { !it }
                if (started) {
                    started = false
                    ServiceCompat.stopForeground(this@RestoreForegroundService, ServiceCompat.STOP_FOREGROUND_REMOVE)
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
                        "保存到手机",
                        NotificationManager.IMPORTANCE_LOW,
                    ).apply {
                        description = "把用户明确选择的在线原文件保存到系统图集"
                        setShowBadge(false)
                        enableVibration(false)
                        setSound(null, null)
                    },
                )
            }
        }
    }

    private fun buildNotification(state: RestoreNotificationState): Notification {
        val open = PendingIntent.getActivity(
            this,
            10,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_backup)
            .setContentTitle(state.title.ifBlank { "保存到手机" })
            .setContentText(state.text.ifBlank { "准备保存原文件…" })
            .setStyle(NotificationCompat.BigTextStyle().bigText(state.text.ifBlank { "准备保存原文件…" }))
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
        if (state.active && state.taskId != null) {
            val cancel = PendingIntent.getService(
                this,
                11,
                Intent(this, RestoreForegroundService::class.java).apply {
                    action = ACTION_CANCEL
                    putExtra(EXTRA_TASK_ID, state.taskId)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(0, "取消保存", cancel)
        }
        return builder.build()
    }

    companion object {
        private const val CHANNEL_ID = "gallery_restore"
        private const val NOTIFICATION_ID = 4202
        private const val ACTION_CANCEL = "com.example.image_back.action.CANCEL_RESTORE"
        private const val EXTRA_TASK_ID = "restore_task_id"

        fun start(context: Context) {
            val intent = Intent(context.applicationContext, RestoreForegroundService::class.java).apply {
                action = "com.example.image_back.action.START_RESTORE"
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ContextCompat.startForegroundService(context.applicationContext, intent)
            } else {
                context.applicationContext.startService(intent)
            }
        }
    }
}
