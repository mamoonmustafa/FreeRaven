package app.freeraven.inference.speech

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Silero VAD v5 (ONNX, `onnx-community/silero-vad` model.onnx) on ONNX Runtime.
 *
 * Model signature (read from the model file):
 * - `input`  float [batch, samples]: 64 samples of context from the previous call + the 512-sample frame
 * - `state`  float [2, batch, 128]: recurrent state, fed back from `stateN`
 * - `sr`     int64 scalar: sample rate (16000)
 * - outputs `output` float [batch, 1] (speech probability) and `stateN`.
 *
 * Mirrors silero-vad's own Python OnnxWrapper: the last 64 samples of each input are
 * kept as context for the next frame, and [reset] clears both context and state.
 * Not thread-safe across concurrent callers of one instance; calls are serialised
 * with a lock so a stray [reset] cannot interleave with a frame.
 */
@Singleton
class SileroVad @Inject constructor() : VoiceActivityDetector {
    private val lock = Any()
    private var env: OrtEnvironment? = null
    private var session: OrtSession? = null

    private val state = FloatArray(STATE_SIZE)
    private val input = FloatArray(CONTEXT_SAMPLES + VoiceActivityDetector.FRAME_SAMPLES)

    override val isLoaded: Boolean get() = synchronized(lock) { session != null }

    override suspend fun load(modelPath: String) = withContext(Dispatchers.IO) {
        if (!File(modelPath).isFile) throw SpeechException("VAD model not found: $modelPath")
        val environment = OrtEnvironment.getEnvironment()
        val options = OrtSession.SessionOptions().apply {
            // A 2 MB model on 32 ms frames: one thread is fastest and leaves cores for whisper.
            setIntraOpNumThreads(1)
            setInterOpNumThreads(1)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }
        val newSession = options.use { environment.createSession(modelPath, it) }
        val missing = REQUIRED_INPUTS - newSession.inputNames
        if (missing.isNotEmpty() || OUTPUT_PROB !in newSession.outputNames || OUTPUT_STATE !in newSession.outputNames) {
            newSession.close()
            throw SpeechException("Not a Silero VAD v5 model (inputs ${newSession.inputNames}, outputs ${newSession.outputNames})")
        }
        synchronized(lock) {
            session?.close()
            session = newSession
            env = environment
            resetLocked()
        }
    }

    override fun speechProbability(frame: FloatArray): Float {
        require(frame.size == VoiceActivityDetector.FRAME_SAMPLES) {
            "Silero VAD needs ${VoiceActivityDetector.FRAME_SAMPLES}-sample frames, got ${frame.size}"
        }
        synchronized(lock) {
            val s = session ?: throw IllegalStateException("VAD model not loaded")
            val e = env!!
            // input = [context (64) | frame (512)]; the context is already in place.
            frame.copyInto(input, CONTEXT_SAMPLES)
            OnnxTensor.createTensor(e, FloatBuffer.wrap(input), longArrayOf(1, input.size.toLong())).use { inputTensor ->
                OnnxTensor.createTensor(e, FloatBuffer.wrap(state), STATE_SHAPE).use { stateTensor ->
                    OnnxTensor.createTensor(e, LongBuffer.wrap(longArrayOf(SAMPLE_RATE.toLong())), LongArray(0)).use { srTensor ->
                        s.run(mapOf(INPUT_AUDIO to inputTensor, INPUT_STATE to stateTensor, INPUT_SR to srTensor)).use { result ->
                            val prob = (result.get(OUTPUT_PROB).get() as OnnxTensor).floatBuffer.get(0)
                            (result.get(OUTPUT_STATE).get() as OnnxTensor).floatBuffer.get(state)
                            // Next frame's context: the last 64 samples of this input.
                            input.copyInto(input, 0, input.size - CONTEXT_SAMPLES, input.size)
                            return prob
                        }
                    }
                }
            }
        }
    }

    override fun reset() = synchronized(lock) { resetLocked() }

    override fun close() = synchronized(lock) {
        session?.close()
        session = null
        env = null
    }

    private fun resetLocked() {
        state.fill(0f)
        input.fill(0f)
    }

    private companion object {
        const val CONTEXT_SAMPLES = 64
        const val STATE_SIZE = 2 * 1 * 128
        val STATE_SHAPE = longArrayOf(2, 1, 128)
        const val INPUT_AUDIO = "input"
        const val INPUT_STATE = "state"
        const val INPUT_SR = "sr"
        const val OUTPUT_PROB = "output"
        const val OUTPUT_STATE = "stateN"
        val REQUIRED_INPUTS = setOf(INPUT_AUDIO, INPUT_STATE, INPUT_SR)
    }
}
