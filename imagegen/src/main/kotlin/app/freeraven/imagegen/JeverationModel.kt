package app.freeraven.imagegen

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer

/** The chat template around a text-to-image prompt, as token ids (assets/prompt_template.json). */
class PromptTemplate(val headIds: IntArray, val tailIds: IntArray, val maxPromptTokens: Int) {
    fun ids(prompt: IntArray): IntArray = headIds + prompt.copyOf(minOf(prompt.size, maxPromptTokens)) + tailIds

    companion object {
        fun parse(json: String): PromptTemplate {
            val o = Json.parseToJsonElement(json).jsonObject
            fun ints(k: String) = o[k]!!.jsonArray.map { it.jsonPrimitive.int }.toIntArray()
            return PromptTemplate(ints("head_ids"), ints("tail_ids"), o["max_prompt_tokens"]!!.jsonPrimitive.int)
        }
    }
}

/**
 * Everything of Jeveration except the backbone, from linoyts/Jeveration-int8-ONNX: the decision-token input
 * embedding, the image head, the CLIP text tower and the 512-px TA-TiTok decoder (fp16 weights, fp32 in/out),
 * plus the small assets (code statistics, mask embedding, sampling constants, chat template, CLIP tokenizer).
 * All files sit flat in [dir]; each graph finds its "<name>_data" weights file next to it.
 */
