package app.freeraven.gallery

import app.freeraven.core.data.log.AppLog
import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.PowerManager
import android.provider.MediaStore
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.freeraven.core.data.db.PhotoDao
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.time.Duration
import javax.inject.Inject
import javax.inject.Singleton

/** Photo search switches (Settings → Phone access). Off until the user turns it on. */
@Singleton
class GalleryPrefs @Inject constructor(private val store: DataStore<Preferences>) {
    val enabled: Flow<Boolean> = store.data.map { it[ENABLED] ?: false }
    suspend fun setEnabled(v: Boolean) = store.edit { it[ENABLED] = v }

    /** The big first index runs only while charging (new photos are always indexed soon after). */
    val chargingOnly: Flow<Boolean> = store.data.map { it[CHARGING_ONLY] ?: true }
    suspend fun setChargingOnly(v: Boolean) = store.edit { it[CHARGING_ONLY] = v }

    /** "12:40 · 1,234 indexed" etc., shown in Settings → Phone access. */
    val lastRun: Flow<String?> = store.data.map { it[LAST_RUN] }
    suspend fun setLastRun(text: String) = store.edit {
        it[LAST_RUN] = java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(java.util.Date()) + " \u00b7 " + text
    }

    private companion object {
        val LAST_RUN = androidx.datastore.preferences.core.stringPreferencesKey("gallery_last_run")
        val ENABLED = booleanPreferencesKey("gallery_enabled")
        val CHARGING_ONLY = booleanPreferencesKey("gallery_charging_only")
    }
}

/** Has the user let FreeRaven see photos (all, or the ones they picked on Android 14+)? */
fun Context.canReadPhotos(): Boolean =
    listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        .any { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }

@Singleton
class GalleryScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
    private val prefs: GalleryPrefs,
) {
    private val work get() = WorkManager.getInstance(context)

    /** Turns photo search on: overnight full index, plus indexing new photos as they arrive. */
    suspend fun start() {
        val charging = prefs.chargingOnly.first()
        val constraints = Constraints.Builder()
            .setRequiresBatteryNotLow(true)
            .setRequiresCharging(charging)
            .build()
        work.enqueueUniquePeriodicWork(FULL, ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<GalleryIndexWorker>(Duration.ofHours(12))
                .setConstraints(constraints)
                // Android stops background runs after ~10 minutes; come back soon, not hours later.
                .setBackoffCriteria(BackoffPolicy.LINEAR, Duration.ofMinutes(1))
                .setInputData(workDataOf(MODE to MODE_FULL))
                .build())
        watchNewPhotos()
    }

    /**
     * Runs when MediaStore changes (a new photo or screenshot), a minute later, for just the new ones.
     * KEEP by default, so a trigger that already fired (photo taken, run pending) is never cancelled;
     * the worker re-arms with REPLACE once it has finished.
     */
    fun watchNewPhotos(policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP) {
        work.enqueueUniqueWork(NEW, policy,
            OneTimeWorkRequestBuilder<GalleryIndexWorker>()
                .setConstraints(Constraints.Builder()
                    .addContentUriTrigger(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true)
                    .setTriggerContentUpdateDelay(Duration.ofSeconds(60))
                    .setTriggerContentMaxDelay(Duration.ofMinutes(5))
                    .build())
                .setInputData(workDataOf(MODE to MODE_NEW))
                .build())
    }

    /** "Index now": runs at once with a progress notification, charging or not. */
    fun indexNow() {
        AppLog.i("Photos", "Index now requested")
        work.enqueueUniqueWork(NOW, ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<GalleryIndexWorker>()
                // Expedited work may only have network/storage constraints (anything else throws in build()).
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .setInputData(workDataOf(MODE to MODE_NOW))
                .build())
    }

    fun pause() = work.cancelUniqueWork(NOW)

    fun stop() {
        work.cancelUniqueWork(FULL)
        work.cancelUniqueWork(NEW)
        work.cancelUniqueWork(NOW)
    }

    /** True while any indexing run is working. */
    val running: Flow<Boolean> = work.getWorkInfosForUniqueWorkFlow(NOW).map { list -> list.any { it.state == WorkInfo.State.RUNNING } }

    /** State of the last "Index now" job, e.g. "waiting to start", "running", "failed". */
    val nowState: Flow<String?> = work.getWorkInfosForUniqueWorkFlow(NOW).map { list ->
        when (list.lastOrNull()?.state) {
            WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> "waiting for Android to start it"
            WorkInfo.State.RUNNING -> "running"
            WorkInfo.State.FAILED -> "failed (see Settings → Logs)"
            WorkInfo.State.CANCELLED -> "paused"
            else -> null
        }
    }

    companion object {
        const val FULL = "gallery-full"
        const val NEW = "gallery-new"
        const val NOW = "gallery-now"
        const val MODE = "mode"
        const val MODE_FULL = "full"
        const val MODE_NEW = "new"
        const val MODE_NOW = "now"
    }
}

