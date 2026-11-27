package com.lyon1.calendar.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.widget.RemoteViews
import com.lyon1.calendar.R

class NextCourseWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        val prefs = context.getSharedPreferences("calendar_widget", Context.MODE_PRIVATE)
        val status = prefs.getString("status", "PROCHAIN COURS · LYON 1") ?: "PROCHAIN COURS · LYON 1"
        val title = prefs.getString("title", "Calendar Lyon 1") ?: "Calendar Lyon 1"
        val meta = prefs.getString("meta", "Appuie pour ouvrir ton emploi du temps") ?: ""

        for (appWidgetId in appWidgetIds) {
            val views = RemoteViews(context.packageName, R.layout.widget_next_course)
            views.setTextViewText(R.id.widget_status, status)
            views.setTextViewText(R.id.widget_title, title)
            views.setTextViewText(R.id.widget_meta, meta)

            val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            if (launchIntent != null) {
                val pending = PendingIntent.getActivity(
                    context,
                    0,
                    launchIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                views.setOnClickPendingIntent(R.id.widget_root, pending)
            }

            appWidgetManager.updateAppWidget(appWidgetId, views)
        }
    }
}
