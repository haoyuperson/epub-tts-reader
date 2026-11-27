package com.tingshu.reader.playback

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext

/**
 * Streams float PCM into an [AudioTrack] and keeps track of which tagged segment is audible.
 *
 * Writes are non-blocking and cooperative, so a session can be cancelled at any time without
 * being stuck inside `AudioTrack.write`. All write/lifecycle calls must come from one thread;
 * [currentTag] may be called from any thread.
 */
class AudioSink<T : Any> {

    private class Segment<T>(val startFrame: Long, var endFrame: Long, val tag: T)

    // Read from the main thread (highlight ticker, pause/resume) while the audio thread replaces it.
    @Volatile
    private var track: AudioTrack? = null
    var sampleRate: Int = 0
        private set
    private var bufferFrames = 0
    private var framesWritten = 0L
    private val segments = ArrayDeque<Segment<T>>()
    private val lock = Any()

    @Volatile
    private var paused = false

    @Volatile
    private var volume = 1f

    /** Creates the track for [rate] if needed. A different rate drains and replaces the old track. */
    suspend fun prepare(rate: Int) {
        if (track != null && rate == sampleRate) return
        if (track != null) {
            drain()
            releaseTrack()
        }
        val minBytes = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        // About 0.4 s of buffer: small enough for responsive highlighting, large enough to avoid underruns.
        val bytes = maxOf(minBytes, rate * 4 * 2 / 5)
        val newTrack = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(bytes)
            .build()
        newTrack.setVolume(volume)
        if (!paused) newTrack.play()
        track = newTrack
        sampleRate = rate
        bufferFrames = bytes / 4
        synchronized(lock) {
            framesWritten = 0
            segments.clear()
        }
    }

    /** Appends [samples] as part of the segment [tag] (consecutive writes with the same tag merge). */
    suspend fun write(samples: FloatArray, tag: T) {
        val t = track ?: error("prepare() first")
        synchronized(lock) {
            val last = segments.lastOrNull()
            if (last != null && last.tag == tag && last.endFrame == framesWritten) {
                last.endFrame += samples.size
            } else {
                segments.addLast(Segment(framesWritten, framesWritten + samples.size, tag))
            }
        }
        var offset = 0
        while (offset < samples.size) {
            currentCoroutineContext().ensureActive()
            val written = t.write(samples, offset, samples.size - offset, AudioTrack.WRITE_NON_BLOCKING)
            if (written < 0) throw IllegalStateException("AudioTrack.write failed: $written")
            if (written == 0) {
                delay(15)
            } else {
                offset += written
                synchronized(lock) { framesWritten += written }
            }
            pruneSegments()
        }
    }

    suspend fun writeSilence(durationMs: Long, tag: T) {
        if (durationMs <= 0 || sampleRate == 0) return
        write(FloatArray((sampleRate * durationMs / 1000).toInt()), tag)
    }

    /** Waits until everything written so far has been played. */
    suspend fun drain() {
        val t = track ?: return
        val target = synchronized(lock) { framesWritten }
        // Push the tail out: some devices only start or finish playback once the buffer is full.
        val padding = FloatArray(bufferFrames)
        var offset = 0
        var lastHead = -1L
        var stalledSince = System.currentTimeMillis()
        while (playedFrames() < target) {
            currentCoroutineContext().ensureActive()
            if (offset < padding.size) {
                val written = t.write(padding, offset, padding.size - offset, AudioTrack.WRITE_NON_BLOCKING)
                if (written > 0) offset += written
            }
            val head = playedFrames()
            val now = System.currentTimeMillis()
            if (head != lastHead || paused) {
                lastHead = head
                stalledSince = now
            } else if (now - stalledSince > 2_000) {
                break // The track stopped advancing; don't hang forever.
            }
            delay(20)
        }
    }

    fun playedFrames(): Long {
        val t = track ?: return 0
        // The audio thread may release the track between the read above and this call.
        return runCatching { t.playbackHeadPosition.toLong() and 0xFFFFFFFFL }.getOrDefault(0L)
    }

    /** The tag of the segment currently being heard, or null before anything was written. */
    fun currentTag(): T? {
        val head = playedFrames()
        synchronized(lock) {
            if (segments.isEmpty()) return null
            for (segment in segments) {
                if (head < segment.endFrame) return segment.tag
            }
            return segments.last().tag
        }
    }

    private fun pruneSegments() {
        val head = playedFrames()
        synchronized(lock) {
            while (segments.size > 1 && segments.first().endFrame <= head) segments.removeFirst()
        }
    }

    fun pause() {
        paused = true
        runCatching { track?.pause() }
    }

    fun resume() {
        paused = false
        runCatching { track?.play() }
    }

    fun setVolume(value: Float) {
        volume = value
        runCatching { track?.setVolume(value) }
    }

    /** Drops everything buffered and forgets the segments, keeping the track for reuse. */
    fun flush() {
        // Re-create on the next prepare(): the head position does not reset reliably after flush.
        releaseTrack()
        synchronized(lock) {
            framesWritten = 0
            segments.clear()
        }
    }

    fun release() {
        releaseTrack()
    }

    private fun releaseTrack() {
        val old = track
        // Unpublish first so other threads stop using it before it is released.
        track = null
        sampleRate = 0
        old?.let {
            runCatching { it.pause() }
            runCatching { it.flush() }
            it.release()
        }
    }
}
