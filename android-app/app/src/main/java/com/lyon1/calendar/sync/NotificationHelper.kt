package com.lyon1.calendar.sync

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.lyon1.calendar.MainActivity

object NotificationHelper {

    const val CHANNEL_AGENDA = "ladouapp_agenda"
    const val CHANNEL_NOTES_HIGH = "ladouapp_notes"
    const val CHANNEL_NOTES_NORMAL = "ladouapp_notes_normal"
    const val CHANNEL_NOTES_SILENT = "ladouapp_notes_silent"
    const val CHANNEL_NOTES = CHANNEL_NOTES_HIGH
    const val CHANNEL_MAIL = "ladouapp_mail"

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

        val silentNotes = NotificationChannel(
            CHANNEL_NOTES_SILENT,
            "Notes Tomuss (Silencieux)",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            setSound(null, null)
            enableVibration(false)
        }

        val channels = listOf(
            NotificationChannel(CHANNEL_AGENDA, "Agenda & Emploi du temps", NotificationManager.IMPORTANCE_DEFAULT),
            NotificationChannel(CHANNEL_NOTES_HIGH, "Notes Tomuss", NotificationManager.IMPORTANCE_HIGH),
            NotificationChannel(CHANNEL_NOTES_NORMAL, "Notes Tomuss (Standard)", NotificationManager.IMPORTANCE_DEFAULT),
            silentNotes,
            NotificationChannel(CHANNEL_MAIL, "Messagerie Lyon 1", NotificationManager.IMPORTANCE_DEFAULT)
        )
        channels.forEach { nm.createNotificationChannel(it) }
    }

    fun hasNotificationPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun notify(context: Context, channelId: String, notificationId: Int, title: String, body: String) {
        if (!hasNotificationPermission(context)) return
        ensureChannels(context)

        val launchIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pending = PendingIntent.getActivity(
            context,
            notificationId,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setContentIntent(pending)

        if (channelId == CHANNEL_NOTES_SILENT) {
            builder.setPriority(NotificationCompat.PRIORITY_LOW).setSilent(true)
        } else if (channelId == CHANNEL_NOTES_HIGH) {
            builder.setPriority(NotificationCompat.PRIORITY_HIGH)
        }

        try {
            NotificationManagerCompat.from(context).notify(notificationId, builder.build())
        } catch (_: SecurityException) {
        }
    }
}
