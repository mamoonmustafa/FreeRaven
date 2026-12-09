package app.freeraven.inference.llm

import app.freeraven.core.data.log.AppLog
import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import javax.inject.Inject
import javax.inject.Singleton

data class LlamaConfig(
    /** 8k tokens; about 1.2 GB of KV cache for a 4B model. */
    val contextSize: Int = 8192,
    /**
     * CPU threads. 4 is a safe default for the Snapdragon 8 Gen 3 (1 prime +
     * 5 performance + 2 efficiency cores); Phase 7's benchmark tunes it.
     */
    val threads: Int = 4,
    val temperature: Float = 0.7f,
)

class LlamaException(message: String) : Exception(message)

/** What the chat model is doing, for the "Loading…" indicator and memory management. */
sealed interface EngineState {
    data object Unloaded : EngineState
    data class Loading(val path: String) : EngineState
    data class Loaded(val path: String) : EngineState
}

/**
 * On-device chat model backed by llama.cpp.
 *
 * Every native call runs on one dedicated thread, so a session is never touched
 * concurrently. [generate] streams text; cancelling the collecting coroutine
 * (the Stop button, emergency stop) stops generation after the current token.
 */
@Singleton
class LlamaEngine @Inject constructor(@ApplicationContext context: Context, private val thermal: ThermalGuard) {
    private val nativeLibDir = context.applicationInfo.nativeLibraryDir
    private val thread = Executors.newSingleThreadExecutor { r -> Thread(r, "llama").apply { priority = Thread.MAX_PRIORITY } }
    private val dispatcher = thread.asCoroutineDispatcher()
    private val turnLock = Mutex()
    private var handle = 0L
    private var initialised = false

    var loadedPath: String? = null
        private set

    val isLoaded: Boolean get() = handle != 0L

    private val _state = kotlinx.coroutines.flow.MutableStateFlow<EngineState>(EngineState.Unloaded)
    val state: kotlinx.coroutines.flow.StateFlow<EngineState> = _state

    /** Moves llama.cpp's own messages into FreeRaven's log (Settings → Logs). */
    private fun drainEngineLog() {
        val text = runCatching { LlamaNative.drainLog()?.toString(Charsets.UTF_8) }.getOrNull() ?: return
        for (line in text.lineSequence()) {
            if (line.length < 3) continue
            val msg = line.substring(2).trim()
            when (line[0]) {
                'E' -> AppLog.e("llama", msg)
                'W' -> AppLog.w("llama", msg)
                else -> AppLog.d("llama", msg)
            }
        }
    }

    private fun ensureInit() {
        if (!initialised) {
            LlamaNative.init(nativeLibDir, "")
            initialised = true
            AppLog.i("Engine", "llama.cpp ready · " + (runCatching { LlamaNative.systemInfo() }.getOrNull() ?: "no system info")
                .substringAfter("| cpu variant", "").let { if (it.isEmpty()) "cpu variant unknown" else "cpu variant$it" })
            LlamaNative.lastErrorText()?.let { AppLog.e("Engine", "Engine start-up problem: $it") }
        }
    }

    suspend fun systemInfo(): String = withContext(dispatcher) {
        ensureInit()
        LlamaNative.systemInfo() ?: "unavailable"
    }

    /** Loads a GGUF file, replacing any model already loaded. Returns the context size actually used. */
    suspend fun load(path: String, config: LlamaConfig = LlamaConfig()): Int = turnLock.withLock {
        withContext(dispatcher) {
            ensureInit()
            freeLocked()
            _state.value = EngineState.Loading(path)
            LlamaNative.lastError() // clear anything stale
            val t0 = System.currentTimeMillis()
            AppLog.i("Engine", "Loading ${java.io.File(path).name} (${java.io.File(path).length() / 1_048_576} MB), context ${config.contextSize}, ${config.threads} threads")
            val h = LlamaNative.load(path, config.contextSize, config.threads, config.temperature)
            if (h == 0L) {
                _state.value = EngineState.Unloaded
                val why = LlamaNative.lastErrorText()
                drainEngineLog()
                AppLog.e("Engine", "Load failed: ${why ?: "no details"}")
                throw LlamaException("Could not load the model" + (why?.let { ": $it" } ?: ". The file may be damaged or not a supported GGUF model."))
            }
            drainEngineLog()
            _state.value = EngineState.Loaded(path)
            AppLog.i("Engine", "Model loaded in ${System.currentTimeMillis() - t0} ms, context ${LlamaNative.contextSize(h)} tokens")
            handle = h
            loadedPath = path
            contextSize = LlamaNative.contextSize(h)
            contextSize
        }
    }

    /** Starts a new conversation. */
    suspend fun setSystemPrompt(prompt: String) = turnLock.withLock {
        withContext(dispatcher) {
            check(LlamaNative.setSystemPrompt(requireHandle(), prompt), "system prompt")
        }
    }

