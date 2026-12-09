package app.freeraven.orchestrator

import app.freeraven.core.data.log.AppLog
import app.freeraven.core.data.SettingsRepository
import app.freeraven.core.model.chat.ModelRef
import app.freeraven.inference.llm.EmbeddingEngine
import app.freeraven.inference.llm.LocalChatBackend
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * When the on-device model is in memory (user decision 2026-11-27):
 * - app opened → the default chat model loads in the background;
 * - app minimized → it stays loaded (optionally freed after a set time);
 * - app closed (backed out or swiped away) → it is freed;
 * - Android low on memory while in the background → it is freed.
 * If a reply or agent task is still running, freeing waits until it ends.
 */
class ModelLifecycleCore(
    private val scope: CoroutineScope,
    private val busy: Flow<Boolean>,
    private val preload: suspend () -> Unit,
    private val release: suspend () -> Unit,
    private val unloadAfterMinutes: suspend () -> Int,
) {
    private var releaseJob: Job? = null
    private var preloadJob: Job? = null
    var loadedByUs = false
        private set

    fun appOpened() {
        releaseJob?.cancel()
        releaseJob = null
        if (loadedByUs && preloadJob?.isActive == true) return // already loading
        loadedByUs = true // counts from the start, so "foregrounded" right after "opened" does not load twice
        preloadJob?.cancel()
        preloadJob = scope.launch { preload() }
    }

    fun appForegrounded() {
        // Coming back from minimized: cancel a pending timed release; reload if it was freed.
        releaseJob?.cancel()
        releaseJob = null
        if (!loadedByUs) appOpened()
    }

    fun appBackgrounded() {
        scope.launch {
            val minutes = unloadAfterMinutes()
            if (minutes <= 0) return@launch
            releaseJob?.cancel()
            releaseJob = scope.launch {
                delay(minutes * 60_000L)
                freeWhenIdle()
            }
        }
    }

    fun appClosed() {
        preloadJob?.cancel()
        releaseJob?.cancel()
        releaseJob = scope.launch { freeWhenIdle() }
    }

    /** Exit button: free the model now, without waiting (running work has just been stopped). */
    suspend fun releaseNow() {
        preloadJob?.cancel()
        releaseJob?.cancel()
        release()
        loadedByUs = false
    }

    /** The system asked for memory back while we are in the background. */
    fun lowMemory() {
        releaseJob?.cancel()
        releaseJob = scope.launch { freeWhenIdle() }
    }

    private suspend fun freeWhenIdle() {
        busy.first { !it } // let a running reply or task finish
        release()
        loadedByUs = false
    }
}

@Singleton
class ModelLifecycle @Inject constructor(
    chat: ChatService,
    supervisor: RunSupervisor,
    local: LocalChatBackend,
    embeddings: EmbeddingEngine,
    settings: SettingsRepository,
    images: app.freeraven.imagegen.ImageGenerator,
) {
    private val core = ModelLifecycleCore(
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + kotlinx.coroutines.CoroutineExceptionHandler { _, e ->
        // Background work must never close the app; log it instead.
        app.freeraven.core.data.log.AppLog.e("ModelLifecycle", "Background error", e)
    }),
        busy = supervisor.anythingRunning,
        preload = {
            // Only the default model is preloaded; a chat that picks another model loads it when used.
            chat.resolveDefaultModel()?.let { ref -> ModelRef.localId(ref)?.let { AppLog.i("Model", "Preloading $it"); local.preload(it) } }
        },
        release = {
            AppLog.i("Model", "Freeing model memory")
            local.release()
            embeddings.unload()
            images.release()
        },
        unloadAfterMinutes = { settings.unloadAfterMinutes.first() },
    )

    fun appOpened() = core.appOpened()
    fun appForegrounded() = core.appForegrounded()
    fun appBackgrounded() = core.appBackgrounded()
    fun appClosed() = core.appClosed()
    fun lowMemory() = core.lowMemory()
    /** Exit button: stop every reply, task and approval, then free the model memory straight away. */
    suspend fun exitNow(supervisor: RunSupervisor) {
        AppLog.i("Model", "Exit: stopping everything and freeing memory")
        runCatching { supervisor.emergencyStop() }
        core.releaseNow()
    }
}
