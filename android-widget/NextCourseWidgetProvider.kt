package com.lyon1.calendar.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.lyon1.calendar.MainActivity
import com.lyon1.calendar.R
import com.lyon1.calendar.security.LocalCacheStore
import com.lyon1.calendar.sync.SimpleIcsEvent
import com.lyon1.calendar.sync.SyncEngine
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class NextCourseWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val result = goAsync()
        widgetExecutor.execute {
            try {
                synchronized(widgetLock) {
                    val cache = LocalCacheStore(context.applicationContext)
                    render(context, manager, ids, SyncEngine.parseIcsEvents(cache.readAdeIcs()))
                }
            } finally {
                result.finish()
            }
        }
    }

    companion object {
        private val widgetExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
        private val widgetLock = Any()

        fun publish(context: Context, events: List<SimpleIcsEvent>) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, NextCourseWidgetProvider::class.java))
            synchronized(widgetLock) {
                render(context, manager, ids, events)
            }
        }

        private fun render(
            context: Context, manager: AppWidgetManager, ids: IntArray, events: List<SimpleIcsEvent>
        ) {
            if (ids.isEmpty()) return
            val now = System.currentTimeMillis()
            val course = events.filter { it.startMs >= now }.minByOrNull { it.startMs }
            val title = course?.summary ?: "Ouvre Calendar pour synchroniser"
            val meta = if (course == null) {
                "Appuie pour ouvrir ton emploi du temps"
            } else {
                val whenText = SimpleDateFormat("EEE d MMM · HH:mm", Locale.FRANCE).format(Date(course.startMs))
                listOf(whenText, course.location).filter { it.isNotBlank() }.joinToString(" · ")
            }
            val launch = PendingIntent.getActivity(
                context, 0, Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val views = RemoteViews(context.packageName, R.layout.widget_next_course).apply {
                setTextViewText(R.id.widget_status, "PROCHAIN COURS · LYON 1")
                setTextViewText(R.id.widget_title, title)
                setTextViewText(R.id.widget_meta, meta)
                setOnClickPendingIntent(R.id.widget_root, launch)
            }
            manager.updateAppWidget(ids, views)
        }
    }
}