    /** Replays an earlier message ("user" or "assistant") into the conversation without a reply. */
    suspend fun appendMessage(role: String, text: String) = turnLock.withLock {
        withContext(dispatcher) {
            check(LlamaNative.appendMessage(requireHandle(), role, text), "conversation history")
        }
    }

    /** Why the last [generate] ended (LlamaNative.END_*). */
    @Volatile var lastEndReason: Int = 0
        private set

    /** Context window of the loaded model, in tokens (0 if none). */
    var contextSize: Int = 0
        private set

    /**
     * Sends [userMessage] and streams the reply as text chunks. Only one reply
     * runs at a time; a second collector waits for the first to finish.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun generate(userMessage: String, maxTokens: Int = 1024, assistantPrefix: String = "", images: List<ByteArray> = emptyList()): Flow<String> = flow {
        turnLock.withLock {
            val h = requireHandle()
            LlamaNative.lastError() // clear anything stale
            val t0 = System.currentTimeMillis()
            if (images.isNotEmpty()) check(LlamaNative.startTurnImages(h, userMessage, maxTokens, assistantPrefix, images.toTypedArray()), "photo")
            else check(LlamaNative.startTurn(h, userMessage, maxTokens, assistantPrefix), "prompt")
            val tPrompt = System.currentTimeMillis()
            var pieces = 0
            val utf8 = Utf8Accumulator()
            try {
                while (true) {
                    currentCoroutineContext().ensureActive()
                    // Heat guard: a short pause when the phone is very hot; stop when it is critical.
                    thermal.pauseMs().let { if (it > 0) kotlinx.coroutines.delay(it) }
                    val bytes = LlamaNative.nextToken(h) ?: run {
                        // null also means a native error; report it rather than ending silently.
                        LlamaNative.lastErrorText()?.let { throw LlamaException("The model stopped with an error: $it") }
                        null
                    } ?: break
                    pieces++
                    val text = utf8.append(bytes)
                    if (text.isNotEmpty()) emit(text)
                }
                val tail = utf8.flush()
                if (tail.isNotEmpty()) emit(tail)
                lastEndReason = LlamaNative.endReason(h)
                drainEngineLog()
                val genMs = System.currentTimeMillis() - tPrompt
                AppLog.i("Engine", "Reply: prompt ${tPrompt - t0} ms, $pieces tokens in $genMs ms" +
                    (if (genMs > 0 && pieces > 0) " (%.1f tok/s)".format(java.util.Locale.US, pieces * 1000.0 / genMs) else "") +
                    ", ended by " + when (lastEndReason) {
                        LlamaNative.END_EOG -> "end of turn"; LlamaNative.END_LENGTH -> "token limit ($maxTokens)"
                        LlamaNative.END_CONTEXT -> "full context"; LlamaNative.END_DECODE -> "decode error"; else -> "stop"
                    } + if (assistantPrefix.isNotEmpty()) " · thinking off" else "")
                if (lastEndReason == LlamaNative.END_DECODE) throw LlamaException("llama.cpp could not continue the reply")
            } finally {
                withContext(NonCancellable) { LlamaNative.endTurn(h) }
            }
        }
    }.flowOn(dispatcher)

    /** The vision projector loaded with the current model, if any. */
    var visionPath: String? = null
        private set

    /** Loads [path] (the current model's mmproj) so photos can be sent. False if it could not be loaded. */
    suspend fun loadVision(path: String, threads: Int = 4): Boolean = turnLock.withLock {
        withContext(dispatcher) {
            if (visionPath == path) return@withContext true
            val h = requireHandle()
            val t0 = System.currentTimeMillis()
            val ok = LlamaNative.loadVision(h, path, threads) == 0
            drainEngineLog()
            if (ok) {
                visionPath = path
                AppLog.i("Engine", "Vision projector loaded in ${System.currentTimeMillis() - t0} ms (${java.io.File(path).length() / 1_048_576} MB)")
            } else AppLog.w("Engine", "Vision projector failed: ${LlamaNative.lastErrorText() ?: "unknown error"}")
            ok
        }
    }

    suspend fun unload() = turnLock.withLock { withContext(dispatcher) { freeLocked() } }

    private fun freeLocked() {
        if (handle != 0L) {
            LlamaNative.free(handle)
            handle = 0L
            loadedPath = null
            visionPath = null
            contextSize = 0
        }
        _state.value = EngineState.Unloaded
    }

    private fun requireHandle(): Long = handle.takeIf { it != 0L } ?: throw LlamaException("No model loaded")

    private fun check(rc: Int, what: String) {
        when (rc) {
            LlamaNative.OK -> Unit
            LlamaNative.ERR_CONTEXT_FULL -> throw LlamaException("The $what does not fit in the context window")
            LlamaNative.ERR_DECODE -> throw LlamaException("llama.cpp failed to process the $what")
            LlamaNative.ERR_EXCEPTION -> throw LlamaException("Native error while processing the $what: ${LlamaNative.lastErrorText() ?: "unknown"}")
            else -> throw LlamaException("Native error $rc while processing the $what")
        }
    }
}
