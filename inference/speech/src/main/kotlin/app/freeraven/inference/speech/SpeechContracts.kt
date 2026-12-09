package app.freeraven.inference.speech

import kotlinx.coroutines.flow.Flow

// Public contract of the :inference:speech module. The voice
// layer and the orchestrator are written against exactly these types. Implementations
// may add classes, but these signatures must not change without updating callers.

/** 16 kHz mono audio as floats in [-1, 1]. */
const val SAMPLE_RATE = 16_000

data class TranscriptSegment(val startMs: Long, val endMs: Long, val text: String)

data class Transcript(val text: String, val segments: List<TranscriptSegment>, val durationMs: Long)

/** On-device speech recognition (whisper.cpp, GGML .bin models from the catalog). */
interface SpeechToText {
    val isLoaded: Boolean
    /** Loads a whisper.cpp model file (e.g. ggml-small.en.bin). */
    suspend fun load(modelPath: String, threads: Int = 4)
    /** Transcribes a whole utterance. Cancelling the caller aborts transcription. */
    suspend fun transcribe(pcm: FloatArray, language: String = "en"): Transcript
    suspend fun unload()
}

/** Speech start/stop detection (Silero VAD, ONNX). Frames are [FRAME_SAMPLES] long. */
interface VoiceActivityDetector {
    val isLoaded: Boolean
    suspend fun load(modelPath: String)
    /** Probability (0..1) that [frame] contains speech. Stateful: call [reset] between utterances. */
    fun speechProbability(frame: FloatArray): Float
    fun reset()
    fun close()

    companion object {
        /** Silero VAD frame size at 16 kHz. */
        const val FRAME_SAMPLES = 512
    }
}

/** Microphone capture. Needs RECORD_AUDIO. Emits frames of [VoiceActivityDetector.FRAME_SAMPLES]. */
interface AudioCapture {
    /** Cold flow: collecting starts the microphone, cancelling stops it. */
    fun frames(): Flow<FloatArray>
}

data class Voice(val id: String, val name: String, val locale: String)

/** Speaking replies aloud. Phase 5 starts with Android's TextToSpeech; Kokoro may replace it later. */
interface TextToSpeech {
    suspend fun voices(): List<Voice>
    /** Suspends until the text has been spoken or [stop] is called. */
    suspend fun speak(text: String, voiceId: String? = null)
    fun stop()
    fun shutdown()
}
