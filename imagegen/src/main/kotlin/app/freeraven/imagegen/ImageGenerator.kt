package app.freeraven.imagegen

import android.content.Context
import android.graphics.Bitmap
import app.freeraven.core.data.log.AppLog
import app.freeraven.core.model.ModelRepository
import app.freeraven.inference.llm.BackboneEntry
import app.freeraven.inference.llm.JeverationBackbone
import app.freeraven.inference.llm.LocalChatBackend
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random

/** A finished picture: the PNG in app storage and how it was made. */
data class GeneratedImage(val file: File, val prompt: String, val seed: Long, val timings: ImageTimings)

/** How a saved picture was made, kept next to it as "<name>.json" so a picture can be made again or varied. */
@kotlinx.serialization.Serializable
data class ImageInfo(val prompt: String, val seed: Long)

/** What the generator is doing, for progress text and the Stop bar. */
sealed interface ImageGenState {
    data object Idle : ImageGenState
    data class Working(val stage: String) : ImageGenState
}

class ImageGenException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Makes pictures on the phone with Jeveration (Settings → Models → Image generation).
 *
 * Memory: the backbone (≈2.7 GB) and the ONNX parts (≈1.9 GB of fp16 weights) never share RAM with an on-device
 * chat model. A request frees the chat model first ([LocalChatBackend.withChatUnloaded]); the next chat message frees
 * this model (registered with [LocalChatBackend.freeBeforeLoading]). After [IDLE_RELEASE_MS] without a request the
 * image model is freed too, so trying a few seeds in a row stays quick but it does not sit in RAM all day.
 */
