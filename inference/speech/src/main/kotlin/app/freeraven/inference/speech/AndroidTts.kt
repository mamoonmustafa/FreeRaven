package app.freeraven.inference.speech

import android.content.Context
import android.speech.tts.UtteranceProgressListener
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import android.speech.tts.TextToSpeech as AndroidTextToSpeech

/**
 * [TextToSpeech] on Android's platform engine (android.speech.tts.TextToSpeech).
 *
 * The engine is bound lazily on first use (not in the Hilt constructor) and again
 * after [shutdown]. [speak] queues behind earlier speech, splits text longer than the
 * engine's input limit, and suspends until the last piece is spoken; [stop], an engine
 * error or cancelling the caller end it early (cancelling also stops the engine).
 * Device-only (not unit-tested).
 */
@Singleton
class AndroidTts @Inject constructor(
    @ApplicationContext private val context: Context,
) : TextToSpeech {
    private val lock = Any()
    private var engine: CompletableDeferred<AndroidTextToSpeech>? = null
    private var instance: AndroidTextToSpeech? = null

    /** Utterance id -> completion; completed with true when done, false when stopped or failed. */
    private val pending = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    private val ids = AtomicLong()

    /** Offline voices only: a network voice would send reply text to the engine's cloud. */
    override suspend fun voices(): List<Voice> {
        val tts = engine()
        return withContext(Dispatchers.Main) {
            offline(tts)
                .sortedWith(compareBy({ it.locale.toLanguageTag() }, { -it.quality }, { it.name }))
                .map { Voice(id = it.name, name = it.name, locale = it.locale.toLanguageTag()) }
        }
    }

    private fun offline(tts: AndroidTextToSpeech): List<android.speech.tts.Voice> = tts.voices.orEmpty().filter {
        !it.isNetworkConnectionRequired && AndroidTextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features
    }

    /** The voice to use: the requested one if it is offline, else the best offline voice in the phone's language. */
    private fun chooseVoice(tts: AndroidTextToSpeech, voiceId: String?): android.speech.tts.Voice? {
        val voices = offline(tts)
        voiceId?.let { id -> voices.firstOrNull { it.name == id }?.let { return it } }
        tts.voice?.takeIf { v -> voices.any { it.name == v.name } }?.let { return it }
        val lang = java.util.Locale.getDefault().language
        return voices.filter { it.locale.language == lang }.maxByOrNull { it.quality }
            ?: voices.filter { it.locale.language == "en" }.maxByOrNull { it.quality }
    }

    override suspend fun speak(text: String, voiceId: String?) {
        val pieces = TtsChunker.split(text, AndroidTextToSpeech.getMaxSpeechInputLength())
        if (pieces.isEmpty()) return
        val tts = engine()
        val focus = withContext(Dispatchers.Main) {
            chooseVoice(tts, voiceId)?.let { if (it != tts.voice) tts.setVoice(it) }
            requestFocus()
        }
        val batch = ids.incrementAndGet()
        val waits = pieces.indices.map { i -> "fr-$batch-$i" to CompletableDeferred<Boolean>() }
        waits.forEach { (id, d) -> pending[id] = d }
        try {
            pieces.forEachIndexed { i, piece ->
                val id = waits[i].first
                if (tts.speak(piece, AndroidTextToSpeech.QUEUE_ADD, null, id) != AndroidTextToSpeech.SUCCESS) {
                    throw SpeechException("TextToSpeech.speak failed")
                }
            }
            // Pieces finish in order; a stop or error completes the rest with false.
            for ((_, d) in waits) if (!d.await()) break
        } catch (e: CancellationException) {
            tts.stop()
            throw e
        } finally {
            waits.forEach { (id, _) -> pending.remove(id) }
            focus?.let { f -> runCatching { audio.abandonAudioFocusRequest(f) } }
        }
    }

    private val audio by lazy { context.getSystemService(android.media.AudioManager::class.java) }
    private val attributes = android.media.AudioAttributes.Builder()
        .setUsage(android.media.AudioAttributes.USAGE_ASSISTANT)
        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    /** Lowers other audio (music) while Raven speaks. */
    private fun requestFocus(): android.media.AudioFocusRequest? = runCatching {
        android.media.AudioFocusRequest.Builder(android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attributes).build().also { audio.requestAudioFocus(it) }
    }.getOrNull()

    override fun stop() {
        synchronized(lock) { instance }?.stop()
        completeAll()
    }

    override fun shutdown() {
        val tts = synchronized(lock) {
            val t = instance
            instance = null
            engine?.completeExceptionally(SpeechException("TextToSpeech was shut down"))
            engine = null
            t
        }
        tts?.shutdown()
        completeAll()
    }

    private fun completeAll() {
        pending.values.forEach { it.complete(false) }
    }

    private suspend fun engine(): AndroidTextToSpeech {
        val deferred: CompletableDeferred<AndroidTextToSpeech>
        val create: Boolean
        synchronized(lock) {
            val existing = engine
            if (existing != null) {
                deferred = existing
                create = false
            } else {
                deferred = CompletableDeferred()
                engine = deferred
                create = true
            }
        }
        if (create) {
            withContext(Dispatchers.Main) {
                var created: AndroidTextToSpeech? = null
                // The init callback arrives later on the main thread (or synchronously,
                // with an error, if no engine can be bound).
                created = AndroidTextToSpeech(context) { status -> onInit(deferred, created, status) }
                synchronized(lock) { if (engine === deferred) instance = created }
            }
        }
        // An engine that binds but never reports ready must not hang speech forever.
        return kotlinx.coroutines.withTimeoutOrNull(8_000) { deferred.await() }
            ?: throw SpeechException("The phone's text-to-speech engine did not start. Check Settings > Text-to-speech output.")
    }

    private fun onInit(deferred: CompletableDeferred<AndroidTextToSpeech>, tts: AndroidTextToSpeech?, status: Int) {
        val current = synchronized(lock) { engine === deferred }
        if (status == AndroidTextToSpeech.SUCCESS && tts != null && current) {
            tts.setOnUtteranceProgressListener(listener)
            tts.setAudioAttributes(attributes)
            deferred.complete(tts)
            return
        }
        tts?.shutdown()
        synchronized(lock) {
            if (engine === deferred) {
                engine = null
                instance = null
            }
        }
        val reason = if (current) "TextToSpeech init failed ($status)" else "TextToSpeech was shut down"
        deferred.completeExceptionally(SpeechException(reason))
    }

    private val listener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) = Unit

        override fun onDone(utteranceId: String?) {
            utteranceId?.let { pending[it]?.complete(true) }
        }

        override fun onStop(utteranceId: String?, interrupted: Boolean) {
            completeAll()
        }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) {
            utteranceId?.let { pending[it]?.complete(false) }
        }

        override fun onError(utteranceId: String?, errorCode: Int) {
            utteranceId?.let { pending[it]?.complete(false) }
        }
    }
}
