package com.trackcatch.app

import android.content.Context
import android.net.Uri
import android.util.Base64
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom

data class YtVideo(val id: String, val title: String, val channel: String)
data class YtPlaylist(val id: String, val name: String, val total: Int)

class YouTubeNotConnected(msg: String = "YouTube Music is not connected") : Exception(msg)
class YouTubeQuotaExceeded : Exception("Today's YouTube API allowance is used up. It resets at 8am UK time.")
class YouTubeNoChannel : Exception("Your Google account needs a YouTube channel before playlists can be changed. Open YouTube, tap your profile → Create a channel, then try again.")

/**
 * Google OAuth (Authorization Code + PKCE) for YouTube.
 * The Google client secret lives only on the TrackCatch backend, which performs the token
 * exchange and refreshes; the app never sees it. Tokens are stored encrypted on the phone.
 */
class YouTubeAuth(private val context: Context) {
    private val settings = Settings(context)
    private val store = SecureStore(context)

    companion object {
        const val SCOPE = "https://www.googleapis.com/auth/youtube"
    }

    val isConnected: Boolean get() = store.get("refresh_token") != null
    val displayName: String? get() = store.get("display_name")

    private fun backendHeaders(): Map<String, String> {
        val h = mutableMapOf("Accept" to "application/json")
        if (settings.appKey.isNotBlank()) h["x-trackcatch-key"] = settings.appKey
        return h
    }

    /** Reads the (public) Google client ID from the backend. Blocking. */
    private fun clientId(): String {
        val cfg = JSONObject(Http.request(settings.backendUrl + "/config", headers = backendHeaders()))
        return cfg.optString("googleClientId").takeIf { it.isNotBlank() }
            ?: error("The backend has no GOOGLE_CLIENT_ID set (see setup guide).")
    }

    /** Builds the Google sign-in URL and remembers the PKCE verifier + state. Blocking (fetches client ID). */
    fun buildAuthorizeUri(): Uri {
        val rnd = SecureRandom()
        val verifier = b64url(ByteArray(64).also { rnd.nextBytes(it) })
        val challenge = b64url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
        val state = b64url(ByteArray(16).also { rnd.nextBytes(it) })
        store.put("pkce_verifier", verifier)
        store.put("pkce_state", state)
        return Uri.parse("https://accounts.google.com/o/oauth2/v2/auth").buildUpon()
            .appendQueryParameter("client_id", clientId())
            .appendQueryParameter("redirect_uri", settings.oauthRedirectUri)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("scope", SCOPE)
            .appendQueryParameter("code_challenge", challenge)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("state", state)
            .appendQueryParameter("access_type", "offline")
            .appendQueryParameter("prompt", "consent")
            .build()
    }

    /** Swaps the returned code for tokens via the backend, then reads the channel name. Blocking. */
    fun completeAuthorization(code: String, state: String?) {
        val expected = store.get("pkce_state")
        require(expected != null && expected == state) { "Sign-in state mismatch. Please try connecting again." }
        val verifier = store.get("pkce_verifier") ?: error("Sign-in expired. Please try connecting again.")
        val body = JSONObject().put("code", code).put("code_verifier", verifier).put("redirect_uri", settings.oauthRedirectUri)
        val json = JSONObject(Http.request(settings.backendUrl + "/google-token", "POST", backendHeaders(),
            body.toString().toByteArray(), "application/json"))
        if (json.optString("refresh_token").isBlank()) error("Google didn't return a long-term sign-in. Remove TrackCatch at myaccount.google.com → Security → Third-party access, then connect again.")
        saveTokens(json)
        store.put("pkce_verifier", null)
        store.put("pkce_state", null)
        val ch = JSONObject(Http.request("https://www.googleapis.com/youtube/v3/channels?part=snippet&mine=true",
            headers = mapOf("Authorization" to "Bearer ${json.getString("access_token")}")))
        val title = ch.optJSONArray("items")?.optJSONObject(0)?.optJSONObject("snippet")?.optString("title")
        store.put("display_name", title?.takeIf { it.isNotBlank() } ?: "signed in (no channel yet)")
    }

    private fun saveTokens(json: JSONObject) {
        store.put("access_token", json.getString("access_token"))
        json.optString("refresh_token").takeIf { it.isNotBlank() }?.let { store.put("refresh_token", it) }
        val expiresAt = System.currentTimeMillis() + json.optLong("expires_in", 3600) * 1000 - 60_000
        store.put("expires_at", expiresAt.toString())
    }

