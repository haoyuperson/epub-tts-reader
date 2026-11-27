package com.tingshu.reader.tts

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.tingshu.reader.R
import com.tingshu.reader.appContainer
import kotlinx.coroutines.CancellationException
import java.io.IOException

/** Downloads and installs one model in the foreground (type `dataSync`). */
class ModelDownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    private val manager = context.appContainer.models
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private var notificationId = NOTIFICATION_ID_BASE

    override suspend fun doWork(): Result {
        val model = ModelCatalog.byId(inputData.getString(KEY_MODEL_ID).orEmpty())
            ?: return Result.failure(workDataOf(KEY_ERROR to "Unknown model"))
        val name = applicationContext.getString(model.nameRes)
        notificationId = NOTIFICATION_ID_BASE + ModelCatalog.all.indexOf(model)
        createChannel()
        try {
            setForeground(foregroundInfo(name, 0, model.downloadBytes, extracting = false))
        } catch (e: Exception) {
            // Starting a foreground service can be refused while in the background; continue anyway.
            Log.w(TAG, "Cannot run model download in the foreground", e)
        }
        return try {
            var lastPercent = -1
            manager.installer.install(model) { progress ->
                when (progress) {
                    is InstallProgress.Downloading -> {
                        val percent = (progress.bytes * 100 / progress.total.coerceAtLeast(1)).toInt()
                        if (percent != lastPercent) {
                            lastPercent = percent
                            setProgressAsync(progressData(progress.bytes))
                            notifications.notify(
                                notificationId,
                                notification(name, progress.bytes, progress.total, extracting = false),
                            )
                        }
                    }
                    is InstallProgress.Extracting -> {
                        val percent = (progress.fraction * 100).toInt()
                        if (percent != lastPercent) {
                            lastPercent = percent
                            setProgressAsync(
                                workDataOf(KEY_PHASE to PHASE_EXTRACTING, KEY_FRACTION to progress.fraction),
                            )
                            notifications.notify(notificationId, notification(name, percent.toLong(), 100, extracting = true))
                        }
                    }
                }
            }
            manager.onDiskChanged()
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Log.w(TAG, "Model download failed (attempt $runAttemptCount)", e)
            manager.onDiskChanged()
            if (runAttemptCount < MAX_RETRIES) {
                Result.retry()
            } else {
                Result.failure(workDataOf(KEY_ERROR to (e.message ?: e.javaClass.simpleName)))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Model install failed", e)
            manager.onDiskChanged()
            Result.failure(workDataOf(KEY_ERROR to (e.message ?: e.javaClass.simpleName)))
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        createChannel()
        return foregroundInfo(applicationContext.getString(R.string.model_download_title_generic), 0, 0, false)
    }

    private fun foregroundInfo(name: String, done: Long, total: Long, extracting: Boolean): ForegroundInfo {
        val notification = notification(name, done, total, extracting)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(notificationId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(notificationId, notification)
        }
    }

    private fun notification(name: String, done: Long, total: Long, extracting: Boolean) =
        NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(applicationContext.getString(R.string.model_download_title, name))
            .setContentText(
                applicationContext.getString(
                    if (extracting) R.string.model_extracting else R.string.model_downloading_short,
                ),
            )
            .setProgress(100, if (total > 0) (done * 100 / total).toInt() else 0, total <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .addAction(
                0,
                applicationContext.getString(R.string.model_pause),
                WorkManager.getInstance(applicationContext).createCancelPendingIntent(id),
            )
            .build()

    private fun createChannel() {
        if (notifications.getNotificationChannel(CHANNEL_ID) != null) return
        notifications.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                applicationContext.getString(R.string.notification_channel_downloads),
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
    }

    companion object {
        private const val TAG = "ModelDownload"
        private const val CHANNEL_ID = "model_downloads"
        private const val NOTIFICATION_ID_BASE = 2001
        private const val MAX_RETRIES = 3

        const val KEY_MODEL_ID = "model_id"
        const val KEY_PHASE = "phase"
        const val KEY_BYTES = "bytes"
        const val KEY_FRACTION = "fraction"
        const val KEY_ERROR = "error"
        const val PHASE_DOWNLOADING = "downloading"
        const val PHASE_EXTRACTING = "extracting"
    }
}
