package com.tingshu.reader.tts

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume

/**
 * Fallback engine backed by the platform [TextToSpeech] service. Each sentence is rendered to a
 * temporary WAVE file with `synthesizeToFile`, so it goes through the same gapless AudioTrack
 * pipeline (with look-ahead) as the offline neural engine.
 */
class SystemTtsEngine(
    context: Context,
    private val enginePackage: String?,
    private val preferredLocale: Locale = Locale.SIMPLIFIED_CHINESE,
) : TtsEngine {

    private val appContext = context.applicationContext
    private val cacheDir = File(appContext.cacheDir, "system-tts").apply { mkdirs() }
    private var tts: TextToSpeech? = null
    private val pending = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
    private val counter = AtomicLong()

    override var label: String = "System TTS"
        private set

    override suspend fun prepare() {
        if (tts != null) return
        val created = withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { cont ->
                var instance: TextToSpeech? = null
                val listener = TextToSpeech.OnInitListener { status ->
                    if (cont.isActive) cont.resume(instance to status)
                }
                instance = if (enginePackage.isNullOrEmpty()) {
                    TextToSpeech(appContext, listener)
                } else {
                    TextToSpeech(appContext, listener, enginePackage)
                }
                cont.invokeOnCancellation { instance?.shutdown() }
            }
        }
        val (engine, status) = created
        if (engine == null || status != TextToSpeech.SUCCESS) {
            engine?.shutdown()
            throw TtsException("System text-to-speech failed to initialise (status $status)")
        }
        val availability = engine.isLanguageAvailable(preferredLocale)
        if (availability >= TextToSpeech.LANG_AVAILABLE) {
            engine.language = preferredLocale
        } else if (engine.isLanguageAvailable(Locale.CHINESE) >= TextToSpeech.LANG_AVAILABLE) {
            engine.language = Locale.CHINESE
        }
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String) = Unit

            override fun onDone(utteranceId: String) {
                pending.remove(utteranceId)?.complete(Unit)
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String) {
                pending.remove(utteranceId)?.completeExceptionally(TtsException("System TTS error"))
            }

            override fun onError(utteranceId: String, errorCode: Int) {
                pending.remove(utteranceId)
                    ?.completeExceptionally(TtsException("System TTS error $errorCode"))
            }

            override fun onStop(utteranceId: String, interrupted: Boolean) {
                pending.remove(utteranceId)?.completeExceptionally(TtsException("System TTS stopped"))
            }
        })
        label = engine.defaultEngine ?: label
        tts = engine
    }

    override suspend fun synthesize(text: String, speed: Float): PcmAudio {
        val engine = tts ?: throw TtsException("Engine not prepared")
        val id = "utt-${counter.incrementAndGet()}"
        val file = File(cacheDir, "$id.wav")
        val done = CompletableDeferred<Unit>()
        pending[id] = done
        try {
            engine.setSpeechRate(speed)
            val params = Bundle().apply { putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, id) }
            val result = engine.synthesizeToFile(text, params, file, id)
            if (result != TextToSpeech.SUCCESS) throw TtsException("synthesizeToFile failed ($result)")
            done.await()
            return withContext(Dispatchers.IO) {
                if (!file.exists() || file.length() <= 44) {
                    // Some engines produce no file for punctuation-only input.
                    PcmAudio(FloatArray(0), 22050)
                } else {
                    WavReader.read(file)
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            engine.stop()
            throw e
        } finally {
            pending.remove(id)
            file.delete()
        }
    }

    override fun release() {
        pending.values.forEach { it.cancel() }
        pending.clear()
        tts?.shutdown()
        tts = null
    }

    companion object {
        /** Installed TTS engines as (package, label) pairs. */
        fun installedEngines(context: Context): List<Pair<String, String>> {
            val probe = TextToSpeech(context.applicationContext, null)
            return try {
                probe.engines.map { it.name to it.label }
            } finally {
                probe.shutdown()
            }
        }
    }
}
