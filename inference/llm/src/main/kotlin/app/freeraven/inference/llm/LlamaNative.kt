package app.freeraven.inference.llm

/**
 * Raw JNI surface of libfreeraven_llm.so (src/main/cpp/llama_jni.cpp).
 * Use [LlamaEngine] instead; it owns threading and lifetime.
 *
 * The object is internal but its functions are public, so Kotlin does not
 * mangle their JVM names and the JNI symbols match.
 */
internal object LlamaNative {
    const val OK = 0
    const val ERR_DECODE = 2
    const val ERR_CONTEXT_FULL = 3
    const val ERR_BAD_HANDLE = 4
    /** A C++ exception was caught in native code; see [lastError]. */
    const val ERR_EXCEPTION = 5

    init {
        System.loadLibrary("freeraven_llm")
    }

    /**
     * Loads one ggml CPU backend from [nativeLibDir] and initialises llama.cpp. Idempotent.
     * [variant] (e.g. "android_armv8.2_2") is tried first; "" = FreeRaven's order, armv8.6 first.
     */
    external fun init(nativeLibDir: String, variant: String)

    /** Returns a session handle, or 0 on failure. */
    external fun load(path: String, nCtx: Int, nThreads: Int, temperature: Float): Long
    external fun contextSize(handle: Long): Int
    external fun setSystemPrompt(handle: Long, prompt: String): Int
    /** Replays an earlier "user" or "assistant" message without generating. */
    external fun appendMessage(handle: Long, role: String, text: String): Int
    /** [assistantPrefix] is written after the assistant header before generating (may be empty). */
    external fun startTurn(handle: Long, user: String, maxTokens: Int, assistantPrefix: String): Int

    /** Bytes of the next token (may split a UTF-8 character), or null when the reply is finished. */
    /** Loads the model's vision projector (mmproj); OK (0) or an error with lastError(). */
    external fun loadVision(handle: Long, path: String, nThreads: Int): Int
    /** Like startTurn(), with photos (JPEG/PNG bytes) before the text. */
    external fun startTurnImages(handle: Long, user: String, maxTokens: Int, assistantPrefix: String, images: Array<ByteArray>): Int
    external fun nextToken(handle: Long): ByteArray?
    external fun endTurn(handle: Long)

    /** Why the last reply ended: [END_EOG], [END_LENGTH], [END_CONTEXT], [END_DECODE] or 0. */
    external fun endReason(handle: Long): Int
    const val END_EOG = 1
    const val END_LENGTH = 2
    const val END_CONTEXT = 3
    const val END_DECODE = 4
    external fun free(handle: Long)
    external fun systemInfo(): String?

    /** UTF-8 message of the last native error, empty if none; reading clears it. */
    external fun lastError(): ByteArray?

    /** llama.cpp's messages since the last call, one per line, "W text" / "E text" / "I text". */
    external fun drainLog(): ByteArray?
    fun lastErrorText(): String? = lastError()?.takeIf { it.isNotEmpty() }?.toString(Charsets.UTF_8)

    /** Embedding model (separate from the chat session). Returns a handle, or 0. */
    external fun embedLoad(path: String, nThreads: Int): Long
    external fun embedDim(handle: Long): Int
    /** L2-normalised embedding, or null on failure. */
    external fun embed(handle: Long, text: String): FloatArray?
    external fun embedFree(handle: Long)

    /** Jeveration image backbone (separate from chat). Returns a handle, or 0 (reason in [lastError]). */
    external fun jevLoad(path: String, nThreads: Int, nCtx: Int, nUbatch: Int): Long
    external fun jevEmbd(handle: Long): Int
    /** Token ids of [text]: no BOS/EOS, special-token text kept as plain text. Null on failure. */
    external fun jevTokenize(handle: Long, text: String): IntArray?
    /** Stops a forward pass in progress (true); clear it (false) before the next one. */
    external fun jevAbort(handle: Long, value: Boolean)
    /**
     * One forward pass: 4 ints per entry {token, t, y, x} (token -1 = the next row of [embd]); the first [n1]
     * entries are causal, the rest non-causal. Returns their hidden states, or null (reason in [lastError]).
     */
    external fun jevForward(handle: Long, n1: Int, entries: IntArray, embd: FloatArray): FloatArray?
    external fun jevFree(handle: Long)
}
