package app.freeraven.inference.llm

import app.freeraven.core.model.ModelRepository
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Text embeddings for memory and knowledge search (EmbeddingGemma or bge-small,
 * GGUF via llama.cpp). Runs on its own thread so it never blocks chat replies.
 * Returns null when no embedding model is installed; callers then fall back to
 * word matching.
 */
@Singleton
class EmbeddingEngine @Inject constructor(
    private val models: ModelRepository,
    private val llama: LlamaEngine, // makes sure the native library and backends are initialised
) {
    private val dispatcher = Executors.newSingleThreadExecutor { r -> Thread(r, "embed") }.asCoroutineDispatcher()
    private val lock = Mutex()
    private var handle = 0L
    private var loadedId: String? = null

    /** Id of the embedding model in use, or null if none is installed. */
    suspend fun modelId(): String? = models.installedEmbeddingModel()?.id

    suspend fun embedQuery(text: String): FloatArray? = embed(text, query = true)
    suspend fun embedDocument(text: String): FloatArray? = embed(text, query = false)

    private suspend fun embed(text: String, query: Boolean): FloatArray? = lock.withLock {
        val model = models.installedEmbeddingModel() ?: return@withLock null
        withContext(dispatcher) {
            if (loadedId != model.id) {
                llama.systemInfo() // initialises ggml backends once
                if (handle != 0L) LlamaNative.embedFree(handle)
                handle = LlamaNative.embedLoad(model.ggufPath, 4)
                loadedId = if (handle != 0L) model.id else null
            }
            if (handle == 0L) return@withContext null
            LlamaNative.embed(handle, EmbeddingPrompts.format(model.id, text, query))
        }
    }

    suspend fun unload() = lock.withLock {
        withContext(dispatcher) {
            if (handle != 0L) LlamaNative.embedFree(handle)
            handle = 0L
            loadedId = null
        }
    }
}

/** Prompt prefixes each embedding model was trained with. */
object EmbeddingPrompts {
    fun format(modelId: String, text: String, query: Boolean): String = when {
        modelId.startsWith("embeddinggemma") -> if (query) "task: search result | query: $text" else "title: none | text: $text"
        modelId.startsWith("bge") -> if (query) "Represent this sentence for searching relevant passages: $text" else text
        else -> text
    }
}

/** Embeddings are stored as little-endian float32 blobs in the memories table. */
object Vectors {
    fun toBytes(v: FloatArray): ByteArray = ByteBuffer.allocate(v.size * 4).order(ByteOrder.LITTLE_ENDIAN).apply { asFloatBuffer().put(v) }.array()

    fun fromBytes(b: ByteArray): FloatArray {
        val fb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        return FloatArray(fb.remaining()).also { fb.get(it) }
    }

    /** Cosine similarity; vectors from the engine are already normalised, so this is a dot product. */
    fun cosine(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size || a.isEmpty()) return 0f
        var dot = 0f; var na = 0f; var nb = 0f
        for (i in a.indices) { dot += a[i] * b[i]; na += a[i] * a[i]; nb += b[i] * b[i] }
        return if (na == 0f || nb == 0f) 0f else dot / (kotlin.math.sqrt(na) * kotlin.math.sqrt(nb))
    }
}
