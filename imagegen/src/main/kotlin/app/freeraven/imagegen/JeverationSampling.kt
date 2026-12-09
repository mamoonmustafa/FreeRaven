package app.freeraven.imagegen

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sqrt

/** Shapes of Jeveration's text-to-image path (assets/sampling.json and the ONNX graphs). */
object Jev {
    /** Image codes per picture (TA-TiTok bl128). */
    const val N_CODES = 128
    const val CODE_DIM = 64
    /** TA-TiTok codebook size. */
    const val CODEBOOK = 8192
    /** CLIP text length the decoder reads. */
    const val CLIP_LEN = 77
    /** Output side in pixels. */
    const val SIZE = 512
}

/**
 * Seeded random numbers: xoshiro128** with a SplitMix-style seeding, as in the Jeveration WebGPU demo
 * (linoyts/Jeveration-WebGPU, jeveration.js). Same seed, same picture across runs and phones; it is not
 * PyTorch's stream, so a seed does not reproduce the official PyTorch picture.
 * All state is 32-bit, as in JavaScript: Int arithmetic wraps, `ushr` is `>>>`.
 */
class JeverationRng(seed: Long) {
    private var a: Int
    private var b: Int
    private var c: Int
    private var d: Int

    init {
        var s = (seed and 0xFFFF_FFFFL).toInt().let { if (it == 0) 1 else it }
        fun next(): Int {
            s += 0x9E3779B9L.toInt()
            var z = s
            z = (z xor (z ushr 16)) * 0x85EBCA6BL.toInt()
            z = (z xor (z ushr 13)) * 0xC2B2AE35L.toInt()
            return z xor (z ushr 16)
        }
        a = next(); b = next(); c = next(); d = next()
    }

    /** Next unsigned 32-bit value, 0 until 2^32. */
    fun u32(): Long {
        val b5 = b * 5
        val r = ((b5 shl 7) or (b5 ushr 25)) * 9
        val t = b shl 9
        c = c xor a
        d = d xor b
        b = b xor c
        a = a xor d
        c = c xor t
        d = (d shl 11) or (d ushr 21)
        return r.toLong() and 0xFFFF_FFFFL
    }

    /** Uniform in (0, 1), never 0 or 1. */
    fun uniform(): Double = (u32() + 0.5) / 4294967296.0

    /** Standard normal (Box–Muller; the first uniform feeds the radius, the second the angle). */
    fun normal(): Double {
        val r = sqrt(-2.0 * ln(uniform()))
        return r * cos(2.0 * PI * uniform())
    }
}

/** Jeveration's shared random state: one 64-dim slot per image code, and the masked share t. */
class RandomState(val state: FloatArray, val t: Float)

object JeverationSampling {
    /**
     * The random state ξ (paper §3.2): each position is masked (mask embedding) with probability [maskProb] or holds a
     * uniformly random standardised code; then sqrt(1 − σ²)·v + σ·noise. Draw order matches the demo exactly: all mask
     * flags, then all codes, then one normal per element.
     */
    fun randomState(rng: JeverationRng, maskEmb: FloatArray, codebookStd: FloatArray, maskProb: Double, noise: Double): RandomState {
        require(maskEmb.size == Jev.CODE_DIM && codebookStd.size == Jev.CODEBOOK * Jev.CODE_DIM)
        val masked = BooleanArray(Jev.N_CODES) { rng.uniform() < maskProb }
        val code = IntArray(Jev.N_CODES) { (rng.u32() % Jev.CODEBOOK).toInt() }
        val keep = sqrt(1.0 - noise * noise)
        val state = FloatArray(Jev.N_CODES * Jev.CODE_DIM)
        for (i in 0 until Jev.N_CODES) for (j in 0 until Jev.CODE_DIM) {
            val v = if (masked[i]) maskEmb[j] else codebookStd[code[i] * Jev.CODE_DIM + j]
            state[i * Jev.CODE_DIM + j] = (keep * v + noise * rng.normal()).toFloat()
        }
        return RandomState(state, (masked.count { it }.toDouble() / Jev.N_CODES).toFloat())
    }

    /** Gumbel noise for all 128 × 8192 code choices; argmax(logits + noise) is one categorical draw per position. */
    fun gumbel(rng: JeverationRng): FloatArray = FloatArray(Jev.N_CODES * Jev.CODEBOOK) { (-ln(-ln(rng.uniform()))).toFloat() }

    /** logits [128 × 8192] + noise → 128 codes. With the noise fixed, a small change of the logits keeps most codes. */
    fun sampleCodes(logits: FloatArray, noise: FloatArray): LongArray {
        require(logits.size == Jev.N_CODES * Jev.CODEBOOK && noise.size == logits.size)
        return LongArray(Jev.N_CODES) { i ->
            val o = i * Jev.CODEBOOK
            var best = Double.NEGATIVE_INFINITY
            var arg = 0
            for (k in 0 until Jev.CODEBOOK) {
                val v = logits[o + k].toDouble() + noise[o + k].toDouble()
                if (v > best) { best = v; arg = k }
            }
            arg.toLong()
        }
    }

    /** Decoder output, CHW floats in [0, 1], → interleaved RGB bytes (rounded, clamped). */
    fun toRgb(chw: FloatArray, side: Int = Jev.SIZE): ByteArray {
        val plane = side * side
        require(chw.size == 3 * plane)
        val rgb = ByteArray(3 * plane)
        for (c in 0 until 3) for (i in 0 until plane) {
            // In double precision, as the demo does, so .5 cases round the same way.
            rgb[i * 3 + c] = Math.round(chw[c * plane + i].coerceIn(0f, 1f).toDouble() * 255.0).toInt().toByte()
        }
        return rgb
    }
}
