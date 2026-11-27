package com.tingshu.reader.ui.settings

import android.app.Application
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tingshu.reader.R
import com.tingshu.reader.appContainer
import com.tingshu.reader.data.AppSettings
import com.tingshu.reader.data.EngineType
import com.tingshu.reader.tts.ModelCatalog
import com.tingshu.reader.tts.ModelState
import com.tingshu.reader.tts.SherpaTtsEngine
import com.tingshu.reader.tts.SystemTtsEngine
import com.tingshu.reader.tts.TtsEngine
import com.tingshu.reader.tts.TtsModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SettingsViewModel(app: Application) : AndroidViewModel(app) {
    private val container = app.appContainer
    private val models = container.models

    val settings: StateFlow<AppSettings?> = container.settings.settings
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val modelStates: StateFlow<Map<String, ModelState>> = combine(
        ModelCatalog.all.map { model -> models.observe(model) },
    ) { states -> ModelCatalog.all.map { it.id }.zip(states.toList()).toMap() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    private val _systemEngines = MutableStateFlow<List<Pair<String, String>>>(emptyList())
    val systemEngines: StateFlow<List<Pair<String, String>>> = _systemEngines.asStateFlow()

    private val _previewing = MutableStateFlow(false)
    val previewing: StateFlow<Boolean> = _previewing.asStateFlow()
    private var previewJob: Job? = null

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages = _messages.receiveAsFlow()

    init {
        viewModelScope.launch {
            _systemEngines.value = runCatching { SystemTtsEngine.installedEngines(app) }.getOrDefault(emptyList())
        }
    }

    fun setEngine(type: EngineType) = viewModelScope.launch { container.settings.setEngine(type) }

    fun selectModel(model: TtsModel) = viewModelScope.launch {
        container.settings.setModel(model.id)
        container.settings.setEngine(EngineType.SHERPA)
    }

    fun setSpeaker(model: TtsModel, speaker: Int) = viewModelScope.launch {
        container.settings.setSpeaker(model.id, speaker.coerceIn(0, model.numSpeakers - 1))
    }

    fun setSystemEngine(packageName: String?) = viewModelScope.launch { container.settings.setSystemEngine(packageName) }

    fun setSpeed(speed: Float) = viewModelScope.launch { container.settings.setSpeed(speed) }

    fun download(model: TtsModel) {
        val missing = models.missingSpaceBytes(model)
        if (missing > 0) {
            val context = getApplication<Application>()
            _messages.trySend(context.getString(R.string.model_no_space, formatBytes(missing)))
            return
        }
        models.download(model)
    }

    fun pause(model: TtsModel) = models.pause(model)

    fun delete(model: TtsModel) = models.delete(model)

    /** Speaks a sample sentence with the selected engine, model and voice. */
    fun preview() {
        if (previewJob?.isActive == true) return
        val current = settings.value ?: return
        val context = getApplication<Application>()
        previewJob = viewModelScope.launch {
            _previewing.value = true
            var engine: TtsEngine? = null
            try {
                withContext(Dispatchers.Default) {
                    val model = ModelCatalog.byId(current.modelId) ?: ModelCatalog.DEFAULT
                    val e = if (current.engine == EngineType.SHERPA && models.isInstalled(model)) {
                        SherpaTtsEngine(model, models.installDir(model), current.speakerFor(model.id, model.defaultSpeaker))
                    } else {
                        SystemTtsEngine(context, current.systemEnginePackage)
                    }
                    engine = e
                    e.prepare()
                    val audio = e.synthesize(context.getString(R.string.preview_text), current.speed)
                    playStatic(audio.samples, audio.sampleRate)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _messages.trySend(context.getString(R.string.preview_failed, e.message ?: e.javaClass.simpleName))
            } finally {
                withContext(NonCancellable + Dispatchers.Default) { engine?.release() }
                _previewing.value = false
            }
        }
    }

    private suspend fun playStatic(samples: FloatArray, rate: Int) {
        if (samples.isEmpty()) return
        val track = AudioTrack.Builder()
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
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(samples.size * 4)
            .build()
        try {
            track.write(samples, 0, samples.size, AudioTrack.WRITE_BLOCKING)
            track.play()
            delay(samples.size * 1000L / rate + 200)
        } finally {
            track.stop()
            track.release()
        }
    }

    override fun onCleared() {
        previewJob?.cancel()
    }
}

fun formatBytes(bytes: Long): String = when {
    bytes >= 1_000_000_000 -> String.format(java.util.Locale.ROOT, "%.1f GB", bytes / 1e9)
    bytes >= 1_000_000 -> String.format(java.util.Locale.ROOT, "%.0f MB", bytes / 1e6)
    else -> String.format(java.util.Locale.ROOT, "%.0f KB", bytes / 1e3)
}
