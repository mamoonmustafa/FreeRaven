package app.freeraven.inference.speech

import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/**
 * Runs the real Silero VAD v5 model (src/test/resources/silero_vad.onnx, onnx-community/silero-vad
 * at e71cae9, SHA-256 a4a068cd…5808) on the desktop ONNX Runtime.
 */
class SileroVadTest {
    private val vad = SileroVad()
    private val n = VoiceActivityDetector.FRAME_SAMPLES

    @Before
    fun setUp() = runTest {
        val url = requireNotNull(javaClass.classLoader!!.getResource("silero_vad.onnx")) { "model missing" }
        vad.load(File(url.toURI()).path)
    }

    @After
    fun tearDown() = vad.close()

    @Test
    fun loads() {
        assertTrue(vad.isLoaded)
    }

    @Test
    fun silenceIsNotSpeech() {
        val probs = List(30) { vad.speechProbability(FloatArray(n)) }
        probs.forEach { assertTrue("p=$it", it in 0f..0.1f) }
    }

    @Test
    fun quietNoiseIsNotSpeech() {
        val rnd = Random(42)
        val probs = List(30) { vad.speechProbability(FloatArray(n) { (rnd.nextFloat() - 0.5f) * 0.002f }) }
        assertTrue("max=${probs.max()}", probs.max() < 0.2f)
    }

    @Test
    fun resetMakesRunsReproducible() {
        val frames = syntheticFrames(20)
        val first = frames.map { vad.speechProbability(it) }.toFloatArray()
        vad.reset()
        val second = frames.map { vad.speechProbability(it) }.toFloatArray()
        assertArrayEquals(first, second, 0f)
    }

    @Test
    fun stateCarriesBetweenFrames() {
        // The same frame scores differently after a history of loud audio than from a fresh state.
        val probe = syntheticFrames(1).single()
        val fresh = vad.speechProbability(probe)
        vad.reset()
        syntheticFrames(20, seed = 7).forEach { vad.speechProbability(it) }
        val afterHistory = vad.speechProbability(probe)
        assertTrue("fresh=$fresh after=$afterHistory", fresh != afterHistory)
    }

    @Test(expected = IllegalArgumentException::class)
    fun wrongFrameLengthThrows() {
        vad.speechProbability(FloatArray(480))
    }

    @Test
    fun closeUnloads() {
        vad.close()
        assertFalse(vad.isLoaded)
    }

    @Test
    fun rejectsMissingModel() = runTest {
        val other = SileroVad()
        val e = runCatching { other.load("does/not/exist.onnx") }.exceptionOrNull()
        assertEquals(SpeechException::class, e!!::class)
    }

    /** A harmonic-rich, amplitude-modulated tone: loud, non-stationary input for state tests. */
    private fun syntheticFrames(count: Int, seed: Int = 1): List<FloatArray> {
        val rnd = Random(seed)
        var t = 0
        return List(count) {
            FloatArray(n) {
                val s = t++ / SAMPLE_RATE.toDouble()
                val env = 0.5 + 0.5 * sin(2 * PI * 4 * s)
                val f0 = 140.0
                val v = (1..6).sumOf { h -> sin(2 * PI * f0 * h * s) / h } * env * 0.3 + (rnd.nextDouble() - 0.5) * 0.02
                v.toFloat()
            }
        }
    }
}
