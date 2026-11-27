package com.tingshu.reader.tts

/** Mono PCM audio, samples in -1..1. */
class PcmAudio(val samples: FloatArray, val sampleRate: Int) {
    val durationMs: Long get() = if (sampleRate == 0) 0 else samples.size * 1000L / sampleRate
}

/**
 * A pluggable speech synthesizer that turns one sentence into PCM.
 *
 * Implementations are used from a single background thread: [prepare] and [synthesize] are never
 * called concurrently and never on the main thread.
 */
interface TtsEngine {
    /** Human-readable description, e.g. the model name. */
    val label: String

    /** Loads models or connects to the platform service. Throws [TtsException] on failure. */
    suspend fun prepare()

    /**
     * Synthesizes [text] at [speed] (1.0 = normal). Must honour coroutine cancellation as far as
     * the underlying engine allows.
     */
    suspend fun synthesize(text: String, speed: Float): PcmAudio

    fun release()
}

class TtsException(message: String, cause: Throwable? = null) : Exception(message, cause)