@HiltWorker
class GalleryIndexWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val scanner: GalleryScanner,
    private val indexer: PhotoIndexer,
    private val dao: PhotoDao,
    private val encoders: PhotoEncoderFactory,
    private val prefs: GalleryPrefs,
    private val scheduler: GalleryScheduler,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.Default) {
        val mode = inputData.getString(GalleryScheduler.MODE) ?: GalleryScheduler.MODE_FULL
        AppLog.i("Photos", "Index job started ($mode)")
        try {
            if (!prefs.enabled.first()) return@withContext skip("photo search is off")
            if (!applicationContext.canReadPhotos()) return@withContext skip("FreeRaven is not allowed to see photos")
            val encoder = encoders.open() ?: return@withContext skip("the photo search model could not be opened (see the Photos lines above)")
            encoder.use { run(it, mode) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            AppLog.e("Photos", "Index job failed: ${AppLog.reason(e)}", e)
            prefs.setLastRun("failed: ${AppLog.reason(e)}")
            Result.failure()
        } finally {
            // Content triggers fire once; watch for the next new photo again.
            // APPEND_OR_REPLACE queues the next watcher after this run instead of cancelling it.
            if (mode == GalleryScheduler.MODE_NEW && prefs.enabled.first()) scheduler.watchNewPhotos(ExistingWorkPolicy.APPEND_OR_REPLACE)
        }
    }

    private suspend fun run(encoder: PhotoEncoder, mode: String): Result {
        val plan = IndexPlanner.plan(scanner.scan(), dao.stamps(), encoder.modelId)
        plan.toDelete.chunked(500).forEach { dao.delete(it) }
        // New-photo runs do the newest few only; the overnight run does the rest.
        val todo = if (mode == GalleryScheduler.MODE_NEW) plan.toIndex.take(NEW_PHOTO_LIMIT) else plan.toIndex
        AppLog.i("Photos", "Index run ($mode): ${todo.size} to index, ${plan.toDelete.size} removed")
        if (todo.isEmpty()) {
            prefs.setLastRun("nothing new to index")
            return Result.success()
        }
        if (mode == GalleryScheduler.MODE_NOW) runCatching { setForeground(foregroundInfo(0, todo.size)) }
        val power = applicationContext.getSystemService(PowerManager::class.java)
        var done = 0
        var failed = 0
        var errorsLogged = 0
        val t0 = System.currentTimeMillis()
        for (batch in todo.chunked(BATCH)) {
            if (isStopped) return Result.retry()
            // Hot phone: stop and come back later rather than slow everything down.
            if (power.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE) { AppLog.w("Photos", "Paused: the phone is hot"); return Result.retry() }
            val r = indexer.index(batch, encoder)
            done += batch.size
            failed += r.failed
            if (r.firstError != null && errorsLogged < 3) { errorsLogged++; AppLog.w("Photos", "Could not index ${r.firstError}") }
            if (done % 200 < BATCH) {
                AppLog.i("Photos", "Indexed $done of ${todo.size} ($failed could not be read), " +
                    "${(System.currentTimeMillis() - t0) / done.coerceAtLeast(1)} ms per photo")
                prefs.setLastRun("indexing: $done of ${todo.size}")
            }
            setProgress(workDataOf(DONE to done, TOTAL to todo.size))
            if (mode == GalleryScheduler.MODE_NOW) runCatching { setForeground(foregroundInfo(done, todo.size)) }
        }
        AppLog.i("Photos", "Index run finished: ${done - failed} indexed, $failed could not be read, in ${(System.currentTimeMillis() - t0) / 1000} s")
        prefs.setLastRun("${done - failed} indexed" + if (failed > 0) ", $failed could not be read" else "")
        return Result.success()
    }

    private suspend fun skip(why: String): Result {
        AppLog.w("Photos", "Index job skipped: $why")
        prefs.setLastRun("skipped: $why")
        return Result.success()
    }

    private fun foregroundInfo(done: Int, total: Int): ForegroundInfo {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Photo search index", NotificationManager.IMPORTANCE_LOW))
        val n = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_gallery)
            .setContentTitle("Indexing photos for search")
            .setContentText("$done of $total")
            .setProgress(total, done, false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        return ForegroundInfo(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    companion object {
        const val BATCH = 16
        const val NEW_PHOTO_LIMIT = 100
        const val DONE = "done"
        const val TOTAL = "total"
        private const val CHANNEL = "gallery-index"
        private const val NOTIFICATION_ID = 4301
    }
}
