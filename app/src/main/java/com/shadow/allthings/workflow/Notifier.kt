package com.shadow.allthings.workflow

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.shadow.allthings.R
import com.shadow.allthings.core.ShadowApp
import com.shadow.allthings.ui.MainActivity

object Notifier {

    const val RUNNING_ID = 4201

    fun runningNotification(context: Context, text: String): Notification {
        val open = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(context, ShadowApp.CHANNEL_SCHEDULER)
            .setSmallIcon(R.drawable.ic_stat_shadow)
            .setContentTitle("影子挂机中")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    fun alert(context: Context, title: String, text: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) return
        }
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.notify(
            System.currentTimeMillis().toInt(),
            NotificationCompat.Builder(context, ShadowApp.CHANNEL_ALERTS)
                .setSmallIcon(R.drawable.ic_stat_shadow)
                .setContentTitle(title)
                .setContentText(text.take(120))
                .setStyle(NotificationCompat.BigTextStyle().bigText(text.take(1200)))
                .setAutoCancel(true)
                .build()
        )
    }

    fun channel(context: Context, id: String, name: String): NotificationChannel {
        return NotificationChannel(id, name, NotificationManager.IMPORTANCE_LOW)
    }
}