class JeverationModel(dir: File, threads: Int = 6) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val options = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(threads)
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
    }
    private val sessions = mutableListOf<OrtSession>()
    private val decisionEmbed: OrtSession
    private val head: OrtSession
    private val clipText: OrtSession
    private val decoder: OrtSession

    val template: PromptTemplate
    val clip: ClipTokenizer
    val maskEmb: FloatArray
    val codebookStd: FloatArray
    val maskProb: Double
    val stateNoise: Double

    /** The run in progress, so [abort] can stop it from another thread. */
    @Volatile private var running: OrtSession.RunOptions? = null
    @Volatile private var aborted = false

    init {
        try {
            val sampling = Json.parseToJsonElement(File(dir, SAMPLING).readText()).jsonObject
            check(sampling["num_codes"]!!.jsonPrimitive.int == Jev.N_CODES && sampling["code_dim"]!!.jsonPrimitive.int == Jev.CODE_DIM &&
                sampling["codebook_size"]!!.jsonPrimitive.int == Jev.CODEBOOK) { "Unexpected Jeveration sampling.json" }
            maskProb = sampling["mask_prob"]!!.jsonPrimitive.double
            stateNoise = sampling["state_noise"]!!.jsonPrimitive.double
            template = PromptTemplate.parse(File(dir, TEMPLATE).readText())
            clip = ClipTokenizer(File(dir, CLIP_TOKENIZER).readText())
            maskEmb = floats(File(dir, MASK_EMB), Jev.CODE_DIM)
            codebookStd = floats(File(dir, CODEBOOK_STD), Jev.CODEBOOK * Jev.CODE_DIM)
            decisionEmbed = open(dir, DECISION_EMBED)
            head = open(dir, HEAD)
            clipText = open(dir, CLIP_TEXT)
            decoder = open(dir, DECODER)
        } catch (e: Throwable) {
            close() // free the sessions that did load (up to 2 GB) before failing
            throw e
        }
    }

    private fun open(dir: File, name: String): OrtSession = env.createSession(File(dir, name).absolutePath, options).also { sessions += it }

    /** The decision tokens' input embeddings [128 × hidden] for a random state. */
    fun decisionTail(s: RandomState): FloatArray = state(s) { st, t ->
        run(decisionEmbed, mapOf("state" to st, "t" to t), "tail")
    }

    /** Code logits [128 × 8192] from the backbone's final hidden states of the 128 decision tokens. */
    fun logits(hidden: FloatArray, s: RandomState): FloatArray {
        val dim = hidden.size / Jev.N_CODES
        require(hidden.size == Jev.N_CODES * dim)
        return OnnxTensor.createTensor(env, FloatBuffer.wrap(hidden), longArrayOf(1, Jev.N_CODES.toLong(), dim.toLong())).use { h ->
            state(s) { st, t -> run(head, mapOf("hidden" to h, "state" to st, "t" to t), "logits") }
        }
    }

    /** CLIP text features [77 × 768] of the prompt, which the decoder reads. */
    fun textGuidance(prompt: String): FloatArray =
        OnnxTensor.createTensor(env, LongBuffer.wrap(clip.encode(prompt)), longArrayOf(1, Jev.CLIP_LEN.toLong())).use { ids ->
            run(clipText, mapOf("clip_ids" to ids), "text_guidance")
        }

    /** 128 codes + text features → the picture, CHW floats in [0, 1]. */
    fun decode(codes: LongArray, guidance: FloatArray): FloatArray =
        OnnxTensor.createTensor(env, LongBuffer.wrap(codes), longArrayOf(1, Jev.N_CODES.toLong())).use { c ->
            OnnxTensor.createTensor(env, FloatBuffer.wrap(guidance), longArrayOf(1, Jev.CLIP_LEN.toLong(), (guidance.size / Jev.CLIP_LEN).toLong())).use { g ->
                run(decoder, mapOf("codes" to c, "text_guidance" to g), "image")
            }
        }

    /** Stops the run in progress (from any thread); it then throws. Clear with [resetAbort] before the next request. */
    fun abort() { aborted = true; running?.runCatching { setTerminate(true) } }
    fun resetAbort() { aborted = false }

    private fun <T> state(s: RandomState, body: (OnnxTensor, OnnxTensor) -> T): T =
        OnnxTensor.createTensor(env, FloatBuffer.wrap(s.state), longArrayOf(1, Jev.N_CODES.toLong(), Jev.CODE_DIM.toLong())).use { st ->
            OnnxTensor.createTensor(env, FloatBuffer.wrap(floatArrayOf(s.t)), longArrayOf(1)).use { t -> body(st, t) }
        }

    private fun run(session: OrtSession, inputs: Map<String, OnnxTensor>, output: String): FloatArray {
        if (aborted) throw JeverationStopped()
        return OrtSession.RunOptions().use { ro ->
            running = ro
            try {
                session.run(inputs, ro).use { r ->
                    val t = r.get(output).get() as OnnxTensor
                    val fb = t.floatBuffer
                    FloatArray(fb.remaining()).also { fb.get(it) }
                }
            } catch (e: ai.onnxruntime.OrtException) {
                if (aborted) throw JeverationStopped() else throw e
            } finally {
                running = null
            }
        }
    }

    override fun close() {
        sessions.forEach { runCatching { it.close() } }
        sessions.clear()
        runCatching { options.close() }
    }

    companion object {
        // File names inside the model's folder (tools/make_catalog.py), as in the ONNX repo.
        const val DECISION_EMBED = "decision_embed_fp16.onnx"
        const val HEAD = "head_fp16.onnx"
        const val CLIP_TEXT = "clip_text_fp16.onnx"
        const val DECODER = "decoder_fp16.onnx"
        const val CODEBOOK_STD = "codebook_std.bin"
        const val MASK_EMB = "mask_emb.bin"
        const val SAMPLING = "sampling.json"
        const val TEMPLATE = "prompt_template.json"
        const val CLIP_TOKENIZER = "clip_tokenizer.json"

        private fun floats(f: File, n: Int): FloatArray {
            val bytes = f.readBytes()
            require(bytes.size == n * 4) { "${f.name}: expected ${n * 4} bytes, found ${bytes.size}" }
            val fb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            return FloatArray(n).also { fb.get(it) }
        }
    }
}

/** A request was stopped (Stop button, emergency stop). */
class JeverationStopped : Exception("Stopped")
