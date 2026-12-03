package com.trackcatch.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import com.trackcatch.app.CatchState.Phase

/**
 * Foreground service that owns one "catch": listen for up to 30 s, send a recognition attempt
 * every few seconds, stop at the first confident match, then save the song to YouTube Music.
 */
class CatchService : Service() {

    companion object {
        const val ACTION_START = "com.trackcatch.app.START"
        const val ACTION_STOP = "com.trackcatch.app.STOP"
        const val EXTRA_RESULT_CODE = "resultCode"
        const val EXTRA_PROJECTION_DATA = "projectionData"

        private const val LISTEN_SECONDS = 30
        private const val FIRST_ATTEMPT_AT = 5.0      // seconds of audio before the first attempt
        private const val ATTEMPT_EVERY = 5.0         // seconds of new audio between attempts
        private const val CLIP_SECONDS = 12           // length of each clip sent for recognition
        private const val SILENCE_CHECK_AT = 3.0      // seconds of playback capture before silence check
        private const val SILENCE_RMS = 25.0          // below this, captured phone audio is treated as silent

        private const val CH_LISTEN = "listening"
        private const val CH_RESULT = "results"
        private const val NOTIF_ONGOING = 1
        private const val NOTIF_RESULT = 2

        fun ensureChannels(c: Context) {
            val nm = c.getSystemService(NotificationManager::class.java)!!
            nm.createNotificationChannel(NotificationChannel(CH_LISTEN, "Listening", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while TrackCatch is listening"
            })
            nm.createNotificationChannel(NotificationChannel(CH_RESULT, "Catch results", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Song identified, saved, or not found"
            })
        }
    }

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var cancelled = false
    private var worker: Thread? = null
    private var capture: AudioCapture? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                cancelled = true
                if (worker == null) stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                if (worker != null) return START_NOT_STICKY
                ensureChannels(this)
                val data: Intent? = if (Build.VERSION.SDK_INT >= 33)
                    intent.getParcelableExtra(EXTRA_PROJECTION_DATA, Intent::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableExtra(EXTRA_PROJECTION_DATA)
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
                begin(resultCode, data)
            }
            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun hasMic() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun begin(resultCode: Int, projectionData: Intent?) {
        cancelled = false
        val usePlayback = projectionData != null
        var type = 0
        if (usePlayback) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        if (hasMic() && Build.VERSION.SDK_INT >= 30) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        try {
            startForeground(NOTIF_ONGOING, ongoing("Starting…", LISTEN_SECONDS), type)
        } catch (e: Exception) {
            finishWith(HistoryEntry(System.currentTimeMillis(), "ERROR", message = "Android would not let TrackCatch start listening: ${e.message}"))
            stopSelf()
            return
        }

        var projection: MediaProjection? = null
        if (usePlayback) {
            try {
                val mpm = getSystemService(MediaProjectionManager::class.java)!!
                projection = mpm.getMediaProjection(resultCode, projectionData!!)
                projection?.registerCallback(object : MediaProjection.Callback() {
                    override fun onStop() { /* user revoked from status bar: the capture simply ends */ }
                }, main)
            } catch (e: Exception) {
                projection = null
            }
        }
        if (projection == null && !hasMic()) {
            finishWith(HistoryEntry(System.currentTimeMillis(), "ERROR", message = "No audio source available. Allow microphone access or screen-audio capture."))
            stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return
        }

        worker = Thread({
            try { runSession(projection) } catch (e: Throwable) {
                finishWith(HistoryEntry(System.currentTimeMillis(), "ERROR", message = friendly(e)))
            } finally {
                capture?.stop(); capture = null
                main.post { worker = null; stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
            }
        }, "TrackCatch-session").apply { start() }
    }

    private fun runSession(projection: MediaProjection?) {
        val settings = Settings(this)
        val recognizer = Recognizer(settings)
        val cap = AudioCapture(projection).also { capture = it }
        cap.start()
        val start = SystemClock.elapsedRealtime()
        var nextAttempt = FIRST_ATTEMPT_AT
        var silenceChecked = cap.source == AudioCapture.Source.MIC
        var lastShownSecond = -1
        var attempts = 0
        var lastError: Throwable? = null
        var note = if (cap.source == AudioCapture.Source.PLAYBACK) "Listening to your phone's audio" else "Listening through the microphone"

        fun elapsed() = (SystemClock.elapsedRealtime() - start) / 1000.0

        while (!cancelled && elapsed() < LISTEN_SECONDS) {
            val left = (LISTEN_SECONDS - elapsed()).toInt().coerceAtLeast(0)
            if (left != lastShownSecond) {
                lastShownSecond = left
                publish(Phase.LISTENING, left, note)
            }

            // Smart fallback: if the playing app blocks capture we receive pure silence.
            if (!silenceChecked && cap.secondsCaptured >= SILENCE_CHECK_AT) {
                silenceChecked = true
                if (cap.rms < SILENCE_RMS) {
                    if (hasMic()) {
                        cap.switchToMic()
                        nextAttempt = FIRST_ATTEMPT_AT
                        note = "Phone audio is silent or protected, so switched to the microphone"
                        publish(Phase.LISTENING, left, note)
                    } else {
                        note = "Phone audio is silent or protected. Allow the microphone for a fallback."
                    }
                }
            }

            if (cap.secondsCaptured >= nextAttempt) {
                nextAttempt = cap.secondsCaptured + ATTEMPT_EVERY
                attempts++
                publish(Phase.IDENTIFYING, left, "$note · identifying (attempt $attempts)")
                try {
                    val r = recognizer.identify(cap.lastSecondsWav(CLIP_SECONDS))
                    if (r.confident) {
                        cap.stop(); capture = null
                        handleMatch(r, cap.source.label)
                        return
                    }
                } catch (e: Exception) {
                    lastError = e
                    if (e is HttpException && (e.code == 401 || e.code == 403)) break
                }
                lastShownSecond = -1
            }
            Thread.sleep(200)
        }

        cap.stop(); capture = null
        if (cancelled) {
            CatchState.update(CatchState.Snapshot(Phase.IDLE, 0, "Cancelled"))
            return
        }
        // One last try with the final seconds of audio, if we have new material.
        if (lastError == null && cap.secondsCaptured >= 3 && cap.secondsCaptured > nextAttempt - ATTEMPT_EVERY + 2) {
            publish(Phase.IDENTIFYING, 0, "Final identification attempt")
            try {
                val r = recognizer.identify(cap.lastSecondsWav(CLIP_SECONDS))
                if (r.confident) { handleMatch(r, cap.source.label); return }
            } catch (e: Exception) { lastError = e }
        }
        val entry = if (lastError != null && attempts > 0 && lastError !is java.net.SocketTimeoutException)
            HistoryEntry(System.currentTimeMillis(), "ERROR", source = cap.source.label, message = friendly(lastError))
        else
            HistoryEntry(System.currentTimeMillis(), "NO_MATCH", source = cap.source.label,
                message = if (cap.rms < SILENCE_RMS) "No sound was picked up. Turn the volume up and try again."
                else "Couldn't identify the song within 30 seconds.")
        finishWith(entry)
    }

    private fun handleMatch(r: Recognition, source: String) {
        val settings = Settings(this)
        val base = HistoryEntry(System.currentTimeMillis(), "IDENTIFIED", r.title, r.artist, r.album, source = source)
        publish(Phase.SAVING, 0, "Found: ${r.title} — ${r.artist}")

        val auth = YouTubeAuth(this)
        val playlistId = settings.playlistId
        if (!auth.isConnected) { finishWith(base.copy(message = "Identified. Connect YouTube Music to save songs automatically.")); return }
        if (playlistId == null) { finishWith(base.copy(message = "Identified. Choose a YouTube Music playlist to save songs automatically.")); return }

        try {
            val api = YouTubeApi(this)
            val video = api.findSong(r.title, r.artist, r.youtubeId)
            if (video == null) {
                finishWith(base.copy(status = "NOT_ON_YOUTUBE", message = "Identified, but couldn't find a matching song on YouTube Music."))
                return
            }
            val found = base.copy(videoId = video.id, playlistName = settings.playlistName ?: "")
            if (api.playlistContains(playlistId, video, r.title, r.artist)) {
                finishWith(found.copy(status = "ALREADY_IN_PLAYLIST", message = "Already in ${settings.playlistName}."))
            } else {
                api.addToPlaylist(playlistId, video.id)
                finishWith(found.copy(status = "ADDED", message = "Added to ${settings.playlistName}."))
            }
        } catch (e: YouTubeNotConnected) {
            finishWith(base.copy(message = "Identified, but ${e.message?.replaceFirstChar { it.lowercase() }}"))
        } catch (e: YouTubeQuotaExceeded) {
            finishWith(base.copy(message = "Identified, but not saved: ${e.message}"))
        } catch (e: YouTubeNoChannel) {
            finishWith(base.copy(message = "Identified, but not saved. ${e.message}"))
        } catch (e: HttpException) {
            val why = if (e.code == 403) "YouTube refused access (403). Check you're a test user on the Google Cloud consent screen." else friendly(e)
            finishWith(base.copy(message = "Identified, but saving to YouTube Music failed: $why"))
        } catch (e: Exception) {
            finishWith(base.copy(message = "Identified, but saving to YouTube Music failed: ${friendly(e)}"))
        }
    }

    private fun publish(phase: Phase, secondsLeft: Int, message: String) {
        CatchState.update(CatchState.Snapshot(phase, secondsLeft, message))
        val title = when (phase) {
            Phase.IDENTIFYING -> "Identifying… ${secondsLeft}s left"
            Phase.SAVING -> "Saving to YouTube Music…"
            else -> "Listening… ${secondsLeft}s left"
        }
        getSystemService(NotificationManager::class.java)!!.notify(NOTIF_ONGOING, ongoing(message, secondsLeft, title))
        CatchWidgetProvider.refresh(this, if (phase == Phase.SAVING) message else title, busy = true)
    }

    private fun finishWith(e: HistoryEntry) {
        History.add(this, e)
        val ok = e.status in setOf("ADDED", "ALREADY_IN_PLAYLIST", "IDENTIFIED", "NOT_ON_YOUTUBE")
        CatchState.update(CatchState.Snapshot(if (ok) Phase.DONE else Phase.FAILED, 0, e.message, e))
        val headline = when (e.status) {
            "ADDED" -> "Saved: ${e.title}"
            "ALREADY_IN_PLAYLIST" -> "Already saved: ${e.title}"
            "IDENTIFIED", "NOT_ON_YOUTUBE" -> "Identified: ${e.title}"
            "NO_MATCH" -> "No song found"
            else -> "Catch failed"
        }
        val widgetText = if (ok) "${e.title} — ${e.artist}" else headline
        Settings(this).lastWidgetText = widgetText
        CatchWidgetProvider.refresh(this, widgetText, busy = false)

        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val body = listOf(e.artist, e.album).filter { it.isNotBlank() }.joinToString(" · ")
        val b = Notification.Builder(this, CH_RESULT)
            .setSmallIcon(R.drawable.ic_notify)
            .setColor(0xFF1DB954.toInt())
            .setContentTitle(headline)
            .setContentText(if (body.isNotBlank()) body else e.message)
            .setStyle(Notification.BigTextStyle().bigText(listOf(body, e.message).filter { it.isNotBlank() }.joinToString("\n")))
            .setContentIntent(openApp())
            .setAutoCancel(true)
        if (e.videoId.isNotBlank()) {
            val open = PendingIntent.getActivity(this, 3,
                Intent(Intent.ACTION_VIEW, Uri.parse(youTubeMusicLink(e.videoId))), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            b.addAction(Notification.Action.Builder(null, "Open in YouTube Music", open).build())
        }
        getSystemService(NotificationManager::class.java)!!.notify(NOTIF_RESULT, b.build())
    }

    private fun ongoing(text: String, secondsLeft: Int, title: String = "Listening… ${secondsLeft}s left"): Notification {
        val stop = PendingIntent.getService(this, 2, Intent(this, CatchService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, CH_LISTEN)
            .setSmallIcon(R.drawable.ic_notify)
            .setColor(0xFF1DB954.toInt())
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(LISTEN_SECONDS, LISTEN_SECONDS - secondsLeft, false)
            .setContentIntent(openApp())
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }

    private fun openApp() = PendingIntent.getActivity(this, 1,
        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun friendly(e: Throwable): String = when {
        e is HttpException && e.code == 401 -> "The backend rejected the app key. Check Settings."
        e is HttpException && e.code == 403 -> "The recognition server refused the request (403). Check the backend and app key."
        e is HttpException -> "Server error ${e.code}: ${e.body.take(140)}"
        e is java.net.UnknownHostException -> "No internet connection."
        e is java.net.SocketTimeoutException -> "The recognition server took too long to respond."
        else -> e.message ?: e.javaClass.simpleName
    }

    override fun onDestroy() {
        cancelled = true
        capture?.stop()
        super.onDestroy()
    }
}