@Singleton
class ImageGenerator @Inject constructor(
    @ApplicationContext private val context: Context,
    private val models: ModelRepository,
    private val chat: LocalChatBackend,
    private val backbone: JeverationBackbone,
) {
    private val lock = Mutex()
    private var model: JeverationModel? = null
    private var pipeline: JeverationPipeline? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + kotlinx.coroutines.CoroutineExceptionHandler { _, e ->
        AppLog.e("Image", "Background error", e)
    })
    private var idleJob: Job? = null
    private val running = ConcurrentHashMap.newKeySet<Job>()

    private val _state = MutableStateFlow<ImageGenState>(ImageGenState.Idle)
    val state: StateFlow<ImageGenState> = _state

    /** Where pictures are kept: app storage, deleted with the app; "Save to gallery" copies one out. */
    val folder: File get() = File(context.filesDir, "images").apply { mkdirs() }

    init {
        chat.freeBeforeLoading { release() }
    }

    suspend fun isInstalled(): Boolean = models.installedDir(MODEL_ID) != null

    /**
     * Makes one 512 × 512 picture of [prompt] (English). [seed] null picks a random one; the same prompt and seed give
     * the same picture. Cancelling the caller stops it.
     */
    suspend fun generate(prompt: String, seed: Long? = null): GeneratedImage {
        val text = prompt.trim()
        if (text.isEmpty()) throw ImageGenException("Describe the picture first.")
        val dir = models.installedDir(MODEL_ID) ?: throw ImageGenException(NOT_INSTALLED)
        val useSeed = seed ?: Random.nextLong(0, 1L shl 32)
        val job = currentCoroutineContext().job
        running += job
        idleJob?.cancel()
        try {
            _state.value = ImageGenState.Working("Getting ready")
            val result = withContext(Dispatchers.Default) {
                chat.withChatUnloaded {
                    lock.withLock {
                        val p = ensureLoaded(dir)
                        val m = model!!
                        abortOnCancel(m) {
                            p.generate(text, useSeed) { stage ->
                                _state.value = ImageGenState.Working(when (stage) {
                                    JeverationPipeline.Stage.PREPARING -> "Getting ready"
                                    JeverationPipeline.Stage.THINKING -> "Composing the picture"
                                    JeverationPipeline.Stage.DRAWING -> "Drawing"
                                })
                            }
                        }
                    }
                }
            }
            val file = withContext(Dispatchers.IO) { save(result).also { writeInfo(it, ImageInfo(text, useSeed)) } }
            AppLog.i("Image", "Picture made · seed $useSeed · ${result.timings}")
            return GeneratedImage(file, text, useSeed, result.timings)
        } catch (e: CancellationException) {
            AppLog.i("Image", "Stopped")
            throw e
        } catch (e: JeverationStopped) {
            throw CancellationException("Stopped")
        } catch (e: ImageGenException) {
            throw e
        } catch (e: Throwable) { // out of memory, a native error: report it, never crash the app
            AppLog.e("Image", "Failed: ${AppLog.reason(e)}", e)
            throw ImageGenException("The picture could not be made: ${e.message ?: e.javaClass.simpleName}", e)
        } finally {
            running -= job
            if (running.isEmpty()) _state.value = ImageGenState.Idle
            scheduleIdleRelease()
        }
    }

    /** Stops every picture being made (Stop button, emergency stop). */
    fun stopAll() {
        model?.abort()
        running.forEach { it.cancel() }
    }

    /** Frees the image model's memory (idle timer, the next chat message, the Exit button). */
    suspend fun release() = withContext(NonCancellable) {
        lock.withLock {
            idleJob?.cancel()
            if (pipeline != null || backbone.isLoaded) AppLog.i("Image", "Freeing the image model")
            pipeline = null
            model?.close()
            model = null
            backbone.unload()
        }
    }

    private suspend fun ensureLoaded(dir: File): JeverationPipeline {
        pipeline?.let { m -> model?.resetAbort(); return m }
        val t0 = System.currentTimeMillis()
        _state.value = ImageGenState.Working("Loading the image model")
        // The backbone and the ONNX parts load side by side; together they take a few seconds on the phone.
        val m = coroutineScope {
            val onnx = async(Dispatchers.IO) { JeverationModel(dir, threads = JeverationBackbone.DEFAULT_THREADS) }
            try {
                backbone.load(File(dir, BACKBONE).absolutePath)
                onnx.await()
            } catch (e: Throwable) {
                // Not cancel(): the ONNX load cannot be interrupted, and a cancelled await would lose the sessions
                // (up to 2 GB of native memory). Wait for it, then close what loaded.
                withContext(NonCancellable) { runCatching { onnx.await() }.getOrNull()?.close(); backbone.unload() }
                throw e
            }
        }
        AppLog.i("Image", "Image model ready in ${System.currentTimeMillis() - t0} ms")
        model = m
        return JeverationPipeline(m, NativeBackbone(backbone)).also { pipeline = it }
    }

    /**
     * ONNX Runtime calls block their thread and do not see coroutine cancellation: run [block] as a child and, when
     * the caller is cancelled, terminate the ONNX run in progress (the backbone stops itself, see JeverationBackbone).
     */
    private suspend fun <T> abortOnCancel(m: JeverationModel, block: suspend () -> T): T = coroutineScope {
        val work = async { block() }
        try {
            work.await()
        } catch (e: CancellationException) {
            m.abort()
            throw e
        }
    }

    private fun scheduleIdleRelease() {
        idleJob?.cancel()
        idleJob = scope.launch {
            delay(IDLE_RELEASE_MS)
            if (running.isEmpty()) release()
        }
    }

    private fun save(result: ImageResult): File {
        val px = IntArray(Jev.SIZE * Jev.SIZE) { i ->
            val r = result.rgb[3 * i].toInt() and 0xFF
            val g = result.rgb[3 * i + 1].toInt() and 0xFF
            val b = result.rgb[3 * i + 2].toInt() and 0xFF
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        val bmp = Bitmap.createBitmap(px, Jev.SIZE, Jev.SIZE, Bitmap.Config.ARGB_8888)
        val f = File(folder, "jeveration-${System.currentTimeMillis()}-${result.seed}.png")
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        return f
    }

    /** Pictures made so far, newest first. */
    fun saved(): List<File> = folder.listFiles { f -> f.extension == "png" }.orEmpty().sortedByDescending { it.lastModified() }

    /** Prompt and seed of a saved picture, if known. */
    fun info(file: File): ImageInfo? = runCatching {
        infoJson.decodeFromString(ImageInfo.serializer(), infoFile(file).readText())
    }.getOrNull()

    /** Deletes a saved picture and its info. */
    fun delete(file: File) {
        file.delete()
        infoFile(file).delete()
    }

    private fun infoFile(png: File) = File(png.parentFile, png.nameWithoutExtension + ".json")
    private fun writeInfo(png: File, info: ImageInfo) = runCatching { infoFile(png).writeText(infoJson.encodeToString(ImageInfo.serializer(), info)) }
    private val infoJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

    /** The llama.cpp backbone behind the pipeline's interface. */
    private class NativeBackbone(private val b: JeverationBackbone) : ImageBackbone {
        override suspend fun tokenize(text: String) = b.tokenize(text)
        override suspend fun forward(prefix: List<BackboneEntry>, block: List<BackboneEntry>, embd: FloatArray) = b.forward(prefix, block, embd)
    }

    companion object {
        const val MODEL_ID = "jeveration"
        /** The backbone file inside the model folder (tools/make_catalog.py). */
        const val BACKBONE = "jeveration-backbone-Q4_K_M.gguf"
        const val IDLE_RELEASE_MS = 5 * 60_000L
        const val NOT_INSTALLED = "The image model is not downloaded. Get \"Jeveration\" in Settings → Models → Images (about 4.6 GB)."
    }
}
