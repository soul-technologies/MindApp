package com.soultechnologies.soulmind

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder

/**
 * Keeps the app alive while it is writing a reply.
 *
 * A phone with 4 GB of RAM will kill a backgrounded app in the middle of a long answer, and the
 * answer is then lost with no word about it. A foreground notification tells Android the work is
 * real, so the process survives him switching away. It stops the moment the reply is done.
 */
class GenService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val channel = "gen"
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(channel) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(channel, "الرد", NotificationManager.IMPORTANCE_LOW)
                )
            }
            val builder = if (Build.VERSION.SDK_INT >= 26)
                Notification.Builder(this, channel) else Notification.Builder(this)
            builder
                .setContentTitle("سول مايند بيكتب الرد")
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setOngoing(true)
            startForeground(7, builder.build())
        } catch (e: Throwable) {
            // No notification permission, no channel: the reply still runs, only unguarded.
        }
        return START_NOT_STICKY
    }
}
