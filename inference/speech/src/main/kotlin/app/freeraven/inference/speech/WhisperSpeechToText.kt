package app.freeraven.inference.speech

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

class SpeechException(message: String) : Exception(message)

/**
 * On-device speech recognition backed by whisper.cpp (GGML `.bin` models such as
 * ggml-base.en.bin, ggml-small.en.bin, ggml-large-v3-turbo-q5_0.bin).
 *
 * Every native call except [WhisperNative.abort] runs on one dedicated thread, and a
 * mutex keeps [unload] from freeing the model during a transcription. Cancelling the
 * coroutine that called [transcribe] sets whisper's abort flag from the caller's
 * side, so whisper_full stops at its next encoder/decoder step instead of finishing.
 */
@Singleton
class WhisperSpeechToText @Inject constructor() : SpeechToText {
    private val thread = Executors.newSingleThreadExecutor { r -> Thread(r, "whisper").apply { priority = Thread.MAX_PRIORITY } }
    private val dispatcher = thread.asCoroutineDispatcher()
    private val lock = Mutex()

    @Volatile private var handle = 0L
    private var threads = 4

    /** Path of the loaded model, or null. */
    @Volatile var loadedPath: String? = null
        private set

    override val isLoaded: Boolean get() = handle != 0L

    /** True if the loaded model is multilingual (not an `.en` model). */
    suspend fun isMultilingual(): Boolean = lock.withLock {
        withContext(dispatcher) { handle != 0L && WhisperNative.isMultilingual(handle) }
    }

    /** whisper.cpp / ggml build features (e.g. NEON, DOTPROD, FP16), for diagnostics. */
    suspend fun systemInfo(): String = withContext(dispatcher) { WhisperNative.systemInfo() }

    override suspend fun load(modelPath: String, threads: Int) = lock.withLock {
        withContext(dispatcher) {
            freeLocked()
            if (!File(modelPath).isFile) throw SpeechException("Whisper model not found: $modelPath")
            val t0 = System.currentTimeMillis()
            val h = WhisperNative.load(modelPath)
            WhisperNative.drainToAppLog()
            if (h == 0L) {
                val why = WhisperNative.lastErrorText()
                app.freeraven.core.data.log.AppLog.e("Speech", "Speech model failed to load: ${why ?: modelPath}")
                throw SpeechException("Could not load the speech model" + (why?.let { ": $it" } ?: ""))
            }
            app.freeraven.core.data.log.AppLog.i("Speech", "Speech model ${File(modelPath).name} loaded in ${System.currentTimeMillis() - t0} ms")
            handle = h
            loadedPath = modelPath
            this@WhisperSpeechToText.threads = threads.coerceAtLeast(1)
        }
    }

    override suspend fun transcribe(pcm: FloatArray, language: String): Transcript = lock.withLock {
        val h = handle
        if (h == 0L) throw SpeechException("No whisper model loaded")
        val durationMs = TranscriptAssembler.durationMs(pcm.size)
        if (pcm.isEmpty()) return@withLock Transcript("", emptyList(), 0)
        val audio = TranscriptAssembler.padForWhisper(pcm)

        WhisperNative.resetAbort(h)
        val finished = AtomicBoolean(false)
        val rc = coroutineScope {
            // Runs on the caller's dispatcher, not the whisper thread (which is blocked
            // inside whisper_full), so the abort reaches native code immediately.
            val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    if (!finished.get()) WhisperNative.abort(h)
                }
            }
            try {
                // withContext only returns once whisper_full has returned, so the mutex
                // (and the handle) stay valid while native code runs.
                withContext(dispatcher) { WhisperNative.transcribe(h, audio, language, threads) }
            } finally {
                finished.set(true)
                watcher.cancel()
            }
        }
        currentCoroutineContext().ensureActive()
        WhisperNative.drainToAppLog()
        when (rc) {
            WhisperNative.OK -> Unit
            WhisperNative.ERR_BAD_LANGUAGE -> throw SpeechException("Unknown whisper language: $language")
            else -> throw SpeechException("Speech recognition failed: " + (WhisperNative.lastErrorText() ?: "code $rc"))
        }

        val raw = withContext(dispatcher) {
            List(WhisperNative.segmentCount(h)) { i ->
                RawSegment(WhisperNative.segmentStart(h, i), WhisperNative.segmentEnd(h, i), WhisperNative.segmentText(h, i))
            }
        }
        TranscriptAssembler.assemble(raw, durationMs)
    }

    override suspend fun unload() = lock.withLock {
        withContext(dispatcher) { freeLocked() }
    }

    private fun freeLocked() {
        val h = handle
        if (h != 0L) {
            handle = 0L
            loadedPath = null
            WhisperNative.free(h)
        }
    }
}