    /** Valid access token, refreshed through the backend when needed. Blocking. */
    @Synchronized
    fun accessToken(forceRefresh: Boolean = false): String {
        val refresh = store.get("refresh_token") ?: throw YouTubeNotConnected()
        val token = store.get("access_token")
        val exp = store.get("expires_at")?.toLongOrNull() ?: 0
        if (!forceRefresh && token != null && System.currentTimeMillis() < exp) return token
        try {
            val json = JSONObject(Http.request(settings.backendUrl + "/google-refresh", "POST", backendHeaders(),
                JSONObject().put("refresh_token", refresh).toString().toByteArray(), "application/json"))
            saveTokens(json)
            return json.getString("access_token")
        } catch (e: HttpException) {
            if (e.code == 400 || e.code == 401) {
                if (e.body.contains("invalid_grant")) {
                    disconnect()
                    throw YouTubeNotConnected("Your YouTube sign-in has expired (Google limits test apps to 7 days). Tap Connect to sign in again.")
                }
            }
            throw e
        }
    }

    fun disconnect() {
        store.clear()
        settings.playlistId = null
        settings.playlistName = null
    }

    private fun b64url(b: ByteArray) = Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
}

/** YouTube Data API v3. Playlists here are the same playlists YouTube Music shows in your Library. */
class YouTubeApi(context: Context) {
    private val auth = YouTubeAuth(context)
    private val base = "https://www.googleapis.com/youtube/v3"

    private fun call(method: String, path: String, body: JSONObject? = null): JSONObject {
        fun go(token: String) = Http.request(
            base + path, method,
            headers = mapOf("Authorization" to "Bearer $token", "Accept" to "application/json"),
            body = body?.toString()?.toByteArray(),
            contentType = if (body != null) "application/json" else null,
        )
        val text = try {
            try { go(auth.accessToken()) } catch (e: HttpException) {
                if (e.code == 401) go(auth.accessToken(forceRefresh = true)) else throw e
            }
        } catch (e: HttpException) {
            if (e.code == 403 && (e.body.contains("quotaExceeded") || e.body.contains("rateLimitExceeded") || e.body.contains("dailyLimitExceeded"))) throw YouTubeQuotaExceeded()
            if (e.body.contains("youtubeSignupRequired") || e.body.contains("channelNotFound")) throw YouTubeNoChannel()
            throw e
        }
        return if (text.isBlank()) JSONObject() else JSONObject(text)
    }

    fun myPlaylists(): List<YtPlaylist> {
        val out = mutableListOf<YtPlaylist>()
        var token: String? = ""
        var guard = 0
        while (token != null && guard++ < 20) {
            val page = call("GET", "/playlists?part=snippet,contentDetails&mine=true&maxResults=50" +
                    if (token.isNotEmpty()) "&pageToken=" + Http.enc(token) else "")
            val items = page.optJSONArray("items")
            for (i in 0 until (items?.length() ?: 0)) {
                val p = items!!.optJSONObject(i) ?: continue
                out += YtPlaylist(p.getString("id"), p.optJSONObject("snippet")?.optString("title") ?: "Untitled",
                    p.optJSONObject("contentDetails")?.optInt("itemCount") ?: 0)
            }
            token = page.optString("nextPageToken").takeIf { it.isNotBlank() }
        }
        return out
    }

    fun createPlaylist(name: String): YtPlaylist {
        val p = call("POST", "/playlists?part=snippet,status", JSONObject()
            .put("snippet", JSONObject().put("title", name).put("description", "Songs caught with TrackCatch"))
            .put("status", JSONObject().put("privacyStatus", "private")))
        return YtPlaylist(p.getString("id"), p.optJSONObject("snippet")?.optString("title") ?: name, 0)
    }

    /**
     * Finds the best YouTube Music version of a song. Uses the recogniser's YouTube ID when given
     * (cheap), otherwise one search (the scarce quota) ranked towards "Artist - Topic" official audio.
     */
    fun findSong(title: String, artist: String, hintId: String?): YtVideo? {
        if (!hintId.isNullOrBlank()) {
            val r = call("GET", "/videos?part=snippet&id=" + Http.enc(hintId))
            r.optJSONArray("items")?.optJSONObject(0)?.let { v ->
                val s = v.optJSONObject("snippet")
                return YtVideo(v.getString("id"), decode(s?.optString("title") ?: title), s?.optString("channelTitle") ?: "")
            }
        }
        val firstArtist = artist.split(",", "&", " feat", " ft.", " x ").first().trim()
        val q = "$firstArtist ${clean(title)}"
        val r = call("GET", "/search?part=snippet&type=video&videoCategoryId=10&maxResults=10&q=" + Http.enc(q))
        val items = r.optJSONArray("items") ?: return null
        val wantTitle = norm(clean(title))
        val wantArtist = norm(firstArtist)
        val origWords = title.lowercase()
        val badWords = listOf("live", "cover", "karaoke", "remix", "instrumental", "slowed", "reverb", "sped up", "8d", "nightcore", "reaction", "tutorial", "acoustic", "piano")
        var best: YtVideo? = null
        var bestScore = Int.MIN_VALUE
        for (i in 0 until items.length()) {
            val it = items.optJSONObject(i) ?: continue
            val id = it.optJSONObject("id")?.optString("videoId")?.takeIf { s -> s.isNotBlank() } ?: continue
            val sn = it.optJSONObject("snippet") ?: continue
            val vTitle = decode(sn.optString("title"))
            val channel = decode(sn.optString("channelTitle"))
            val nt = norm(vTitle); val nc = norm(channel)
            var score = 0
            if (nt.contains(wantTitle)) score += 30 else score -= 40
            if (nc.contains(wantArtist) || nt.contains(wantArtist)) score += 15
            if (channel.endsWith(" - Topic")) score += 50
            if (vTitle.contains("official audio", true)) score += 10
            if (vTitle.contains("official video", true) || vTitle.contains("official music video", true)) score += 6
            if (channel.contains("vevo", true)) score += 5
            badWords.forEach { w -> if (vTitle.lowercase().contains(w) && !origWords.contains(w)) score -= 30 }
            score -= i // prefer YouTube's own ranking on ties
            if (score > bestScore) { bestScore = score; best = YtVideo(id, vTitle, channel) }
        }
        return best?.takeIf { bestScore >= 20 }
    }

