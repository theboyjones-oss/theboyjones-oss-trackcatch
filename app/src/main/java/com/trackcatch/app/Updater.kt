package com.trackcatch.app

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.provider.Settings as AndroidSettings
import android.widget.Toast
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * In-app updates from this app's GitHub releases. Each CI build publishes tag "build-N" where
 * N is also the APK's versionCode, so a higher N means a newer app.
 */
object Updater {
    private const val REPO = "theboyjones-oss/theboyjones-oss-trackcatch"
    const val APK_URL = "https://github.com/$REPO/releases/latest/download/TrackCatch.apk"
    private const val CHECK_EVERY_MS = 6 * 60 * 60 * 1000L

    data class Release(val build: Int, val name: String)

    /** Latest published build, or null if it can't be read. Blocking. */
    fun latest(): Release? {
        val json = JSONObject(Http.request("https://api.github.com/repos/$REPO/releases/latest",
            headers = mapOf("Accept" to "application/vnd.github+json")))
        val build = json.optString("tag_name").removePrefix("build-").toIntOrNull() ?: return null
        return Release(build, json.optString("name"))
    }

    fun current(): Int = BuildConfig.VERSION_CODE

    /** Throttled automatic check; returns a newer release or null. Blocking. */
    fun autoCheck(context: Context): Release? {
        val p = context.getSharedPreferences("trackcatch", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val cached = p.getInt("latestBuild", 0)
        if (now - p.getLong("lastUpdateCheck", 0) > CHECK_EVERY_MS) {
            val r = runCatching { latest() }.getOrNull()
            p.edit().putLong("lastUpdateCheck", now).putInt("latestBuild", r?.build ?: cached).apply()
            return r?.takeIf { it.build > current() }
        }
        return if (cached > current()) Release(cached, "TrackCatch build $cached") else null
    }

    /**
     * Downloads the newest APK and hands it to Android's installer. Android shows its own
     * confirmation; the first time it also asks you to allow installs from TrackCatch.
     */
    fun install(activity: Activity, onProgress: (String) -> Unit) {
        if (!activity.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(activity, "Allow TrackCatch to install updates, then tap Install again", Toast.LENGTH_LONG).show()
            activity.startActivity(Intent(AndroidSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:" + activity.packageName)))
            return
        }
        Thread {
            try {
                val installer = activity.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                    .apply { setAppPackageName(activity.packageName) }
                val sessionId = installer.createSession(params)
                installer.openSession(sessionId).use { session ->
                    val conn = URL(APK_URL).openConnection() as HttpURLConnection
                    conn.instanceFollowRedirects = true
                    conn.connectTimeout = 20_000
                    conn.readTimeout = 60_000
                    if (conn.responseCode !in 200..299) throw HttpException(conn.responseCode, "download failed")
                    val total = conn.contentLengthLong
                    session.openWrite("TrackCatch.apk", 0, if (total > 0) total else -1).use { out ->
                        conn.inputStream.use { input ->
                            val buf = ByteArray(64 * 1024)
                            var done = 0L
                            var lastPct = -1
                            while (true) {
                                val n = input.read(buf); if (n < 0) break
                                out.write(buf, 0, n); done += n
                                val pct = if (total > 0) (done * 100 / total).toInt() else -1
                                if (pct != lastPct && pct % 10 == 0) { lastPct = pct; activity.runOnUiThread { onProgress("Downloading… $pct%") } }
                            }
                            session.fsync(out)
                        }
                    }
                    conn.disconnect()
                    val pi = PendingIntent.getBroadcast(activity, sessionId,
                        Intent(activity, UpdateReceiver::class.java).setPackage(activity.packageName),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
                    activity.runOnUiThread { onProgress("Installing…") }
                    session.commit(pi.intentSender)
                }
            } catch (e: Exception) {
                activity.runOnUiThread { onProgress("Update failed: ${e.message}") }
            }
        }.start()
    }
}

/** Receives the installer's status; shows Android's confirm screen when it asks for it. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> Unit // the app restarts on the new version
            else -> {
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "unknown error"
                Toast.makeText(context, "Update not installed: $msg", Toast.LENGTH_LONG).show()
            }
        }
    }
}
