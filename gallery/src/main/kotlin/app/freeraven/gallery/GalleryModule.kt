package app.freeraven.gallery

import app.freeraven.core.model.ModelRepository
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * One SigLIP model shared by the indexer and search. It loads on first use (about 213 MB)
 * and is freed [IDLE_MS] after the last user closes it, so it never sits in memory for long.
 */
@Singleton
class SiglipEncoderFactory @Inject constructor(private val models: ModelRepository) : PhotoEncoderFactory {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + kotlinx.coroutines.CoroutineExceptionHandler { _, e ->
        // Background work must never close the app; log it instead.
        app.freeraven.core.data.log.AppLog.e("SiglipEncoderFactory", "Background error", e)
    })
    private val lock = Mutex()
    private var model: SiglipModel? = null
    private var users = 0
    private var unload: Job? = null

    override suspend fun open(): PhotoEncoder? = lock.withLock {
        unload?.cancel()
        val m = model ?: run {
            val dir = models.installedDir(SiglipModel.MODEL_ID) ?: return null
            withContext(Dispatchers.IO) {
                runCatching { SiglipModel(dir) }
                    .onFailure { app.freeraven.core.data.log.AppLog.e("Photos", "Photo search model failed to open: ${app.freeraven.core.data.log.AppLog.reason(it)}", it) }
                    .getOrNull()
            } ?: return null
        }
        model = m
        users++
        val closed = AtomicBoolean(false)
        SiglipEncoder(m) { if (closed.compareAndSet(false, true)) release() }
    }

    private fun release() {
        scope.launch {
            lock.withLock {
                users--
                if (users > 0) return@withLock
                unload = scope.launch {
                    delay(IDLE_MS)
                    lock.withLock {
                        if (users == 0) { model?.close(); model = null }
                    }
                }
            }
        }
    }

    private companion object { const val IDLE_MS = 120_000L }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class GalleryModule {
    @Binds abstract fun encoders(f: SiglipEncoderFactory): PhotoEncoderFactory
}
