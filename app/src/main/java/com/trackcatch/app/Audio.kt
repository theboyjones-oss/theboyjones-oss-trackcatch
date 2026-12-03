package com.trackcatch.app

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/**
 * Records 16-bit PCM from either other apps' playback (AudioPlaybackCapture) or the microphone,
 * resamples to 16 kHz mono, and keeps a rolling buffer the recogniser can read from.
 */
class AudioCapture(private val projection: MediaProjection?) {
    enum class Source(val label: String) { PLAYBACK("phone audio"), MIC("microphone") }

    companion object {
        const val OUT_RATE = 16_000
        private const val IN_RATE = 44_100
        private const val MAX_SECONDS = 32
    }

    @Volatile var source: Source = if (projection != null) Source.PLAYBACK else Source.MIC
        private set

    private val lock = Object()
    private val buffer = ShortArray(OUT_RATE * MAX_SECONDS)
    private var length = 0          // samples written (capped at buffer size, oldest dropped)
    private var totalSamples = 0L   // samples since the current source started
    private var sumSquares = 0.0    // energy since the current source started

    @Volatile private var running = false
    private var record: AudioRecord? = null
    private var thread: Thread? = null

    @SuppressLint("MissingPermission")
    private fun buildRecord(src: Source): AudioRecord {
        val channelMask = if (src == Source.PLAYBACK) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(IN_RATE)
            .setChannelMask(channelMask)
            .build()
        val minBuf = AudioRecord.getMinBufferSize(IN_RATE, channelMask, AudioFormat.ENCODING_PCM_16BIT)
        val builder = AudioRecord.Builder()
            .setAudioFormat(format)
            .setBufferSizeInBytes(maxOf(minBuf * 4, IN_RATE * 2 * 2))
        if (src == Source.PLAYBACK) {
            val cfg = AudioPlaybackCaptureConfiguration.Builder(projection!!)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()
            builder.setAudioPlaybackCaptureConfig(cfg)
        } else {
            builder.setAudioSource(MediaRecorder.AudioSource.MIC)
        }
        val r = builder.build()
        if (r.state != AudioRecord.STATE_INITIALIZED) { r.release(); throw IllegalStateException("Audio recorder could not start") }
        return r
    }

    fun start() = startSource(source)

    /** Switches to the microphone, discarding what was captured so far (used when playback capture is silent). */
    fun switchToMic() {
        stopInternal()
        synchronized(lock) { length = 0; totalSamples = 0; sumSquares = 0.0 }
        source = Source.MIC
        startSource(Source.MIC)
    }

    private fun startSource(src: Source) {
        val r = buildRecord(src)
        record = r
        running = true
        r.startRecording()
        val channels = if (src == Source.PLAYBACK) 2 else 1
        thread = Thread({ loop(r, channels) }, "TrackCatch-audio").apply { start() }
    }

    private fun loop(r: AudioRecord, channels: Int) {
        val inBuf = ShortArray(IN_RATE / 10 * channels)       // 100 ms
        val ratio = IN_RATE.toDouble() / OUT_RATE
        var pos = 0.0                                          // fractional read position into mono stream
        var carry = ShortArray(0)                               // leftover mono samples between reads
        while (running) {
            val n = r.read(inBuf, 0, inBuf.size)
            if (n <= 0) { if (n < 0) break else continue }
            val frames = n / channels
            val mono = ShortArray(carry.size + frames)
            System.arraycopy(carry, 0, mono, 0, carry.size)
            for (f in 0 until frames) {
                var s = 0
                for (c in 0 until channels) s += inBuf[f * channels + c]
                mono[carry.size + f] = (s / channels).toShort()
            }
            val out = ArrayList<Short>(frames)
            // Linear resample with a 3-tap average as a cheap anti-alias filter.
            while (pos + 2 < mono.size) {
                val i = pos.toInt()
                val frac = pos - i
                val a = (mono[maxOf(i - 1, 0)] + 2 * mono[i] + mono[i + 1]) / 4.0
                val b = (mono[i] + 2 * mono[i + 1] + mono[i + 2]) / 4.0
                out += (a + (b - a) * frac).toInt().coerceIn(-32768, 32767).toShort()
                pos += ratio
            }
            val keepFrom = maxOf(pos.toInt() - 1, 0)
            carry = mono.copyOfRange(keepFrom, mono.size)
            pos -= keepFrom
            append(out)
        }
    }

