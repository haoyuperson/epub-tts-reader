package com.tingshu.reader.playback

import android.content.Context
import android.util.Log
import com.tingshu.reader.data.AppSettings
import com.tingshu.reader.data.EngineType
import com.tingshu.reader.tts.ModelCatalog
import com.tingshu.reader.tts.ModelManager
import com.tingshu.reader.tts.SherpaTtsEngine
import com.tingshu.reader.tts.SystemTtsEngine
import com.tingshu.reader.tts.TtsEngine

/**
 * Creates, caches and releases the engine selected in the settings, falling back to the system
 * engine when the offline model is missing or cannot be loaded.
 * All calls happen on the pipeline's synthesis thread.
 */
class EngineManager(private val context: Context, private val models: ModelManager) {

    data class Acquired(
        val engine: TtsEngine,
        val id: Int,
        val fallbackReason: FallbackReason?,
        val failure: String? = null,
    )

    enum class FallbackReason { MODEL_NOT_INSTALLED, MODEL_FAILED_TO_LOAD }

    /** Everything that determines which engine instance is needed. */
    private data class Config(
        val type: EngineType,
        val modelId: String,
        val speaker: Int,
        val installed: Boolean,
        val systemPackage: String?,
    )

    private var current: Acquired? = null
    private var currentConfig: Config? = null
    private var generation = 0

    suspend fun acquire(settings: AppSettings): Acquired {
        val model = ModelCatalog.byId(settings.modelId) ?: ModelCatalog.DEFAULT
        val config = Config(
            type = settings.engine,
            modelId = model.id,
            speaker = settings.speakerFor(model.id, model.defaultSpeaker),
            installed = models.isInstalled(model),
            systemPackage = settings.systemEnginePackage,
        )
        current?.let { if (config == currentConfig) return it }
        release()
        generation++

        val acquired = if (config.type == EngineType.SHERPA) {
            if (!config.installed) {
                Acquired(prepareSystem(config), generation, FallbackReason.MODEL_NOT_INSTALLED)
            } else {
                val sherpa = SherpaTtsEngine(model, models.installDir(model), config.speaker)
                try {
                    sherpa.prepare()
                    Acquired(sherpa, generation, null)
                } catch (e: Exception) {
                    Log.e(TAG, "Offline model failed to load, falling back to system TTS", e)
                    sherpa.release()
                    Acquired(prepareSystem(config), generation, FallbackReason.MODEL_FAILED_TO_LOAD, e.message)
                }
            }
        } else {
            Acquired(prepareSystem(config), generation, null)
        }
        current = acquired
        currentConfig = config
        return acquired
    }

    private suspend fun prepareSystem(config: Config): TtsEngine =
        SystemTtsEngine(context, config.systemPackage).also { it.prepare() }

    fun release() {
        current?.engine?.release()
        current = null
        currentConfig = null
    }

    private companion object {
        const val TAG = "EngineManager"
    }
}
