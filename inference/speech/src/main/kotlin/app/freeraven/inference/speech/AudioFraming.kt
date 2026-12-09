package app.freeraven.inference.speech

/** PCM16 to float conversion. Pure; unit-tested. */
object Pcm16 {
    /** Converts [count] samples of [src] to floats in [-1, 1) (sample / 32768). */
    fun toFloat(src: ShortArray, count: Int = src.size): FloatArray {
        require(count in 0..src.size) { "count $count outside 0..${src.size}" }
        return FloatArray(count) { src[it] / 32768f }
    }
}

/**
 * Collects variable-sized PCM16 reads (AudioRecord returns partial counts) into
 * fixed-size float frames. Leftover samples wait for the next [push]. Pure; unit-tested.
 */
class FrameAssembler(val frameSize: Int = VoiceActivityDetector.FRAME_SAMPLES) {
    init {
        require(frameSize > 0)
    }

    private var current = FloatArray(frameSize)
    private var filled = 0

    /** Samples waiting for the next frame. */
    val pending: Int get() = filled

    /** Adds the first [count] samples of [samples] and returns every frame they complete (each a new array). */
    fun push(samples: ShortArray, count: Int = samples.size): List<FloatArray> {
        require(count in 0..samples.size) { "count $count outside 0..${samples.size}" }
        var out: MutableList<FloatArray>? = null
        for (i in 0 until count) {
            current[filled++] = samples[i] / 32768f
            if (filled == frameSize) {
                (out ?: ArrayList<FloatArray>().also { out = it }).add(current)
                current = FloatArray(frameSize)
                filled = 0
            }
        }
        return out ?: emptyList()
    }

    fun clear() {
        filled = 0
    }
}
