package app.freeraven.voice

import app.freeraven.core.data.log.AppLog
import app.freeraven.core.model.ModelRepository
import app.freeraven.inference.speech.AndroidAudioCapture
import app.freeraven.inference.speech.AndroidTts
import app.freeraven.inference.speech.SileroVad
import app.freeraven.inference.speech.UtteranceSegmenter
import app.freeraven.inference.speech.WhisperSpeechToText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.sqrt

class VoiceException(message: String) : Exception(message)

/**
 * Push-to-talk: listens for one spoken message and turns it into text, all on the phone
 * (Silero VAD finds where speech starts and ends, whisper.cpp transcribes). The models load
 * on first use and are freed [IDLE_MS] after the last use.
 */
@Singleton
class VoiceInput @Inject constructor(
    private val stt: WhisperSpeechToText,
    private val vad: SileroVad,
    private val capture: AndroidAudioCapture,
    private val models: ModelRepository,
) {
    sealed interface State {
        data object Idle : State
        data object Loading : State
        /** [level] 0..1 (microphone loudness); [hearing] = speech detected. */
        data class Listening(val level: Float, val hearing: Boolean) : State
        data object Transcribing : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state

    private val lock = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var unloadJob: Job? = null
    @Volatile private var finishNow = false

    /** Ends the current listening now and transcribes what was said so far. */
    fun finish() { finishNow = true }

    /**
     * Listens until the speaker pauses (or [finish]) and returns the text; null if nothing was
     * said within [waitMs]. Cancelling stops the microphone.
     */
    suspend fun listenOnce(waitMs: Long = 10_000): String? = lock.withLock {
        unloadJob?.cancel()
        finishNow = false
        try {
            ensureModels()
            val segmenter = UtteranceSegmenter()
            vad.reset()
            val started = System.currentTimeMillis()
            var heardAny = false
            var utterance: app.freeraven.inference.speech.Utterance? = null
            AppLog.i("Voice", "Listening")
            _state.value = State.Listening(0f, false)
            withContext(Dispatchers.Default) {
                capture.frames().first { frame ->
                    val p = vad.speechProbability(frame)
                    val u = segmenter.accept(frame, p)
                    heardAny = heardAny || segmenter.isSpeaking
                    _state.value = State.Listening(level(frame), segmenter.isSpeaking)
                    when {
                        u != null -> { utterance = u; true }
                        finishNow -> { utterance = segmenter.flush(); true }
                        !heardAny && System.currentTimeMillis() - started > waitMs -> true
                        else -> false
                    }
                }
            }
            val u = utterance
            if (u == null) {
                AppLog.i("Voice", "Nothing was said")
                return@withLock null
            }
            _state.value = State.Transcribing
            val t0 = System.currentTimeMillis()
            val text = stt.transcribe(u.pcm).text.trim()
            AppLog.i("Voice", "Heard ${u.durationMs} ms of speech, transcribed in ${System.currentTimeMillis() - t0} ms: ${text.length} characters")
            text.takeIf { it.isNotBlank() && !isNoise(it) }
        } finally {
            _state.value = State.Idle
            unloadJob = scope.launch {
                delay(IDLE_MS)
                lock.withLock { stt.unload(); AppLog.i("Voice", "Speech model freed") }
            }
        }
    }

    /** Loads the speech and voice-detection models (also used by Engine test). */
    suspend fun ensureModels() {
        val whisper = whisperModel() ?: throw VoiceException("Download a speech model first: Settings → Models → Whisper small.en.")
        val vadFile = models.installedDir(VAD_ID)?.listFiles()?.firstOrNull { it.name.endsWith(".onnx") }
            ?: throw VoiceException("Download “Silero VAD” in Settings → Models → Helpers (2 MB).")
        if (stt.loadedPath != whisper.absolutePath || !vad.isLoaded) _state.value = State.Loading
        if (stt.loadedPath != whisper.absolutePath) stt.load(whisper.absolutePath)
        if (!vad.isLoaded) vad.load(vadFile.absolutePath)
    }

    /** The best installed whisper model: small.en, then base.en, then large-v3-turbo. */
    suspend fun whisperModel(): File? {
        for (id in WHISPER_PREFERENCE) {
            models.installedDir(id)?.listFiles()?.firstOrNull { it.name.endsWith(".bin") }?.let { return it }
        }
        return null
    }

    private fun level(frame: FloatArray): Float {
        var s = 0.0
        for (x in frame) s += x * x
        return (sqrt(s / frame.size) * 6).toFloat().coerceIn(0f, 1f)
    }

    /** whisper writes these for silence or noise; they are not a message. */
    private fun isNoise(text: String): Boolean =
        text.trim('.', ' ', '!').lowercase() in setOf("", "you", "thank you", "thanks for watching") ||
            text.startsWith("[") && text.endsWith("]") || text.startsWith("(") && text.endsWith(")")

    companion object {
        const val VAD_ID = "silero-vad"
        val WHISPER_PREFERENCE = listOf("whisper-small-en", "whisper-base-en", "whisper-large-v3-turbo")
        private const val IDLE_MS = 120_000L
    }
}

/**
 * Reads a reply aloud while it is still being written: each complete sentence is queued as
 * soon as it appears, the rest when the reply ends. Uses the phone's offline voices.
 */
@Singleton
class ReplySpeaker @Inject constructor(private val tts: AndroidTts) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var queue = Channel<Pair<String, String?>>(Channel.UNLIMITED)
    private var worker: Job? = null
    private var currentId: String? = null
    private var spokenUpTo = 0

    private val _speaking = MutableStateFlow(false)
    val speaking: StateFlow<Boolean> = _speaking

    /** New text for reply [messageId]; [done] when the reply is complete. [voiceId] null = default voice. */
    @Synchronized
    fun update(messageId: String, text: String, done: Boolean, voiceId: String? = null) {
        if (messageId != currentId) {
            currentId = messageId
            spokenUpTo = 0
        }
        if (spokenUpTo > text.length) spokenUpTo = 0 // the text was replaced (e.g. a retry)
        val end = if (done) text.length else SpeechText.lastSentenceEnd(text, spokenUpTo)
        if (end <= spokenUpTo) return
        val piece = SpeechText.clean(text.substring(spokenUpTo, end))
        spokenUpTo = end
        if (piece.isNotBlank()) enqueue(piece, voiceId)
    }

    /** Speaks [text] now (after anything queued). */
    fun say(text: String, voiceId: String? = null) = SpeechText.clean(text).takeIf { it.isNotBlank() }?.let { enqueue(it, voiceId) }

    private fun enqueue(text: String, voiceId: String?) {
        queue.trySend(text to voiceId)
        if (worker?.isActive != true) worker = scope.launch {
            for ((t, v) in queue) {
                _speaking.value = true
                runCatching { tts.speak(t, v) }.onFailure { AppLog.w("Voice", "Could not speak: ${it.message}") }
                if (queue.isEmpty) _speaking.value = false
            }
        }
    }

    /** Stops speaking and forgets anything queued (e.g. the user starts talking). */
    @Synchronized
    fun stop() {
        worker?.cancel()
        worker = null
        queue.close()
        queue = Channel(Channel.UNLIMITED)
        tts.stop()
        _speaking.value = false
        currentId = null
        spokenUpTo = 0
    }
}
