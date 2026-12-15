package com.vaishnav.astrostack

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock

/**
 * Foreground service that runs the stacking / rendering work. Android keeps a foreground service (and the
 * wake lock below) alive when the app is in the background, so long jobs are no longer paused or killed.
 */
class ProcessingService : Service() {
    private var thread: Thread? = null
    private var wake: PowerManager.WakeLock? = null
    private var lastNotify = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            JobRunner.cancel()
            return START_NOT_STICKY
        }
        createChannel()
        startForeground(
            ID_PROGRESS,
            progressNotification(JobRunner.done, JobRunner.total, JobRunner.message),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )
        if (!JobRunner.running) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        if (thread == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AstroStarStack:job").apply {
                acquire(6L * 60L * 60L * 1000L)
            }
            thread = Thread {
                val result = JobRunner.execute { d, t, m -> notifyProgress(d, t, m) }
                finishUp(result)
            }.also { it.start() }
        }
        return START_NOT_STICKY
    }

    /** Android 15 limits how long a data-sync service may run; stop cleanly when told to. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        JobRunner.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Processing", NotificationManager.IMPORTANCE_LOW))
        }
    }

    private fun openApp(): PendingIntent =
        PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

    private fun progressNotification(d: Int, t: Int, m: String): Notification {
        val cancel = PendingIntent.getService(
            this, 1, Intent(this, ProcessingService::class.java).setAction(ACTION_CANCEL), PendingIntent.FLAG_IMMUTABLE
        )
        val pct = if (t > 0) d * 100 / t else 0
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(JobRunner.title.ifEmpty { "Astro Star Stack Studio" })
            .setContentText(m)
            .setProgress(100, pct, t == 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setContentIntent(openApp())
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel), "Cancel", cancel
                ).build()
            )
        if (Build.VERSION.SDK_INT >= 31) b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        return b.build()
    }

    private fun notifyProgress(d: Int, t: Int, m: String) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastNotify < 800 && d < t) return
        lastNotify = now
        getSystemService(NotificationManager::class.java).notify(ID_PROGRESS, progressNotification(d, t, m))
    }

    private fun finishUp(result: JobResult) {
        val text = when {
            result.ok -> result.message
            result.error is CancelledException -> "Cancelled"
            else -> "Failed: " + result.message
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        val done = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(if (result.ok) "Finished" else "Astro Star Stack Studio")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(openApp())
            .build()
        getSystemService(NotificationManager::class.java).notify(ID_DONE, done)
        wake?.let { if (it.isHeld) it.release() }
        stopSelf()
    }

    override fun onDestroy() {
        wake?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "processing"
        private const val ID_PROGRESS = 41
        private const val ID_DONE = 42
        const val ACTION_CANCEL = "com.vaishnav.astrostack.CANCEL"
    }
}
