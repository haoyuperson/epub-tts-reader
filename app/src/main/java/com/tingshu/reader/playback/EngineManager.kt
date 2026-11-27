package com.tingshu.reader.playback

import android.content.Context
import com.tingshu.reader.data.AppSettings
import com.tingshu.reader.tts.SystemTtsEngine
import com.tingshu.reader.tts.TtsEngine

/**
 * Creates, caches and releases the engine selected in the settings.
 * All calls happen on the pipeline's synthesis thread.
 */
class EngineManager(private val context: Context) {

    /** What the settings asked for, and what is actually used (may be a fallback). */
    data class Acquired(
        val engine: TtsEngine,
        val id: Int,
        val fallbackReason: FallbackReason?,
        val failure: String? = null,
    )

    enum class FallbackReason { MODEL_NOT_INSTALLED, MODEL_FAILED_TO_LOAD }

    private data class Config(val kind: String, val key: String)

    private var current: TtsEngine? = null
    private var currentConfig: Config? = null
    private var generation = 0
    private var lastFallback: FallbackReason? = null

    suspend fun acquire(settings: AppSettings): Acquired {
        val config = Config("system", settings.systemEnginePackage.orEmpty())
        current?.let { engine ->
            if (config == currentConfig) return Acquired(engine, generation, lastFallback)
        }
        release()
        val engine = SystemTtsEngine(context, settings.systemEnginePackage)
        engine.prepare()
        current = engine
        currentConfig = config
        lastFallback = null
        generation++
        return Acquired(engine, generation, null)
    }

    fun release() {
        current?.release()
        current = null
        currentConfig = null
    }
}
