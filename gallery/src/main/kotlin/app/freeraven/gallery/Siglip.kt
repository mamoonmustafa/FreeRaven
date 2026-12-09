package app.freeraven.gallery

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.graphics.Bitmap
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.text.Normalizer
import java.util.Locale

/**
 * SigLIP's text tokenizer (SentencePiece Unigram, 32k pieces), ported from tokenizer.json.
 * Steps, as transformers' SiglipTokenizer does them (tokenizer.json alone skips the first):
 * 1. lowercase, delete ASCII punctuation, collapse whitespace, trim;
 * 2. NFKC (stands in for the precompiled charsmap), runs of spaces → one;
 * 3. Metaspace: "▁" before every word; 4. Viterbi over piece scores per word;
 * 5. append </s> (1) and right-pad to exactly 64 with 1 (the text head pools position 63).
 */
class SiglipTokenizer(tokenizerJson: String) {
    private val pieces = HashMap<String, Int>(40_000)
    private val scores: FloatArray
    private val maxPieceChars: Int
    private val unkScore: Float

    init {
        val vocab = Json.parseToJsonElement(tokenizerJson).jsonObject["model"]!!.jsonObject["vocab"]!!.jsonArray
        scores = FloatArray(vocab.size)
        var longest = 1
        var min = Float.MAX_VALUE
        vocab.forEachIndexed { id, e ->
            val pair = e as JsonArray
            val piece = pair[0].jsonPrimitive.content
            val score = pair[1].jsonPrimitive.double.toFloat()
            scores[id] = score
            min = minOf(min, score)
            // Control pieces (<pad>, </s>, <unk>, <0x..>) never match text.
            if (id > UNK && !(piece.startsWith("<") && piece.endsWith(">"))) {
                pieces[piece] = id
                longest = maxOf(longest, piece.length)
            }
        }
        maxPieceChars = longest
        unkScore = min - 10f // as in HF tokenizers' Unigram
    }

    fun canonicalise(text: String): String {
        val lower = text.lowercase(Locale.ROOT)
        val noPunct = lower.filterNot { it in PUNCTUATION }
        // Android's regex engine (ICU) rejects Java's (?U) flag; ICU's \s already matches every Unicode space.
        return noPunct.replace(Regex("\\s+"), " ").trim()
    }

    /** Token ids before padding, ending with </s>. */
    fun tokenize(text: String): List<Int> {
        val normal = Normalizer.normalize(canonicalise(text), Normalizer.Form.NFKC).replace(Regex(" {2,}"), " ")
        if (normal.isEmpty()) return listOf(EOS)
        val ids = ArrayList<Int>()
        // Metaspace, prepend scheme "always": every word starts with ▁; split before each ▁.
        val spaced = "▁" + normal.replace(' ', '▁')
        var start = 0
        for (i in 1..spaced.length) {
            if (i == spaced.length || spaced[i] == '▁') {
                ids += viterbi(spaced.substring(start, i))
                start = i
            }
        }
        if (ids.size > CONTEXT - 1) return ids.subList(0, CONTEXT - 1) + EOS
        return ids + EOS
    }

    /** Exactly 64 ids, as the text model expects. */
    fun encode(text: String): LongArray {
        val ids = tokenize(text)
        return LongArray(CONTEXT) { i -> (ids.getOrNull(i) ?: PAD).toLong() }
    }

    private fun viterbi(word: String): List<Int> {
        val n = word.length
        val best = FloatArray(n + 1) { Float.NEGATIVE_INFINITY }
        val from = IntArray(n + 1)
        val piece = IntArray(n + 1)
        best[0] = 0f
        for (i in 0 until n) {
            if (best[i] == Float.NEGATIVE_INFINITY) continue
            val cp = Character.charCount(word.codePointAt(i))
            var single = false
            for (len in 1..minOf(maxPieceChars, n - i)) {
                val id = pieces[word.substring(i, i + len)] ?: continue
                if (len == cp) single = true
                val s = best[i] + scores[id]
                if (s > best[i + len]) { best[i + len] = s; from[i + len] = i; piece[i + len] = id }
            }
            // A character with no one-character piece also gets an <unk> path (one whole code point), as in HF tokenizers.
            if (!single) {
                val s = best[i] + unkScore
                if (s > best[i + cp]) { best[i + cp] = s; from[i + cp] = i; piece[i + cp] = UNK }
            }
        }
        val out = ArrayList<Int>()
        var at = n
        while (at > 0) { out += piece[at]; at = from[at] }
        out.reverse()
        // Neighbouring unknowns merge into one <unk>, like SentencePiece.
        return out.filterIndexed { i, id -> !(id == UNK && i > 0 && out[i - 1] == UNK) }
    }

