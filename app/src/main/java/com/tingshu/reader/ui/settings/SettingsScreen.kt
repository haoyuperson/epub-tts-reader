package com.tingshu.reader.ui.settings

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.tingshu.reader.BuildConfig
import com.tingshu.reader.R
import com.tingshu.reader.data.AppSettings
import com.tingshu.reader.data.EngineType
import com.tingshu.reader.tts.ModelArchitecture
import com.tingshu.reader.tts.ModelCatalog
import com.tingshu.reader.tts.ModelState
import com.tingshu.reader.tts.TtsModel
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: () -> Unit, viewModel: SettingsViewModel = viewModel()) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val states by viewModel.modelStates.collectAsStateWithLifecycle()
    val systemEngines by viewModel.systemEngines.collectAsStateWithLifecycle()
    val previewing by viewModel.previewing.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var pendingDelete by remember { mutableStateOf<TtsModel?>(null) }
    val context = LocalContext.current

    LaunchedEffect(viewModel) { viewModel.messages.collect { snackbar.showSnackbar(it) } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        val current = settings
        if (current == null) {
            CircularProgressIndicator(Modifier.padding(padding).padding(24.dp))
            return@Scaffold
        }
        val selectedModel = ModelCatalog.byId(current.modelId) ?: ModelCatalog.DEFAULT
        val selectedState = states[selectedModel.id] ?: ModelState.NotInstalled
        val offline = current.engine == EngineType.SHERPA
        val usingOfflineModel = offline && selectedState is ModelState.Installed
        LazyColumn(
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            item {
                ActiveVoiceCard(
                    usingOfflineModel = usingOfflineModel,
                    offlineChosen = offline,
                    modelName = stringResource(selectedModel.nameRes),
                    modelState = selectedState,
                    downloadBytes = selectedModel.downloadBytes,
                    onDownload = { viewModel.download(selectedModel) },
                )
            }

            item { SectionTitle(stringResource(R.string.settings_engine)) }
            item {
                Column {
                    RadioRow(
                        selected = current.engine == EngineType.SHERPA,
                        title = stringResource(R.string.engine_sherpa),
                        subtitle = stringResource(R.string.engine_sherpa_description),
                        onClick = { viewModel.setEngine(EngineType.SHERPA) },
                    )
                    RadioRow(
                        selected = current.engine == EngineType.SYSTEM,
                        title = stringResource(R.string.engine_system),
                        subtitle = stringResource(R.string.engine_system_description),
                        onClick = { viewModel.setEngine(EngineType.SYSTEM) },
                    )
                }
            }

            if (offline) item { SectionTitle(stringResource(R.string.settings_models)) }
            if (offline) ModelCatalog.all.forEach { model ->
                item(key = model.id) {
                    ModelCard(
                        model = model,
                        state = states[model.id] ?: ModelState.NotInstalled,
                        selected = model.id == selectedModel.id,
                        isDefault = model == ModelCatalog.DEFAULT,
                        onSelect = { viewModel.selectModel(model) },
                        onDownload = { viewModel.download(model) },
                        onPause = { viewModel.pause(model) },
                        onDelete = { pendingDelete = model },
                    )
                }
            }

            if (usingOfflineModel && selectedModel.numSpeakers > 1) {
                item { SectionTitle(stringResource(R.string.settings_voice)) }
                item {
                    SpeakerPicker(
                        model = selectedModel,
                        speaker = current.speakerFor(selectedModel.id, selectedModel.defaultSpeaker),
                        onChange = { viewModel.setSpeaker(selectedModel, it) },
                    )
                }
            }

            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FilledTonalButton(onClick = viewModel::preview, enabled = !previewing) {
                        Text(
                            if (usingOfflineModel) {
                                stringResource(R.string.preview_voice_named, stringResource(selectedModel.nameRes))
                            } else {
                                stringResource(R.string.preview_voice_system)
                            },
                        )
                    }
                    if (previewing) {
                        Spacer(Modifier.width(12.dp))
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    }
                }
            }

            // Only relevant when the system voice is in use (chosen, or standing in for a missing model).
            if (!usingOfflineModel) item { SectionTitle(stringResource(R.string.settings_system_engine)) }
            if (!usingOfflineModel) item {
                Column {
                    RadioRow(
                        selected = current.systemEnginePackage == null,
                        title = stringResource(R.string.system_engine_default),
                        subtitle = null,
                        onClick = { viewModel.setSystemEngine(null) },
                    )
                    systemEngines.forEach { (pkg, label) ->
                        RadioRow(
                            selected = current.systemEnginePackage == pkg,
                            title = label,
                            subtitle = pkg,
                            onClick = { viewModel.setSystemEngine(pkg) },
                        )
                    }
                    TextButton(onClick = {
                        try {
                            context.startActivity(
                                Intent("com.android.settings.TTS_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                        } catch (_: ActivityNotFoundException) {
                        }
                    }) { Text(stringResource(R.string.system_tts_settings)) }
                }
            }

            item { SectionTitle(stringResource(R.string.settings_default_speed)) }
            item { SpeedSetting(current.speed, viewModel::setSpeed) }

            item { HorizontalDivider() }
            item {
                Text(
                    stringResource(R.string.about_text, BuildConfig.VERSION_NAME),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    pendingDelete?.let { model ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(stringResource(R.string.model_delete_title)) },
            text = { Text(stringResource(R.string.model_delete_message, stringResource(model.nameRes))) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.delete(model)
                    pendingDelete = null
                }) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/** Says plainly which voice will actually read, and offers the download when a model is missing. */
@Composable
private fun ActiveVoiceCard(
    usingOfflineModel: Boolean,
    offlineChosen: Boolean,
    modelName: String,
    modelState: ModelState,
    downloadBytes: Long,
    onDownload: () -> Unit,
) {
    val warn = offlineChosen && !usingOfflineModel
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (warn) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.secondaryContainer,
        ),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.active_voice_title), style = MaterialTheme.typography.labelMedium)
            Text(
                if (usingOfflineModel) modelName else stringResource(R.string.engine_system),
                style = MaterialTheme.typography.titleMedium,
            )
            if (warn) {
                val busy = modelState is ModelState.Queued || modelState is ModelState.Downloading ||
                    modelState is ModelState.Extracting
                Text(
                    stringResource(
                        if (busy) R.string.active_voice_downloading else R.string.active_voice_model_missing,
                        modelName,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
                if (!busy) {
                    FilledTonalButton(onClick = onDownload) {
                        Text(stringResource(R.string.active_voice_download, formatBytes(downloadBytes)))
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 8.dp),
    )
}

@Composable
private fun RadioRow(selected: Boolean, title: String, subtitle: String?, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 6.dp),
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(12.dp))
        Column {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ModelCard(
    model: TtsModel,
    state: ModelState,
    selected: Boolean,
    isDefault: Boolean,
    onSelect: () -> Unit,
    onDownload: () -> Unit,
    onPause: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = selected, onClick = onSelect)
                Column(Modifier.weight(1f)) {
                    Text(stringResource(model.nameRes), style = MaterialTheme.typography.titleMedium)
                    if (isDefault) {
                        Text(
                            stringResource(R.string.model_recommended),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
            Text(stringResource(model.descriptionRes), style = MaterialTheme.typography.bodySmall)
            when (state) {
                ModelState.NotInstalled -> {
                    Text(stringResource(R.string.model_download_size, formatBytes(model.downloadBytes)), style = MaterialTheme.typography.labelMedium)
                    FilledTonalButton(onClick = onDownload) { Text(stringResource(R.string.model_download)) }
                }
                is ModelState.Queued -> {
                    Text(stringResource(R.string.model_queued), style = MaterialTheme.typography.labelMedium)
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    OutlinedButton(onClick = onPause) { Text(stringResource(R.string.model_pause)) }
                }
                is ModelState.Downloading -> {
                    val fraction = state.downloadedBytes.toFloat() / state.totalBytes.coerceAtLeast(1)
                    Text(
                        stringResource(
                            R.string.model_downloading,
                            formatBytes(state.downloadedBytes),
                            formatBytes(state.totalBytes),
                            (fraction * 100).roundToInt(),
                        ),
                        style = MaterialTheme.typography.labelMedium,
                    )
                    LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                    OutlinedButton(onClick = onPause) { Text(stringResource(R.string.model_pause)) }
                }
                is ModelState.Paused -> {
                    Text(
                        stringResource(R.string.model_paused, formatBytes(state.downloadedBytes), formatBytes(state.totalBytes)),
                        style = MaterialTheme.typography.labelMedium,
                    )
                    LinearProgressIndicator(
                        progress = { state.downloadedBytes.toFloat() / state.totalBytes.coerceAtLeast(1) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = onDownload) { Text(stringResource(R.string.model_resume)) }
                        OutlinedButton(onClick = onDelete) { Text(stringResource(R.string.delete)) }
                    }
                }
                is ModelState.Extracting -> {
                    Text(
                        stringResource(R.string.model_extracting_percent, (state.fraction * 100).roundToInt()),
                        style = MaterialTheme.typography.labelMedium,
                    )
                    LinearProgressIndicator(progress = { state.fraction }, modifier = Modifier.fillMaxWidth())
                }
                is ModelState.Installed -> {
                    Text(stringResource(R.string.model_installed, formatBytes(state.sizeBytes)), style = MaterialTheme.typography.labelMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!selected) FilledTonalButton(onClick = onSelect) { Text(stringResource(R.string.model_use)) }
                        OutlinedButton(onClick = onDelete) { Text(stringResource(R.string.delete)) }
                    }
                }
                is ModelState.Failed -> {
                    Text(
                        stringResource(R.string.model_failed, state.message),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = onDownload) { Text(stringResource(R.string.model_retry)) }
                        if (state.downloadedBytes > 0) {
                            OutlinedButton(onClick = onDelete) { Text(stringResource(R.string.delete)) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SpeakerPicker(model: TtsModel, speaker: Int, onChange: (Int) -> Unit) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { onChange(speaker - 1) }, enabled = speaker > 0) {
                Icon(Icons.Default.Remove, stringResource(R.string.voice_previous))
            }
            Text(
                stringResource(R.string.voice_number, speaker),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 8.dp),
            )
            IconButton(onClick = { onChange(speaker + 1) }, enabled = speaker < model.numSpeakers - 1) {
                Icon(Icons.Default.Add, stringResource(R.string.voice_next))
            }
        }
        if (model.architecture == ModelArchitecture.KOKORO) {
            Text(
                stringResource(R.string.voice_kokoro_hint, model.firstChineseSpeaker, model.numSpeakers - 1),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SpeedSetting(speed: Float, onChange: (Float) -> Unit) {
    val state = remember {
        SliderState(
            speed,
            ((AppSettings.MAX_SPEED - AppSettings.MIN_SPEED) * 10).roundToInt() - 1,
            AppSettings.MIN_SPEED..AppSettings.MAX_SPEED,
        )
    }
    LaunchedEffect(speed) { if ((state.value - speed) > 0.01f || (speed - state.value) > 0.01f) state.value = speed }
    Column {
        Text(stringResource(R.string.speed_value, String.format(Locale.ROOT, "%.1f", state.value)))
        Slider(
            state = state,
            onValueChange = { state.value = it },
            onValueChangeFinished = { onChange((state.value * 10).roundToInt() / 10f) },
        )
    }
}
