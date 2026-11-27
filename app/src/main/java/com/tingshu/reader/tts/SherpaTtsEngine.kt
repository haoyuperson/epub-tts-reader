package com.tingshu.reader.tts

import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsMatchaModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File

/** Offline neural TTS through sherpa-onnx with a downloaded [model] installed in [installDir]. */
class SherpaTtsEngine(
    private val model: TtsModel,
    private val installDir: File,
    private val speakerId: Int,
    private val numThreads: Int = defaultThreads(),
) : TtsEngine {

    private var tts: OfflineTts? = null

    override val label: String get() = model.id

    override suspend fun prepare() {
        if (tts != null) return
        // sherpa-onnx aborts the process on some invalid configurations, so check files first.
        val missing = model.requiredPaths.filterNot { File(installDir, it).exists() }
        if (missing.isNotEmpty()) throw TtsException("Model files missing: $missing")
        val config = buildConfig(model, installDir, numThreads)
        val created = try {
            OfflineTts(config = config)
        } catch (e: Throwable) {
            throw TtsException("Failed to load ${model.id}: ${e.message}", e)
        }
        if (created.sampleRate() <= 0) {
            created.release()
            throw TtsException("Model ${model.id} reported an invalid sample rate")
        }
        tts = created
    }

    override suspend fun synthesize(text: String, speed: Float): PcmAudio {
        val engine = tts ?: throw TtsException("Engine not prepared")
        currentCoroutineContext().ensureActive()
        if (text.none { it.isLetterOrDigit() }) return PcmAudio(FloatArray(0), engine.sampleRate())
        val job = currentCoroutineContext()[Job]
        val sid = speakerId.coerceIn(0, (engine.numSpeakers() - 1).coerceAtLeast(0))
        // The callback lets us abort a long synthesis when the sentence is no longer needed.
        val audio = engine.generateWithCallback(text, sid, speed, AbortCallback(job))
        currentCoroutineContext().ensureActive()
        return PcmAudio(audio.samples, audio.sampleRate)
    }

    override fun release() {
        tts?.release()
        tts = null
    }

    /**
     * Must be a real class: the sherpa-onnx JNI looks up `invoke([F)Ljava/lang/Integer;` on the
     * callback object, which a compiled Kotlin lambda (invokedynamic / synthetic class) does not
     * have, and the failed lookup aborts the process.
     */
    private class AbortCallback(private val job: Job?) : (FloatArray) -> Int {
        override fun invoke(samples: FloatArray): Int = if (job?.isActive == false) 0 else 1
    }

    companion object {
        fun defaultThreads(): Int = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)

        fun buildConfig(model: TtsModel, installDir: File, numThreads: Int): OfflineTtsConfig {
            val base = File(installDir, model.archiveDir)
            fun path(relative: String) = File(base, relative).absolutePath
            val modelConfig = OfflineTtsModelConfig().apply {
                this.numThreads = numThreads
                debug = false
                provider = "cpu"
            }
            when (model.architecture) {
                ModelArchitecture.KOKORO -> modelConfig.kokoro = OfflineTtsKokoroModelConfig().apply {
                    this.model = path(model.modelFile)
                    voices = path(requireNotNull(model.voicesFile))
                    tokens = path(model.tokensFile)
                    dataDir = model.espeakDataDir?.let(::path).orEmpty()
                    lexicon = model.lexicons.joinToString(",") { path(it) }
                    dictDir = model.dictDir?.let(::path).orEmpty()
                }
                ModelArchitecture.MATCHA -> modelConfig.matcha = OfflineTtsMatchaModelConfig().apply {
                    acousticModel = path(model.modelFile)
                    vocoder = File(installDir, requireNotNull(model.vocoderFile)).absolutePath
                    tokens = path(model.tokensFile)
                    lexicon = model.lexicons.joinToString(",") { path(it) }
                    dataDir = model.espeakDataDir?.let(::path).orEmpty()
                    dictDir = model.dictDir?.let(::path).orEmpty()
                }
                ModelArchitecture.VITS -> modelConfig.vits = OfflineTtsVitsModelConfig().apply {
                    this.model = path(model.modelFile)
                    tokens = path(model.tokensFile)
                    lexicon = model.lexicons.joinToString(",") { path(it) }
                    dataDir = model.espeakDataDir?.let(::path).orEmpty()
                    dictDir = model.dictDir?.let(::path).orEmpty()
                }
            }
            return OfflineTtsConfig().apply {
                this.model = modelConfig
                ruleFsts = model.ruleFsts.joinToString(",") { path(it) }
                maxNumSentences = 1
            }
        }
    }
}