    /** True if this video, or the same song (title + artist), is already in the playlist. */
    fun playlistContains(playlistId: String, video: YtVideo, title: String, artist: String): Boolean {
        val wantTitle = norm(clean(title))
        val wantArtist = norm(artist.split(",", "&").first())
        var token: String? = ""
        var guard = 0
        while (token != null && guard++ < 100) {
            val page = call("GET", "/playlistItems?part=snippet,contentDetails&maxResults=50&playlistId=" + Http.enc(playlistId) +
                    if (token.isNotEmpty()) "&pageToken=" + Http.enc(token) else "")
            val items = page.optJSONArray("items")
            for (i in 0 until (items?.length() ?: 0)) {
                val it = items!!.optJSONObject(i) ?: continue
                val vid = it.optJSONObject("contentDetails")?.optString("videoId")
                    ?: it.optJSONObject("snippet")?.optJSONObject("resourceId")?.optString("videoId")
                if (vid == video.id) return true
                val sn = it.optJSONObject("snippet") ?: continue
                val t = norm(decode(sn.optString("title")))
                val owner = norm(decode(sn.optString("videoOwnerChannelTitle")))
                if (wantTitle.isNotEmpty() && t.contains(wantTitle) && (owner.contains(wantArtist) || t.contains(wantArtist))) return true
            }
            token = page.optString("nextPageToken").takeIf { it.isNotBlank() }
        }
        return false
    }

    fun addToPlaylist(playlistId: String, videoId: String) {
        call("POST", "/playlistItems?part=snippet", JSONObject().put("snippet", JSONObject()
            .put("playlistId", playlistId)
            .put("resourceId", JSONObject().put("kind", "youtube#video").put("videoId", videoId))))
    }

    /** Every song in a playlist: (videoId, video title, owning channel). 1 quota unit per 50 songs. */
    fun playlistSongs(playlistId: String): List<Triple<String, String, String>> {
        val out = mutableListOf<Triple<String, String, String>>()
        var token: String? = ""
        var guard = 0
        while (token != null && guard++ < 200) {
            val page = call("GET", "/playlistItems?part=snippet,contentDetails&maxResults=50&playlistId=" + Http.enc(playlistId) +
                    if (token.isNotEmpty()) "&pageToken=" + Http.enc(token) else "")
            val items = page.optJSONArray("items")
            for (i in 0 until (items?.length() ?: 0)) {
                val it = items!!.optJSONObject(i) ?: continue
                val sn = it.optJSONObject("snippet") ?: continue
                val vid = it.optJSONObject("contentDetails")?.optString("videoId")
                    ?: sn.optJSONObject("resourceId")?.optString("videoId") ?: continue
                val title = decode(sn.optString("title"))
                if (title == "Deleted video" || title == "Private video") continue
                out += Triple(vid, title, decode(sn.optString("videoOwnerChannelTitle")))
            }
            token = page.optString("nextPageToken").takeIf { it.isNotBlank() }
        }
        return out
    }

    private fun clean(s: String) = s.replace(Regex("\\s*[(\\[][^)\\]]*[)\\]]"), "")
        .replace(Regex("\\s+-\\s+.*$"), "").trim()

    private fun norm(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N}]"), "")

    private fun decode(s: String) = s.replace("&amp;", "&").replace("&#39;", "'").replace("&quot;", "\"")
        .replace("&lt;", "<").replace("&gt;", ">")
}

fun youTubeMusicLink(videoId: String) = "https://music.youtube.com/watch?v=$videoId"
