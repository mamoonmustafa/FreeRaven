package app.freeraven.imagegen

import app.freeraven.inference.llm.BackboneEntry
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The seeded maths against reference values (fixtures_basic.json, made by a separate JavaScript port of the
 * WebGPU demo's RNG under Node). Same seed must give the same picture on every phone and in every version.
 */
class JeverationSamplingTest {
    private val fixtures = Json.parseToJsonElement(javaClass.getResource("/jeveration/fixtures_basic.json")!!.readText()).jsonObject

    @Test fun rngMatchesTheReferenceForEverySeed() {
        for ((seed, ref) in fixtures["rng"]!!.jsonObject) {
            val o = ref.jsonObject
            val rng = JeverationRng(seed.toLong())
            assertArrayEquals("u32 seed $seed", o["u32"]!!.jsonArray.map { it.jsonPrimitive.long }.toLongArray(), LongArray(8) { rng.u32() })
            o["uniform"]!!.jsonArray.forEach { assertEquals("uniform seed $seed", it.jsonPrimitive.double, rng.uniform(), 0.0) }
            o["normal"]!!.jsonArray.forEach { assertEquals("normal seed $seed", it.jsonPrimitive.double, rng.normal(), 1e-15) }
        }
    }

    @Test fun seedZeroIsTreatedAsOneAndSeedsWrapAt32Bits() {
        assertEquals(JeverationRng(1).u32(), JeverationRng(0).u32())
        assertEquals(JeverationRng(5).u32(), JeverationRng(5 + (1L shl 32)).u32())
    }

    @Test fun uniformIsStrictlyInsideZeroAndOne() {
        val rng = JeverationRng(7)
        repeat(100_000) { val u = rng.uniform(); assertTrue(u > 0.0 && u < 1.0) }
    }

    @Test fun randomStateMasksAboutRhoAndKeepsUnitScale() {
        val maskEmb = FloatArray(Jev.CODE_DIM) { 0.5f }
        val codebook = FloatArray(Jev.CODEBOOK * Jev.CODE_DIM) { (it % 7 - 3) / 3f }
        val s = JeverationSampling.randomState(JeverationRng(42), maskEmb, codebook, 0.6, 0.1)
        assertEquals(Jev.N_CODES * Jev.CODE_DIM, s.state.size)
        assertTrue("t = ${s.t}", s.t in 0.45f..0.75f)
        // Masked rows are sqrt(1 - 0.01) * 0.5 plus small noise.
        val masked = (0 until Jev.N_CODES).count { i -> (0 until Jev.CODE_DIM).all { j -> kotlin.math.abs(s.state[i * 64 + j] - 0.4975f) < 0.6f } }
        assertTrue(masked >= (s.t * Jev.N_CODES).toInt())
        // Same seed, same state.
        assertArrayEquals(s.state, JeverationSampling.randomState(JeverationRng(42), maskEmb, codebook, 0.6, 0.1).state, 0f)
    }

    @Test fun sampleCodesIsArgmaxOfLogitsPlusNoise() {
        val logits = FloatArray(Jev.N_CODES * Jev.CODEBOOK)
        val noise = FloatArray(logits.size)
        for (i in 0 until Jev.N_CODES) logits[i * Jev.CODEBOOK + (i * 37) % Jev.CODEBOOK] = 5f
        noise[3 * Jev.CODEBOOK + 9] = 6f // noise can win
        val codes = JeverationSampling.sampleCodes(logits, noise)
        assertEquals((0 * 37).toLong(), codes[0])
        assertEquals(9L, codes[3])
        assertEquals((100 * 37 % Jev.CODEBOOK).toLong(), codes[100])
    }

    @Test fun gumbelSamplingFollowsTheDistribution() {
        // Two codes with probabilities 0.8 / 0.2 (the rest effectively zero) at every position.
        val logits = FloatArray(Jev.N_CODES * Jev.CODEBOOK) { -1e4f }
        for (i in 0 until Jev.N_CODES) { logits[i * Jev.CODEBOOK] = kotlin.math.ln(0.8f); logits[i * Jev.CODEBOOK + 1] = kotlin.math.ln(0.2f) }
        var ones = 0
        for (seed in 1L..40L) ones += JeverationSampling.sampleCodes(logits, JeverationSampling.gumbel(JeverationRng(seed))).count { it == 1L }
        val share = ones / (40.0 * Jev.N_CODES)
        assertTrue("share of the 0.2 code: $share", share in 0.17..0.23)
    }

    @Test fun rgbIsRoundedClampedAndInterleaved() {
        val plane = 4
        val chw = floatArrayOf(0f, 1f, 0.5f, 2f, /*G*/ -1f, 0.25f, 0.998f, 0.002f, /*B*/ 0.1f, 0.2f, 0.3f, Float.NaN)
        val rgb = JeverationSampling.toRgb(chw, side = 2).map { it.toInt() and 0xFF }
        assertEquals(3 * plane, rgb.size)
        assertEquals(listOf(0, 0, 26), rgb.subList(0, 3))
        assertEquals(listOf(255, 64, 51), rgb.subList(3, 6))
        assertEquals(listOf(128, 254, 77), rgb.subList(6, 9))
        assertEquals(listOf(255, 1, 0), rgb.subList(9, 12))
    }

    @Test fun backboneEntriesUseTextPositionsOnAllAxes() {
        val prefix = JeverationPipeline.prefixEntries(intArrayOf(10, 11, 12))
        assertEquals(BackboneEntry(11, 1, 1, 1), prefix[1])
        val block = JeverationPipeline.decisionEntries(3)
        assertEquals(Jev.N_CODES, block.size)
        assertEquals(BackboneEntry(BackboneEntry.EMBEDDING, 3, 3, 3), block.first())
        assertEquals(BackboneEntry(BackboneEntry.EMBEDDING, 130, 130, 130), block.last())
    }

    @Test fun promptTemplateCutsThePromptAt128Tokens() {
        val t = PromptTemplate.parse("""{"head_ids": [1, 2], "tail_ids": [9], "max_prompt_tokens": 128, "pad_id": 0}""")
        assertArrayEquals(intArrayOf(1, 2, 5, 6, 9), t.ids(intArrayOf(5, 6)))
        assertEquals(2 + 128 + 1, t.ids(IntArray(300) { 7 }).size)
    }
}
