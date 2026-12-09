package app.freeraven.inference.speech

/**
 * Raw JNI surface of libfreeraven_speech.so (src/main/cpp/whisper_jni.cpp).
 * Use [WhisperSpeechToText] instead; it owns threading and lifetime.
 *
 * The object is internal but its functions are public, so Kotlin does not
 * mangle their JVM names and the JNI symbols match.
 */
internal object WhisperNative {
    const val OK = 0
    const val ERR_BAD_HANDLE = -100
    const val ERR_BAD_LANGUAGE = -101
    const val ERR_NO_AUDIO = -102

    init {
        System.loadLibrary("freeraven_speech")
    }

    /** Loads a whisper.cpp GGML model. Returns a session handle, or 0 on failure. */
    external fun load(path: String): Long
    external fun free(handle: Long)
    external fun isMultilingual(handle: Long): Boolean

    /** Clears a pending [abort]. */
    external fun resetAbort(handle: Long)

    /** Thread-safe: makes a running [transcribe] return early (non-zero) at its next encoder/decoder step. */
    external fun abort(handle: Long)

    /** Runs whisper_full on 16 kHz mono PCM. Returns [OK] or a negative error code. */
    external fun transcribe(handle: Long, pcm: FloatArray, language: String, threads: Int): Int
    external fun segmentCount(handle: Long): Int

    /** Segment start, in centiseconds. */
    external fun segmentStart(handle: Long, index: Int): Long

    /** Segment end, in centiseconds. */
    external fun segmentEnd(handle: Long, index: Int): Long

    /** Segment text as UTF-8 bytes. */
    external fun segmentText(handle: Long, index: Int): ByteArray
    external fun systemInfo(): String

    /** whisper.cpp's messages since the last call, one per line ("W text"). */
    external fun drainLog(): ByteArray?

    /** The last native error (and clears it); empty if none. */
    external fun lastError(): ByteArray?
    fun lastErrorText(): String? = lastError()?.takeIf { it.isNotEmpty() }?.toString(Charsets.UTF_8)

    /** Moves whisper.cpp's messages into FreeRaven's log (Settings -> Logs). */
    fun drainToAppLog() {
        val text = runCatching { drainLog()?.toString(Charsets.UTF_8) }.getOrNull() ?: return
        for (line in text.lineSequence()) {
            if (line.length < 3) continue
            val msg = line.substring(2).trim()
            when (line[0]) {
                'E' -> app.freeraven.core.data.log.AppLog.e("whisper", msg)
                'W' -> app.freeraven.core.data.log.AppLog.w("whisper", msg)
                else -> app.freeraven.core.data.log.AppLog.d("whisper", msg)
            }
        }
    }
}
