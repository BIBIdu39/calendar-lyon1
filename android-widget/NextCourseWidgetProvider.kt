package com.lyon1.calendar.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews

class NextCourseWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        val prefs = context.getSharedPreferences("calendar_widget", Context.MODE_PRIVATE)
        val status = prefs.getString("status", "PROCHAIN COURS · LYON 1") ?: "PROCHAIN COURS · LYON 1"
        val title = prefs.getString("title", "Ouvre Calendar pour synchroniser") ?: "Ouvre Calendar"
        val meta = prefs.getString("meta", "Appuie pour ouvrir ton emploi du temps") ?: ""

        for (appWidgetId in appWidgetIds) {
            val views = RemoteViews(context.packageName, context.resources.getIdentifier("widget_next_course", "layout", context.packageName))
            val statusId = context.resources.getIdentifier("widget_status", "id", context.packageName)
            val titleId = context.resources.getIdentifier("widget_title", "id", context.packageName)
            val metaId = context.resources.getIdentifier("widget_meta", "id", context.packageName)
            val rootId = context.resources.getIdentifier("widget_root", "id", context.packageName)

            views.setTextViewText(statusId, status)
            views.setTextViewText(titleId, title)
            views.setTextViewText(metaId, meta)

            val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            if (launchIntent != null) {
                val pending = PendingIntent.getActivity(
                    context, 0, launchIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                views.setOnClickPendingIntent(rootId, pending)
            }

            appWidgetManager.updateAppWidget(appWidgetId, views)
        }
    }
}
