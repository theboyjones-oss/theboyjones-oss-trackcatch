package com.trackcatch.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews

/** Home-screen widget: the button starts a catch directly (or stops one in progress). */
class CatchWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) {
        refresh(context, Settings(context).lastWidgetText, CatchState.isBusy)
    }

    companion object {
        fun refresh(context: Context, status: String, busy: Boolean) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, CatchWidgetProvider::class.java))
            if (ids.isEmpty()) return
            val catchIntent = PendingIntent.getActivity(
                context, 10,
                Intent(context, CatchActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val openIntent = PendingIntent.getActivity(
                context, 11,
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val views = RemoteViews(context.packageName, R.layout.catch_widget).apply {
                setTextViewText(R.id.widget_status, status)
                setTextViewText(R.id.widget_catch, if (busy) "Stop" else "Catch Song")
                setOnClickPendingIntent(R.id.widget_catch, catchIntent)
                setOnClickPendingIntent(R.id.widget_root, openIntent)
            }
            manager.updateAppWidget(ids, views)
        }
    }
}
