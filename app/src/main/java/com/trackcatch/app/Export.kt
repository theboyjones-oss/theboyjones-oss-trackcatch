package com.trackcatch.app

import android.content.Context

data class ExportSong(val title: String, val artist: String, val album: String)

/**
 * Turns a YouTube Music playlist into a clean song list that playlist-transfer services
 * (TuneMyMusic, Soundiiz) can import into Spotify. Uses TrackCatch's own history for clean
 * title/artist/album where possible, otherwise tidies the YouTube video title.
 */
object PlaylistExport {
    fun songs(context: Context, playlistId: String): List<ExportSong> {
        val known = History.all(context).filter { it.videoId.isNotBlank() && it.title.isNotBlank() }
            .associateBy { it.videoId }
        return YouTubeApi(context).playlistSongs(playlistId).map { (vid, videoTitle, channel) ->
            known[vid]?.let { ExportSong(it.title, it.artist, it.album) } ?: parse(videoTitle, channel)
        }.distinctBy { (it.artist + "|" + it.title).lowercase() }
    }

    private val junk = Regex(
        "\\s*[(\\[][^)\\]]*(official|lyric|audio|video|remaster|visuali[sz]er|\\bhd\\b|\\b4k\\b)[^)\\]]*[)\\]]",
        RegexOption.IGNORE_CASE,
    )

    /** Best guess at artist/title from a YouTube upload. */
    fun parse(videoTitle: String, channel: String): ExportSong {
        val t = videoTitle.replace(junk, "").trim()
        if (channel.endsWith(" - Topic")) return ExportSong(t, channel.removeSuffix(" - Topic").trim(), "")
        val dash = Regex("\\s+[-–—]\\s+").find(t)
        if (dash != null) {
            return ExportSong(t.substring(dash.range.last + 1).trim(), t.substring(0, dash.range.first).trim(), "")
        }
        val artist = channel.replace(Regex("(?i)vevo$|\\s*official$"), "").trim()
        return ExportSong(t, artist, "")
    }

    fun csv(songs: List<ExportSong>): String {
        fun q(v: String) = "\"" + v.replace("\"", "\"\"") + "\""
        val sb = StringBuilder("Track name,Artist name,Album\n")
        songs.forEach { sb.append(q(it.title)).append(',').append(q(it.artist)).append(',').append(q(it.album)).append('\n') }
        return sb.toString()
    }

    fun text(songs: List<ExportSong>): String = songs.joinToString("\n") { "${it.artist} - ${it.title}" }
}
