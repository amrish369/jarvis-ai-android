package com.amrish.jarvis.autopilot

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
import com.amrish.jarvis.MainActivity

/**
 * Keeps the agent process alive while a task runs in other apps, and shows its progress.
 * It does no work itself: AgentRunner drives the steps and calls [update] / [stop].
 */
class AgentService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            AgentRunner.stop()
            stopSelf()
            return START_NOT_STICKY
        }
        ensureChannel(this)
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, PROGRESS_ID, build(this, intent?.getStringExtra(EXTRA_TEXT) ?: "Working…", true), type)
        return START_NOT_STICKY
    }

    companion object {
        private const val CHANNEL = "agent_progress"
        private const val CHANNEL_RESULT = "agent_results"
        private const val PROGRESS_ID = 4101
        private const val RESULT_ID = 4102
        private const val ACTION_STOP = "com.amrish.jarvis.agent.STOP"
        private const val EXTRA_TEXT = "text"

        fun start(ctx: Context, text: String) {
            val i = Intent(ctx, AgentService::class.java).putExtra(EXTRA_TEXT, text)
            runCatching { androidx.core.content.ContextCompat.startForegroundService(ctx, i) }
        }

        /** Updates the ongoing notification text (no-op if notifications are off). */
        fun update(ctx: Context, text: String) {
            runCatching { ctx.getSystemService(NotificationManager::class.java).notify(PROGRESS_ID, build(ctx, text, true)) }
        }

        fun stop(ctx: Context) { ctx.stopService(Intent(ctx, AgentService::class.java)) }

        /** One final notification with the honest result. */
        fun result(ctx: Context, title: String, text: String) {
            ensureChannel(ctx)
            val n = NotificationCompat.Builder(ctx, CHANNEL_RESULT)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(title)
                .setContentText(text.take(200))
                .setStyle(NotificationCompat.BigTextStyle().bigText(text.take(1000)))
                .setContentIntent(openApp(ctx))
                .setAutoCancel(true)
                .build()
            runCatching { ctx.getSystemService(NotificationManager::class.java).notify(RESULT_ID, n) }
        }

        private fun build(ctx: Context, text: String, ongoing: Boolean): Notification {
            ensureChannel(ctx)
            val stop = PendingIntent.getService(
                ctx, 1, Intent(ctx, AgentService::class.java).setAction(ACTION_STOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            return NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_menu_manage)
                .setContentTitle("Control X is working")
                .setContentText(text.take(120))
                .setOngoing(ongoing)
                .setOnlyAlertOnce(true)
                .setContentIntent(openApp(ctx))
                .addAction(0, "Stop", stop)
                .build()
        }

        private fun openApp(ctx: Context) = PendingIntent.getActivity(
            ctx, 2, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        private fun ensureChannel(ctx: Context) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL) == null)
                nm.createNotificationChannel(NotificationChannel(CHANNEL, "Agent progress", NotificationManager.IMPORTANCE_LOW))
            if (nm.getNotificationChannel(CHANNEL_RESULT) == null)
                nm.createNotificationChannel(NotificationChannel(CHANNEL_RESULT, "Agent results", NotificationManager.IMPORTANCE_DEFAULT))
        }
    }
}
