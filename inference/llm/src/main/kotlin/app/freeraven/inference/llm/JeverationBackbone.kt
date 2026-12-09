package app.freeraven.inference.llm

import app.freeraven.core.data.log.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import javax.inject.Inject
import javax.inject.Singleton

/** One backbone request entry: a token id, or [EMBEDDING] for the next embedding row; positions (t, y, x). */
data class BackboneEntry(val token: Int, val t: Int, val y: Int = t, val x: Int = t) {
    companion object { const val EMBEDDING = -1 }
}

class JeverationException(message: String) : Exception(message)

/**
 * The Jeveration image model's backbone (Qwen3.5-4B with Jeveration's LoRA merged, GGUF) on llama.cpp.
 * One [forward] is one pass of the reference model: a causal prefix, then a non-causal block whose final
 * hidden states go to the image or dense heads (see jevForward in llama_jni.cpp).
 *
 * Runs on its own thread. Who may hold RAM is decided by the caller (the image generator frees the chat
 * model first, see [LocalChatBackend.withChatUnloaded]). Cancelling the caller stops a pass in progress.
 */
@Singleton
class JeverationBackbone @Inject constructor(private val llama: LlamaEngine) {
    private val dispatcher = Executors.newSingleThreadExecutor { r -> Thread(r, "jeveration") }.asCoroutineDispatcher()
    @Volatile private var handle = 0L
    @Volatile var loadedPath: String? = null
        private set
    var hiddenSize: Int = 0
        private set

    val isLoaded: Boolean get() = handle != 0L

    /** Loads [path] unless it is already loaded. */
    suspend fun load(path: String, threads: Int = DEFAULT_THREADS) {
        if (loadedPath == path && handle != 0L) return
        llama.systemInfo() // initialises the ggml CPU backend once
        withContext(dispatcher) {
            freeLocked()
            val t0 = System.currentTimeMillis()
            val h = LlamaNative.jevLoad(path, threads, CONTEXT, UBATCH)
            if (h == 0L) throw JeverationException("Could not load the image model: " + (LlamaNative.lastErrorText() ?: "unknown error"))
            handle = h
            loadedPath = path
            hiddenSize = LlamaNative.jevEmbd(h)
            AppLog.i("Image", "Backbone loaded in ${System.currentTimeMillis() - t0} ms · hidden $hiddenSize · $threads threads")
        }
    }

    suspend fun tokenize(text: String): IntArray = withContext(dispatcher) {
        val h = requireHandle()
        LlamaNative.jevTokenize(h, text) ?: throw JeverationException("Could not tokenize the prompt: ${LlamaNative.lastErrorText()}")
    }

    /**
     * One forward pass: [prefix] causal, then [block] non-causal; [embd] holds one row of [hiddenSize] for every
     * embedding entry, prefix first. Returns the block's final hidden states, [block].size × [hiddenSize].
     */
    suspend fun forward(prefix: List<BackboneEntry>, block: List<BackboneEntry>, embd: FloatArray): FloatArray = coroutineScope {
        val h = requireHandle()
        val all = prefix + block
        val entries = IntArray(all.size * 4)
        all.forEachIndexed { i, e -> entries[4 * i] = e.token; entries[4 * i + 1] = e.t; entries[4 * i + 2] = e.y; entries[4 * i + 3] = e.x }
        LlamaNative.jevAbort(h, false)
        // The native call cannot be cancelled from Kotlin; the abort flag stops it at the next compute step.
        val work = async(dispatcher) { LlamaNative.jevForward(h, prefix.size, entries, embd) to LlamaNative.lastErrorText() }
        val (out, error) = try {
            work.await()
        } catch (e: CancellationException) {
            LlamaNative.jevAbort(h, true)
            throw e
        }
        out ?: throw JeverationException("The image model failed: ${error ?: "unknown error"}")
    }

    suspend fun unload() = withContext(dispatcher) { freeLocked() }

    private fun freeLocked() {
        if (handle != 0L) {
            LlamaNative.jevFree(handle)
            AppLog.i("Image", "Backbone freed")
        }
        handle = 0L
        loadedPath = null
        hiddenSize = 0
    }

    private fun requireHandle(): Long = handle.takeIf { it != 0L } ?: throw JeverationException("The image model is not loaded")

    companion object {
        /** Prefix + block: text-to-image ≈ 150 + 128; dense ≈ 500 + 432 (Meshwa/Jeveration-GGUF helper). */
        const val CONTEXT = 1536
        /** The non-causal block must fit in one micro-batch: 432 dense queries is the largest. */
        const val UBATCH = 512
        /** Batch work (one long pass) uses the prime and performance cores. */
        const val DEFAULT_THREADS = 6
    }
}
