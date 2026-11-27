package com.tingshu.reader.tts

import android.content.Context
import android.os.StatFs
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Install state of one catalog model, as shown in the settings. */
sealed interface ModelState {
    data object NotInstalled : ModelState
    data class Paused(val downloadedBytes: Long, val totalBytes: Long) : ModelState
    data class Queued(val downloadedBytes: Long, val totalBytes: Long) : ModelState
    data class Downloading(val downloadedBytes: Long, val totalBytes: Long) : ModelState
    data class Extracting(val fraction: Float) : ModelState
    data class Installed(val sizeBytes: Long) : ModelState
    data class Failed(val message: String, val downloadedBytes: Long, val totalBytes: Long) : ModelState
}

/**
 * Model downloads run as unique WorkManager jobs (one per model) in a foreground worker, so they
 * survive leaving the app; cancelling keeps partial files, and starting again resumes them.
 */
class ModelManager(private val context: Context) {

    val modelsRoot = File(context.filesDir, "models")
    val installer = ModelInstaller(modelsRoot)
    private val workManager by lazy { WorkManager.getInstance(context) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Bumped whenever files change on disk outside of a running worker (delete, install end). */
    private val diskVersion = MutableStateFlow(0)

    /** Ids of fully installed models. */
    val installedIds: StateFlow<Set<String>> = diskVersion
        .map { ModelCatalog.all.filter { installer.isInstalled(it) }.map { it.id }.toSet() }
        .stateIn(scope, SharingStarted.Eagerly, emptySet())

    fun isInstalled(model: TtsModel): Boolean = installer.isInstalled(model)

    fun installDir(model: TtsModel): File = installer.installDir(model)

    fun observe(model: TtsModel): Flow<ModelState> =
        combine(workManager.getWorkInfosForUniqueWorkFlow(workName(model.id)), diskVersion) { infos, _ ->
            val info = infos.firstOrNull()
            withContext(Dispatchers.IO) { stateFor(model, info) }
        }

    private fun stateFor(model: TtsModel, info: WorkInfo?): ModelState {
        val total = model.downloadBytes
        when (info?.state) {
            WorkInfo.State.RUNNING -> {
                val phase = info.progress.getString(ModelDownloadWorker.KEY_PHASE)
                return if (phase == ModelDownloadWorker.PHASE_EXTRACTING) {
                    ModelState.Extracting(info.progress.getFloat(ModelDownloadWorker.KEY_FRACTION, 0f))
                } else {
                    ModelState.Downloading(
                        info.progress.getLong(ModelDownloadWorker.KEY_BYTES, installer.downloadedBytes(model)),
                        total,
                    )
                }
            }
            WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED ->
                return ModelState.Queued(installer.downloadedBytes(model), total)
            WorkInfo.State.FAILED -> if (!installer.isInstalled(model)) {
                return ModelState.Failed(
                    info.outputData.getString(ModelDownloadWorker.KEY_ERROR).orEmpty(),
                    installer.downloadedBytes(model),
                    total,
                )
            }
            else -> Unit
        }
        if (installer.isInstalled(model)) return ModelState.Installed(installer.installedSizeBytes(model))
        val partial = installer.downloadedBytes(model)
        return if (partial > 0) ModelState.Paused(partial, total) else ModelState.NotInstalled
    }

    /** Free space check before starting; returns the missing byte count, or 0 if there is enough. */
    fun missingSpaceBytes(model: TtsModel): Long {
        modelsRoot.mkdirs()
        val free = StatFs(modelsRoot.path).availableBytes
        return (installer.requiredFreeBytes(model) - free).coerceAtLeast(0)
    }

    fun download(model: TtsModel) {
        val request = OneTimeWorkRequestBuilder<ModelDownloadWorker>()
            .setInputData(workDataOf(ModelDownloadWorker.KEY_MODEL_ID to model.id))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .addTag(TAG)
            .build()
        workManager.enqueueUniqueWork(workName(model.id), ExistingWorkPolicy.KEEP, request)
    }

    /** Stops a running download; partial data is kept for resuming. */
    fun pause(model: TtsModel) {
        workManager.cancelUniqueWork(workName(model.id))
    }

    fun delete(model: TtsModel) {
        workManager.cancelUniqueWork(workName(model.id))
        scope.launch {
            // Give a cancelled worker a moment to close its files.
            kotlinx.coroutines.delay(300)
            installer.delete(model)
            workManager.pruneWork()
            diskVersion.update { it + 1 }
        }
    }

    /** Called by the worker when it finished (successfully or not). */
    internal fun onDiskChanged() = diskVersion.update { it + 1 }

    companion object {
        const val TAG = "model-download"
        fun workName(modelId: String) = "model-download-$modelId"
    }
}

internal fun progressData(bytes: Long): Data = workDataOf(
    ModelDownloadWorker.KEY_PHASE to ModelDownloadWorker.PHASE_DOWNLOADING,
    ModelDownloadWorker.KEY_BYTES to bytes,
)
