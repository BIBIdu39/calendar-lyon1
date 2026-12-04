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
import com.lyon1.calendar.R

object NotificationHelper {

    const val CHANNEL_AGENDA = "ladouapp_agenda"
    const val CHANNEL_NOTES_HIGH = "ladouapp_notes"
    const val CHANNEL_NOTES_NORMAL = "ladouapp_notes_normal"
    const val CHANNEL_NOTES_SILENT = "ladouapp_notes_silent"
    const val CHANNEL_NOTES = CHANNEL_NOTES_HIGH
    const val CHANNEL_MAIL = "ladouapp_mail_alerts"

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

        val mailChannel = NotificationChannel(
            CHANNEL_MAIL,
            "Messagerie Lyon 1",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            enableVibration(true)
        }

        val agendaChannel = NotificationChannel(
            CHANNEL_AGENDA,
            "Agenda & Emploi du temps",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            enableVibration(true)
        }

        val notesHighChannel = NotificationChannel(
            CHANNEL_NOTES_HIGH,
            "Notes Tomuss",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            enableVibration(true)
        }

        val channels = listOf(
            agendaChannel,
            notesHighChannel,
            NotificationChannel(CHANNEL_NOTES_NORMAL, "Notes Tomuss (Standard)", NotificationManager.IMPORTANCE_DEFAULT),
            silentNotes,
            mailChannel
        )
        channels.forEach { nm.createNotificationChannel(it) }
    }

    fun hasNotificationPermission(context: Context): Boolean {
        val runtimeAllowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        return runtimeAllowed && NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    fun notify(
        context: Context,
        channelId: String,
        notificationId: Int,
        title: String,
        body: String,
        onlyAlertOnce: Boolean = false
    ): Boolean {
        if (!hasNotificationPermission(context)) return false
        ensureChannels(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(NotificationManager::class.java)
            val channel = manager?.getNotificationChannel(channelId) ?: return false
            if (channel.importance == NotificationManager.IMPORTANCE_NONE) return false
        }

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
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(0xFF18181B.toInt())
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setAutoCancel(true)
            .setOnlyAlertOnce(onlyAlertOnce)
            .setContentIntent(pending)

        if (channelId == CHANNEL_NOTES_SILENT) {
            builder.setPriority(NotificationCompat.PRIORITY_LOW).setSilent(true)
        } else if (channelId == CHANNEL_NOTES_HIGH || channelId == CHANNEL_MAIL) {
            builder.setPriority(NotificationCompat.PRIORITY_HIGH)
                .setDefaults(NotificationCompat.DEFAULT_ALL)
        }

        return try {
            NotificationManagerCompat.from(context).notify(notificationId, builder.build())
            true
        } catch (_: SecurityException) {
            false
        }
    }

    fun sendTestNotification(context: Context): Boolean {
        if (!hasNotificationPermission(context)) return false
        return notify(
            context,
            CHANNEL_MAIL,
            9001,
            "Notifications Douapp actives",
            "Tu recevras bien tes alertes d'emploi du temps, de nouvelles notes et de mails."
        )
    }

    fun cancel(context: Context, id: Int) = NotificationManagerCompat.from(context).cancel(id)
}
