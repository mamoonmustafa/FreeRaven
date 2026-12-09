package app.freeraven.imagegen

import app.freeraven.inference.llm.BackboneEntry

/** The backbone pass, abstracted so the pipeline runs on the PC in tests (llama.cpp on the phone). */
interface ImageBackbone {
    suspend fun tokenize(text: String): IntArray
    /** [prefix] causal, then [block] non-causal; [embd] rows for the embedding entries. Returns [block]'s hidden states. */
    suspend fun forward(prefix: List<BackboneEntry>, block: List<BackboneEntry>, embd: FloatArray): FloatArray
}

/** How long each stage took, in milliseconds. */
data class ImageTimings(val seedMs: Long = 0, val backboneMs: Long = 0, val headMs: Long = 0, val sampleMs: Long = 0,
                        val decodeMs: Long = 0, val totalMs: Long = 0) {
    override fun toString() = "backbone ${backboneMs} ms · head ${headMs} ms · decode ${decodeMs} ms · total ${totalMs} ms"
}

class ImageResult(val rgb: ByteArray, val codes: LongArray, val seed: Long, val timings: ImageTimings)

/**
 * Jeveration text-to-image (arXiv 2611.24738), as the official pipeline and the WebGPU demo run it:
 * prompt → chat-template token ids; seed → random state → 128 decision-token embeddings; ONE backbone pass
 * (prompt causal, decision tokens bidirectional) → final hidden states → image head → 128 × 8192 code logits →
 * all 128 codes sampled at once (Gumbel-max) → TA-TiTok decoder with CLIP text features → 512 × 512 RGB.
 *
 * Everything a seed decides (random state, decision embeddings, sampling noise) is computed once and reused while
 * only the prompt changes, so editing a prompt with the same seed changes the picture smoothly.
 */
class JeverationPipeline(private val model: JeverationModel, private val backbone: ImageBackbone) {
    private class SeedCache(val seed: Long, val state: RandomState, val noise: FloatArray, val tail: FloatArray)
    private var cached: SeedCache? = null

    private fun seedCache(seed: Long): SeedCache = cached?.takeIf { it.seed == seed } ?: run {
        val rng = JeverationRng(seed)
        val state = JeverationSampling.randomState(rng, model.maskEmb, model.codebookStd, model.maskProb, model.stateNoise)
        val noise = JeverationSampling.gumbel(rng)
        SeedCache(seed, state, noise, model.decisionTail(state)).also { cached = it }
    }

    /** Backbone token ids for [prompt]: chat head + prompt (at most 128 tokens) + chat tail. */
    suspend fun promptIds(prompt: String): IntArray = model.template.ids(backbone.tokenize(prompt))

    suspend fun generate(prompt: String, seed: Long, onStage: (Stage) -> Unit = {}): ImageResult {
        val t0 = System.currentTimeMillis()
        onStage(Stage.PREPARING)
        val c = seedCache(seed)
        val ids = promptIds(prompt)
        val tSeed = System.currentTimeMillis()

        onStage(Stage.THINKING)
        val hidden = backbone.forward(prefixEntries(ids), decisionEntries(ids.size), c.tail)
        val tBackbone = System.currentTimeMillis()

        val logits = model.logits(hidden, c.state)
        val tHead = System.currentTimeMillis()
        val codes = JeverationSampling.sampleCodes(logits, c.noise)
        val tSample = System.currentTimeMillis()

        onStage(Stage.DRAWING)
        val image = model.decode(codes, model.textGuidance(prompt))
        val rgb = JeverationSampling.toRgb(image)
        val tEnd = System.currentTimeMillis()
        return ImageResult(rgb, codes, seed, ImageTimings(tSeed - t0, tBackbone - tSeed, tHead - tBackbone, tSample - tHead, tEnd - tSample, tEnd - t0))
    }

    enum class Stage { PREPARING, THINKING, DRAWING }

    companion object {
        /** Text tokens get the same position on all three rotary axes (t, y, x). */
        fun prefixEntries(ids: IntArray): List<BackboneEntry> = ids.mapIndexed { i, id -> BackboneEntry(id, i) }

        /** The 128 decision tokens follow the prompt as embedding rows, with text-like positions. */
        fun decisionEntries(promptLength: Int): List<BackboneEntry> =
            List(Jev.N_CODES) { i -> BackboneEntry(BackboneEntry.EMBEDDING, promptLength + i) }
    }
}
