package com.trackcatch.app

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build

/**
 * "Save to playlist" on the Identify notification: saves the waiting song in the background,
 * without opening the app, then replaces the notification with the outcome.
 */
class SaveReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_SAVE = "com.trackcatch.app.SAVE_PENDING"
        const val NOTIF_RESULT = 2   // same id as CatchService's result notification, so it is replaced
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_SAVE) return
        val c = context.applicationContext
        val pending = PendingSave.get(c) ?: return
        notify(c, "Saving to YouTube Music…", "${pending.entry.title} — ${pending.entry.artist}", null, ongoing = true)
        val done = goAsync()
        Thread {
            try {
                val r = SongSaver.save(c, pending.entry, pending.youtubeHint)
                History.replace(c, pending.entry.time, r)
                if (r.status != "IDENTIFIED") PendingSave.clear(c)
                CatchState.update(CatchState.Snapshot(CatchState.Phase.DONE, 0, r.message, r, identifyOnly = true))
                val headline = when (r.status) {
                    "ADDED" -> "Saved: ${r.title}"
                    "ALREADY_IN_PLAYLIST" -> "Already saved: ${r.title}"
                    else -> "Not saved: ${r.title}"
                }
                Settings(c).lastWidgetText = "${r.title} — ${r.artist}"
                CatchWidgetProvider.refresh(c, Settings(c).lastWidgetText, busy = false)
                notify(c, headline, r.message, r.videoId.ifBlank { null }, ongoing = false)
            } finally {
                done.finish()
            }
        }.start()
    }

    private fun notify(c: Context, title: String, text: String, videoId: String?, ongoing: Boolean) {
        if (Build.VERSION.SDK_INT >= 33 && c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val open = PendingIntent.getActivity(c, 5,
            Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = Notification.Builder(c, "results")
            .setSmallIcon(R.drawable.ic_notify)
            .setColor(0xFF1DB954.toInt())
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setOngoing(ongoing)
            .setAutoCancel(!ongoing)
        if (videoId != null) {
            val yt = PendingIntent.getActivity(c, 3, Intent(Intent.ACTION_VIEW, Uri.parse(youTubeMusicLink(videoId))),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            b.addAction(Notification.Action.Builder(null, "Open in YouTube Music", yt).build())
        }
        c.getSystemService(NotificationManager::class.java)!!.notify(NOTIF_RESULT, b.build())
    }
}