    companion object {
        const val CONTEXT = 64
        const val EOS = 1
        const val PAD = 1
        const val UNK = 2
        private const val PUNCTUATION = "!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~"
    }
}

/** 224×224 RGB pixels (ARGB ints) → SigLIP input: NCHW float, (p / 127.5) − 1. */
object SiglipPixels {
    const val SIZE = 224

    fun toInput(argb: IntArray): FloatArray {
        require(argb.size == SIZE * SIZE)
        val plane = SIZE * SIZE
        val out = FloatArray(3 * plane)
        for (i in 0 until plane) {
            val p = argb[i]
            out[i] = ((p shr 16) and 0xFF) / 127.5f - 1f
            out[plane + i] = ((p shr 8) and 0xFF) / 127.5f - 1f
            out[2 * plane + i] = (p and 0xFF) / 127.5f - 1f
        }
        return out
    }
}

/**
 * Google SigLIP base (Apache-2.0), int8 ONNX from Xenova/siglip-base-patch16-224:
 * vision `pixel_values [1,3,224,224]` and text `input_ids [1,64]`, both → `pooler_output [1,768]`.
 * Embeddings are L2-normalised here; match quality is sigmoid(117.33·cos − 12.93).
 */
class SiglipModel(dir: File, threads: Int = 4) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val options = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(threads)
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
    }
    private val vision: OrtSession
    private val text: OrtSession
    val tokenizer: SiglipTokenizer

    init {
        // If one part fails to load, free what did load (about 100 MB each) before failing.
        var v: OrtSession? = null
        var t: OrtSession? = null
        try {
            v = env.createSession(File(dir, VISION).absolutePath, options)
            t = env.createSession(File(dir, TEXT).absolutePath, options)
            tokenizer = SiglipTokenizer(File(dir, TOKENIZER).readText())
        } catch (e: Throwable) {
            t?.close(); v?.close(); options.close()
            throw e
        }
        vision = v
        text = t
    }

    fun embedPixels(argb224: IntArray): FloatArray =
        OnnxTensor.createTensor(env, FloatBuffer.wrap(SiglipPixels.toInput(argb224)), longArrayOf(1, 3, 224, 224)).use { t ->
            vision.run(mapOf("pixel_values" to t)).use { pooled(it) }
        }

    fun embedText(query: String): FloatArray =
        OnnxTensor.createTensor(env, LongBuffer.wrap(tokenizer.encode(query)), longArrayOf(1, SiglipTokenizer.CONTEXT.toLong())).use { t ->
            text.run(mapOf("input_ids" to t)).use { pooled(it) }
        }

    private fun pooled(r: OrtSession.Result): FloatArray {
        @Suppress("UNCHECKED_CAST")
        val v = (r.get("pooler_output").get().value as Array<FloatArray>)[0]
        return Vectors.normalise(v)
    }

    override fun close() {
        vision.close()
        text.close()
        options.close()
    }

    companion object {
        const val MODEL_ID = "siglip-base"
        // File names inside the model's folder (tools/make_catalog.py).
        const val VISION = "vision_model_quantized.onnx"
        const val TEXT = "text_model_quantized.onnx"
        const val TOKENIZER = "tokenizer.json"
        /** cos where sigmoid(117.33·cos − 12.93) ≈ 0.01: below this, nothing really matches. */
        const val TEXT_FLOOR = 0.071f
        /** Results within this cos of the best (about e^4.7 in match odds). */
        const val TEXT_MARGIN = 0.04f
    }
}

/** The Android side: Bitmap in, using the shared model. */
class SiglipEncoder(private val model: SiglipModel, private val onClose: () -> Unit) : PhotoEncoder, ScoredEncoder {
    override val modelId = SiglipModel.MODEL_ID
    override val matchFloor = SiglipModel.TEXT_FLOOR
    override val matchMargin = SiglipModel.TEXT_MARGIN

    override fun embedImage(bitmap: Bitmap): FloatArray {
        // SigLIP squashes to a square (no crop); bilinear here, bicubic in the reference: small drift.
        val small = Bitmap.createScaledBitmap(bitmap, SiglipPixels.SIZE, SiglipPixels.SIZE, true)
        val px = IntArray(SiglipPixels.SIZE * SiglipPixels.SIZE)
        small.getPixels(px, 0, SiglipPixels.SIZE, 0, 0, SiglipPixels.SIZE, SiglipPixels.SIZE)
        if (small !== bitmap) small.recycle()
        return model.embedPixels(px)
    }

    override fun embedText(text: String) = model.embedText(text)
    override fun close() = onClose()
}

