package com.trackcatch.app

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** User-editable configuration (none of this is secret). */
class Settings(context: Context) {
    private val p: SharedPreferences =
        context.applicationContext.getSharedPreferences("trackcatch", Context.MODE_PRIVATE)

    var backendUrl: String
        get() = (p.getString("backendUrl", null) ?: BuildConfig.DEFAULT_BACKEND_URL).trim().trimEnd('/')
        set(v) = p.edit().putString("backendUrl", v.trim().trimEnd('/')).apply()

    /** Optional shared key that the backend checks, to stop strangers using your recognition quota. */
    var appKey: String
        get() = p.getString("appKey", "") ?: ""
        set(v) = p.edit().putString("appKey", v.trim()).apply()

    /** HTTPS address on the backend that Google redirects to; it bounces the result back into the app. */
    val oauthRedirectUri: String get() = "$backendUrl/oauth-callback"

    var playlistId: String?
        get() = p.getString("playlistId", null)
        set(v) = p.edit().putString("playlistId", v).apply()

    var playlistName: String?
        get() = p.getString("playlistName", null)
        set(v) = p.edit().putString("playlistName", v).apply()

    /** "auto" = phone playback capture with microphone fallback, "mic" = microphone only. */
    var captureMode: String
        get() = p.getString("captureMode", "auto") ?: "auto"
        set(v) = p.edit().putString("captureMode", v).apply()

    var lastWidgetText: String
        get() = p.getString("lastWidgetText", "Tap to catch a song") ?: "Tap to catch a song"
        set(v) = p.edit().putString("lastWidgetText", v).apply()

    val isBackendConfigured: Boolean get() = backendUrl.startsWith("https://")
}

/** Small encrypted key/value store for sign-in tokens, backed by an Android Keystore AES-GCM key. */
class SecureStore(context: Context) {
    private val p = context.applicationContext.getSharedPreferences("trackcatch_secure", Context.MODE_PRIVATE)
    private val alias = "trackcatch_tokens"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    fun put(name: String, value: String?) {
        if (value == null) { p.edit().remove(name).apply(); return }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        val enc = c.doFinal(value.toByteArray(Charsets.UTF_8))
        val blob = Base64.encodeToString(c.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(enc, Base64.NO_WRAP)
        p.edit().putString(name, blob).apply()
    }

    fun get(name: String): String? {
        val blob = p.getString(name, null) ?: return null
        return try {
            val (iv, data) = blob.split(":", limit = 2)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
            String(c.doFinal(Base64.decode(data, Base64.NO_WRAP)), Charsets.UTF_8)
        } catch (e: Exception) {
            null
        }
    }

    fun clear() = p.edit().clear().apply()
}

class HttpException(val code: Int, val body: String) : IOException("HTTP $code: ${body.take(300)}")

/** Minimal blocking HTTP helper. Always call off the main thread. */
object Http {
    fun request(
        url: String,
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
        contentType: String? = null,
        timeoutMs: Int = 20_000,
    ): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            if (body != null) {
                conn.doOutput = true
                if (contentType != null) conn.setRequestProperty("Content-Type", contentType)
                conn.setFixedLengthStreamingMode(body.size)
                conn.outputStream.use { it.write(body) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.use { s ->
                val out = ByteArrayOutputStream(); s.copyTo(out); out.toString("UTF-8")
            } ?: ""
            if (code !in 200..299) throw HttpException(code, text)
            return text
        } finally {
            conn.disconnect()
        }
    }

    fun form(vararg pairs: Pair<String, String>): ByteArray =
        pairs.joinToString("&") { (k, v) -> enc(k) + "=" + enc(v) }.toByteArray(Charsets.UTF_8)

    fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
}

/** One recognition attempt outcome, as shown in history. */
data class HistoryEntry(
    val time: Long,
    val status: String,          // ADDED, ALREADY_IN_PLAYLIST, IDENTIFIED, NOT_ON_YOUTUBE, NO_MATCH, ERROR
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val videoId: String = "",
    val playlistName: String = "",
    val source: String = "",     // "phone audio" / "microphone"
    val message: String = "",
) {
    fun toJson() = JSONObject().apply {
        put("time", time); put("status", status); put("title", title); put("artist", artist)
        put("album", album); put("videoId", videoId); put("playlistName", playlistName)
        put("source", source); put("message", message)
    }

    companion object {
        fun fromJson(o: JSONObject) = HistoryEntry(
            o.optLong("time"), o.optString("status"), o.optString("title"), o.optString("artist"),
            o.optString("album"), o.optString("videoId"), o.optString("playlistName"),
            o.optString("source"), o.optString("message"),
        )
    }
}

object History {
    private const val MAX = 300
    private fun file(c: Context) = File(c.filesDir, "history.json")

    @Synchronized
    fun all(c: Context): List<HistoryEntry> = try {
        val arr = JSONArray(file(c).takeIf { it.exists() }?.readText() ?: "[]")
        (0 until arr.length()).map { HistoryEntry.fromJson(arr.getJSONObject(it)) }
    } catch (e: Exception) {
        emptyList()
    }

    @Synchronized
    fun add(c: Context, e: HistoryEntry) {
        val list = listOf(e) + all(c)
        val arr = JSONArray()
        list.take(MAX).forEach { arr.put(it.toJson()) }
        file(c).writeText(arr.toString())
    }

    /** Replaces the entry recorded at [time] (or adds it if it has gone). */
    @Synchronized
    fun replace(c: Context, time: Long, e: HistoryEntry) {
        val old = all(c)
        val list = if (old.any { it.time == time }) old.map { if (it.time == time) e else it } else listOf(e) + old
        val arr = JSONArray()
        list.take(MAX).forEach { arr.put(it.toJson()) }
        file(c).writeText(arr.toString())
    }

    @Synchronized
    fun clear(c: Context) { file(c).delete() }
}

/** Live state of the current catch, observed by the UI and the widget. */
object CatchState {
    enum class Phase { IDLE, LISTENING, IDENTIFYING, SAVING, DONE, FAILED }

    data class Snapshot(
        val phase: Phase = Phase.IDLE,
        val secondsLeft: Int = 0,
        val message: String = "",
        val result: HistoryEntry? = null,
        /** True for Identify Song: find the song, then ask before saving it. */
        val identifyOnly: Boolean = false,
    )

    private val main = Handler(Looper.getMainLooper())
    private val listeners = mutableSetOf<(Snapshot) -> Unit>()

    @Volatile var current = Snapshot()
        private set

    val isBusy get() = current.phase in setOf(Phase.LISTENING, Phase.IDENTIFYING, Phase.SAVING)

    fun update(s: Snapshot) {
        current = s
        main.post { listeners.toList().forEach { it(s) } }
    }

    fun observe(l: (Snapshot) -> Unit) { listeners += l; l(current) }
    fun remove(l: (Snapshot) -> Unit) { listeners -= l }
}
