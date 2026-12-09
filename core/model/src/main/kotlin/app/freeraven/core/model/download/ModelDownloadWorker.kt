package app.freeraven.core.model.download

import app.freeraven.core.data.log.AppLog
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import app.freeraven.core.data.db.ModelDao
import app.freeraven.core.data.db.ModelStatus
import app.freeraven.core.model.ModelStorage
import app.freeraven.core.model.catalog.CatalogModel
import app.freeraven.core.model.catalog.ModelCatalog
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Works through the download queue one model at a time.
 *
 * The queue is the `models` table: rows in QUEUED state, oldest first. The
 * worker keeps going until none are left. Process death or the system's
 * foreground-service time limit only interrupts it: interrupted rows go back
 * to QUEUED and the partial files resume on the next run.
 */
@HiltWorker
class ModelDownloadWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val dao: ModelDao,
    private val catalog: ModelCatalog,
    private val storage: ModelStorage,
    private val downloader: FileDownloader,
    private val control: DownloadControl,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        dao.requeueInterrupted()
        while (true) {
            val row = dao.nextQueued() ?: return Result.success()
            val model = catalog.byId(row.id)
            if (model == null) {
                dao.setStatus(row.id, ModelStatus.FAILED, "No longer in the catalog")
                continue
            }
            runCatching { setForeground(foregroundInfo(model.name, 0)) }

            val outcome = downloadModel(model)
            when (outcome) {
                Outcome.Done -> Unit
                Outcome.Retry -> return Result.retry()
                Outcome.Stopped -> return Result.success()
            }
        }
    }

    private enum class Outcome { Done, Retry, Stopped }

    private suspend fun downloadModel(model: CatalogModel): Outcome {
        val dir = storage.dirFor(model.id).apply { mkdirs() }
        val remaining = model.sizeBytes - storage.bytesOnDisk(model.id)
        if (remaining + ModelStorage.SPACE_MARGIN_BYTES > storage.freeBytes()) {
            dao.setStatus(model.id, ModelStatus.FAILED, "Not enough storage: needs ${gb(remaining)} plus 1 GB free")
            return Outcome.Done
        }
        control.begin(model.id)
        dao.setStatus(model.id, ModelStatus.DOWNLOADING, null)
        AppLog.i("Download", "Downloading ${model.id} (${model.sizeBytes / 1_048_576} MB)")
        try {
            var finishedBytes = 0L
            for (file in model.files) {
                val target = File(dir, file.name)
                downloader.download(file.url, target, file.sizeBytes, file.sha256) { onDisk ->
                    if (control.isCancelled(model.id)) throw CancellationException("cancelled by user")
                    val total = finishedBytes + onDisk
                    dao.setProgress(model.id, ModelStatus.DOWNLOADING, total)
                    runCatching { setForeground(foregroundInfo(model.name, (total * 100 / model.sizeBytes).toInt())) }
                }
                finishedBytes += file.sizeBytes
            }
            val row = dao.get(model.id) ?: return Outcome.Done
            // The user may have cancelled while the file was being checked.
            if (control.isCancelled(model.id)) throw CancellationException("cancelled by user")
            AppLog.i("Download", "${model.id} installed and checked")
            dao.upsert(row.copy(status = ModelStatus.INSTALLED, downloadedBytes = model.sizeBytes,
                localPath = dir.absolutePath, installedAt = System.currentTimeMillis(), error = null))
            return Outcome.Done
        } catch (e: CancellationException) {
            if (control.isCancelled(model.id)) {
                // User cancel: drop the partial files. Reset the row again in case a
                // progress write raced with the repository's reset.
                storage.delete(model.id)
                if (dao.get(model.id) != null) dao.setProgress(model.id, ModelStatus.NOT_INSTALLED, 0)
                return Outcome.Done
            }
            // Stopped by the system (constraints lost, time limit): resume later. The coroutine
            // is already cancelled, so the write must not be cancellable.
            withContext(NonCancellable) { dao.setStatus(model.id, ModelStatus.QUEUED, null) }
            throw e
        } catch (e: DownloadException) {
            if (e.retryable && runAttemptCount < MAX_RETRIES) {
                dao.setStatus(model.id, ModelStatus.QUEUED, e.message)
                return Outcome.Retry
            }
            AppLog.e("Download", "${model.id} failed: ${e.message}")
            dao.setStatus(model.id, ModelStatus.FAILED, e.message)
            return Outcome.Done
        } catch (e: java.io.IOException) {
            // Network dropped mid-file: keep the partial and retry with backoff.
            dao.setStatus(model.id, ModelStatus.QUEUED, "Connection lost, will resume")
            return if (runAttemptCount < MAX_RETRIES) Outcome.Retry else {
                AppLog.e("Download", "${model.id}: connection lost, giving up: ${e.message}")
                dao.setStatus(model.id, ModelStatus.FAILED, "Connection lost: ${e.message}")
                Outcome.Done
            }
        } finally {
            control.end(model.id)
        }
    }

    private fun foregroundInfo(name: String, percent: Int): ForegroundInfo {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Model downloads", NotificationManager.IMPORTANCE_LOW))
        val n = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Downloading $name")
            .setContentText("$percent%")
            .setProgress(100, percent, false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        return ForegroundInfo(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    private fun gb(bytes: Long) = "%.1f GB".format(bytes / 1e9)

    companion object {
        const val UNIQUE_NAME = "model-downloads"
        private const val CHANNEL = "downloads"
        private const val NOTIFICATION_ID = 4101
        private const val MAX_RETRIES = 5
    }
}
