package com.tingshu.reader.playback

import android.util.Log
import com.tingshu.reader.data.BookProgress
import com.tingshu.reader.data.ReadingPosition
import com.tingshu.reader.epub.BookContent
import com.tingshu.reader.tts.PcmAudio
import com.tingshu.reader.tts.TtsEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

/** Positions to have synthesized ahead of time: the current sentence and the next [count]. */
object Lookahead {
    fun window(progress: BookProgress, from: ReadingPosition, count: Int): List<ReadingPosition> {
        val result = mutableListOf(from)
        var p = from
        repeat(count) {
            p = progress.next(p) ?: return result
            result += p
        }
        return result
    }

    /** Pause after a sentence, scaled with speed: longer at paragraph and chapter ends. */
    fun gapAfterMs(content: BookContent, position: ReadingPosition, speed: Float): Long {
        val chapter = content.chapters[position.chapter]
        val base = when {
            position.sentence == chapter.sentences.lastIndex -> 900L
            chapter.sentences[position.sentence].paragraphIndex !=
                chapter.sentences[position.sentence + 1].paragraphIndex -> 400L
            else -> 160L
        }
        return (base / speed.coerceAtLeast(0.5f)).toLong()
    }
}

/**
 * Sentence queue -> engine synthesis (with look-ahead) -> AudioTrack.
 *
 * Synthesis runs on its own single background thread, audio writing on another; listener
 * callbacks are delivered on the main thread.
 */
class SpeechPipeline(private val listener: Listener) {

    interface Listener {
        /** The sentence at [position] became audible. */
        fun onSentenceStarted(position: ReadingPosition)

        /** Waiting for synthesis (true) or audio is flowing again (false). */
        fun onBuffering(buffering: Boolean)

        /** The last sentence of the book has been played. */
        fun onFinished()

        fun onError(error: Throwable)
    }

    private data class Key(val position: ReadingPosition, val speed: Float, val engineId: Int)

    private val synthDispatcher = Executors.newSingleThreadExecutor { r ->
        // Text normalisation in the native engine recurses deeply; the default 1 MB stack is tight.
        Thread(null, r, "tts-synth", SYNTH_STACK_BYTES).apply { priority = Thread.NORM_PRIORITY + 1 }
    }.asCoroutineDispatcher()
    private val audioDispatcher = Executors.newSingleThreadExecutor { r ->
        Thread(r, "tts-audio").apply { priority = Thread.MAX_PRIORITY }
    }.asCoroutineDispatcher()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val sink = AudioSink<ReadingPosition>()

    /** Accessed only from [audioDispatcher]. */
    private val cache = LinkedHashMap<Key, Deferred<PcmAudio>>()
    private var session: Job? = null

    @Volatile
    var isPaused: Boolean = false
        private set

    /**
     * Starts reading [content] at [from]. Any running session is stopped first; already
     * synthesized look-ahead audio is reused when position, speed and engine still match.
     */
    fun start(
        content: BookContent,
        from: ReadingPosition,
        speed: Float,
        engine: TtsEngine,
        engineId: Int,
        paused: Boolean,
    ) {
        val previous = session
        isPaused = paused
        session = scope.launch(audioDispatcher) {
            previous?.cancelAndJoin()
            sink.flush()
            if (paused) sink.pause() else sink.resume()
            runSession(content, from, speed, engine, engineId)
        }
    }

    fun pause() {
        isPaused = true
        sink.pause()
    }

    fun resume() {
        isPaused = false
        sink.resume()
    }

    fun setVolume(volume: Float) = sink.setVolume(volume)

    /** Stops playback and drops buffered audio. */
    fun stop() {
        val previous = session
        session = null
        scope.launch(audioDispatcher) {
            previous?.cancelAndJoin()
            sink.flush()
            clearCache()
        }
    }

    /** Runs [block] on the synthesis thread after any synthesis already queued. */
    suspend fun <R> onSynthThread(block: suspend () -> R): R = withContext(synthDispatcher) { block() }

    fun release() {
        session?.cancel()
        scope.launch(audioDispatcher) {
            clearCache()
            sink.release()
        }.invokeOnCompletion {
            scope.cancel()
            synthDispatcher.close()
            audioDispatcher.close()
        }
    }

    private fun clearCache() {
        cache.values.forEach { it.cancel() }
        cache.clear()
    }

    private suspend fun runSession(
        content: BookContent,
        from: ReadingPosition,
        speed: Float,
        engine: TtsEngine,
        engineId: Int,
    ) {
        val progress = content.progress
        var position: ReadingPosition = progress.clamp(from)
        var consecutiveFailures = 0
        val ticker = scope.launch(Dispatchers.Main) {
            var last: ReadingPosition? = null
            while (isActive) {
                val current = sink.currentTag()
                if (current != null && current != last) {
                    last = current
                    listener.onSentenceStarted(current)
                }
                delay(TICK_MS)
            }
        }
        try {
            while (true) {
                val window = Lookahead.window(progress, position, LOOKAHEAD)
                val wanted = window.map { Key(it, speed, engineId) }.toSet()
                // Drop look-ahead that no longer applies (seek, speed or engine change).
                val iterator = cache.entries.iterator()
                while (iterator.hasNext()) {
                    val entry = iterator.next()
                    if (entry.key !in wanted) {
                        entry.value.cancel()
                        iterator.remove()
                    }
                }
                for (key in wanted) {
                    if (key !in cache) {
                        val text = content.sentence(key.position.chapter, key.position.sentence)?.text.orEmpty()
                        cache[key] = scope.async(synthDispatcher) { engine.synthesize(text, speed) }
                    }
                }
                val key = Key(position, speed, engineId)
                val pending = cache.getValue(key)
                val audio = if (pending.isCompleted) {
                    runCatching { pending.await() }
                } else {
                    val notice = scope.launch(Dispatchers.Main) {
                        delay(BUFFERING_NOTICE_MS)
                        listener.onBuffering(true)
                    }
                    val result = runCatching { pending.await() }
                    if (notice.isCompleted) withContext(Dispatchers.Main) { listener.onBuffering(false) }
                    notice.cancel()
                    result
                }
                cache.remove(key)
                audio.exceptionOrNull()?.let { if (it is CancellationException) throw it }

                val pcm = audio.getOrNull()
                if (pcm == null) {
                    consecutiveFailures++
                    Log.w(TAG, "Synthesis failed at $position", audio.exceptionOrNull())
                    if (consecutiveFailures >= MAX_FAILURES) {
                        val error = audio.exceptionOrNull() ?: IllegalStateException("Synthesis failed")
                        withContext(Dispatchers.Main) { listener.onError(error) }
                        return
                    }
                } else {
                    consecutiveFailures = 0
                }
                val rate = pcm?.sampleRate?.takeIf { it > 0 } ?: sink.sampleRate.takeIf { it > 0 } ?: DEFAULT_RATE
                sink.prepare(rate)
                sink.write(pcm?.samples ?: FloatArray(0), position)
                sink.writeSilence(Lookahead.gapAfterMs(content, position, speed), position)

                position = progress.next(position) ?: break
            }
            sink.drain()
            // Make sure the final sentence was reported before finishing.
            withContext(Dispatchers.Main) { listener.onFinished() }
        } finally {
            ticker.cancel()
        }
    }

    private companion object {
        const val TAG = "SpeechPipeline"
        const val LOOKAHEAD = 2
        const val TICK_MS = 40L
        const val BUFFERING_NOTICE_MS = 300L
        const val MAX_FAILURES = 3
        const val DEFAULT_RATE = 22050
        const val SYNTH_STACK_BYTES = 8L * 1024 * 1024
    }
}