    private fun append(samples: List<Short>) = synchronized(lock) {
        val overflow = length + samples.size - buffer.size
        if (overflow > 0) {
            val drop = minOf(overflow, length)
            System.arraycopy(buffer, drop, buffer, 0, length - drop)
            length -= drop
        }
        for (s in samples.takeLast(buffer.size - length)) {
            buffer[length++] = s
            sumSquares += s.toDouble() * s
        }
        totalSamples += samples.size
    }

    val secondsCaptured: Double get() = synchronized(lock) { totalSamples.toDouble() / OUT_RATE }

    /** Root-mean-square level of everything captured from the current source (0..32767). */
    val rms: Double get() = synchronized(lock) { if (totalSamples == 0L) 0.0 else sqrt(sumSquares / totalSamples) }

    /** The most recent [seconds] of audio as a 16 kHz mono WAV file. */
    fun lastSecondsWav(seconds: Int): ByteArray = synchronized(lock) {
        val n = minOf(length, seconds * OUT_RATE)
        Wav.encode(buffer.copyOfRange(length - n, length), OUT_RATE)
    }

    private fun stopInternal() {
        running = false
        try { record?.stop() } catch (_: Exception) {}
        thread?.join(500)
        try { record?.release() } catch (_: Exception) {}
        record = null
        thread = null
    }

    fun stop() {
        stopInternal()
        try { projection?.stop() } catch (_: Exception) {}
    }
}

object Wav {
    fun encode(pcm: ShortArray, rate: Int): ByteArray {
        val dataLen = pcm.size * 2
        val bb = ByteBuffer.allocate(44 + dataLen).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("RIFF".toByteArray()); bb.putInt(36 + dataLen); bb.put("WAVE".toByteArray())
        bb.put("fmt ".toByteArray()); bb.putInt(16); bb.putShort(1); bb.putShort(1)
        bb.putInt(rate); bb.putInt(rate * 2); bb.putShort(2); bb.putShort(16)
        bb.put("data".toByteArray()); bb.putInt(dataLen)
        pcm.forEach { bb.putShort(it) }
        return bb.array()
    }
}

data class Recognition(
    val matched: Boolean,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val youtubeId: String? = null,
    val isrc: String? = null,
    val score: Int? = null,
    val provider: String = "",
) {
    /** AudD returns no score (a returned result is already a match); ACRCloud scores 0-100. */
    val confident: Boolean get() = matched && title.isNotBlank() && (score == null || score >= 70)
}

/** Sends a short WAV clip to your TrackCatch backend, which holds the recognition provider's secret. */
class Recognizer(private val settings: Settings) {
    fun identify(wav: ByteArray): Recognition {
        val headers = mutableMapOf("Accept" to "application/json")
        if (settings.appKey.isNotBlank()) headers["x-trackcatch-key"] = settings.appKey
        val text = Http.request(
            settings.backendUrl + "/recognize", "POST",
            headers = headers, body = wav, contentType = "audio/wav", timeoutMs = 25_000,
        )
        val o = JSONObject(text)
        if (o.has("error")) throw IllegalStateException(o.optString("error"))
        return Recognition(
            matched = o.optBoolean("matched"),
            title = o.optString("title"),
            artist = o.optString("artist"),
            album = o.optString("album"),
            youtubeId = o.optString("youtubeId").takeIf { it.isNotBlank() && it != "null" },
            isrc = o.optString("isrc").takeIf { it.isNotBlank() && it != "null" },
            score = if (o.has("score") && !o.isNull("score")) o.optInt("score") else null,
            provider = o.optString("provider"),
        )
    }
}
