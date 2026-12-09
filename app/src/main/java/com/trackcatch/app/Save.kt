package com.trackcatch.app

import android.content.Context
import org.json.JSONObject

/**
 * Saving an identified song to the chosen YouTube Music playlist. Used straight after a
 * Catch Song, and later when the user says "Save" after an Identify Song.
 * Blocking: always call off the main thread.
 */
object SongSaver {
    /** Returns [base] updated with the outcome (ADDED, ALREADY_IN_PLAYLIST, NOT_ON_YOUTUBE or IDENTIFIED + reason). */
    fun save(c: Context, base: HistoryEntry, youtubeHint: String?): HistoryEntry {
        val settings = Settings(c)
        val auth = YouTubeAuth(c)
        val playlistId = settings.playlistId
        if (!auth.isConnected) return base.copy(status = "IDENTIFIED", message = "Identified. Connect YouTube Music to save songs.")
        if (playlistId == null) return base.copy(status = "IDENTIFIED", message = "Identified. Choose a YouTube Music playlist to save songs.")
        return try {
            val api = YouTubeApi(c)
            val video = api.findSong(base.title, base.artist, youtubeHint)
                ?: return base.copy(status = "NOT_ON_YOUTUBE", message = "Identified, but couldn't find a matching song on YouTube Music.")
            val found = base.copy(videoId = video.id, playlistName = settings.playlistName ?: "")
            if (api.playlistContains(playlistId, video, base.title, base.artist)) {
                found.copy(status = "ALREADY_IN_PLAYLIST", message = "Already in ${settings.playlistName}.")
            } else {
                api.addToPlaylist(playlistId, video.id)
                found.copy(status = "ADDED", message = "Added to ${settings.playlistName}.")
            }
        } catch (e: YouTubeNotConnected) {
            base.copy(status = "IDENTIFIED", message = "Identified, but ${e.message?.replaceFirstChar { it.lowercase() }}")
        } catch (e: YouTubeQuotaExceeded) {
            base.copy(status = "IDENTIFIED", message = "Identified, but not saved: ${e.message}")
        } catch (e: YouTubeNoChannel) {
            base.copy(status = "IDENTIFIED", message = "Identified, but not saved. ${e.message}")
        } catch (e: HttpException) {
            val why = if (e.code == 403) "YouTube refused access (403). Check you're a test user on the Google Cloud consent screen."
            else "Server error ${e.code}"
            base.copy(status = "IDENTIFIED", message = "Identified, but saving to YouTube Music failed: $why")
        } catch (e: Exception) {
            base.copy(status = "IDENTIFIED", message = "Identified, but saving to YouTube Music failed: ${e.message ?: e.javaClass.simpleName}")
        }
    }
}

/** The song from the last Identify Song, waiting for the user to choose Save or Not now. */
object PendingSave {
    data class Item(val entry: HistoryEntry, val youtubeHint: String?, var asked: Boolean)

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("trackcatch_pending", Context.MODE_PRIVATE)

    fun set(c: Context, entry: HistoryEntry, youtubeHint: String?) {
        prefs(c).edit().putString("item", JSONObject().apply {
            put("entry", entry.toJson()); put("hint", youtubeHint ?: ""); put("asked", false)
        }.toString()).apply()
    }

    fun get(c: Context): Item? = try {
        prefs(c).getString("item", null)?.let { s ->
            val o = JSONObject(s)
            Item(HistoryEntry.fromJson(o.getJSONObject("entry")), o.optString("hint").ifBlank { null }, o.optBoolean("asked"))
        }
    } catch (e: Exception) { null }

    fun markAsked(c: Context) {
        val i = get(c) ?: return
        prefs(c).edit().putString("item", JSONObject().apply {
            put("entry", i.entry.toJson()); put("hint", i.youtubeHint ?: ""); put("asked", true)
        }.toString()).apply()
    }

    fun clear(c: Context) = prefs(c).edit().remove("item").apply()
}
