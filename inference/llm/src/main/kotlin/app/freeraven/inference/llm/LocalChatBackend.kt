package app.freeraven.inference.llm

import app.freeraven.core.data.log.AppLog
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import app.freeraven.core.model.ModelRepository
import app.freeraven.core.model.chat.ChatBackend
import app.freeraven.core.model.chat.ChatBackendException
import app.freeraven.core.model.chat.ChatEvent
import app.freeraven.core.model.chat.ChatRequest
import app.freeraven.core.model.chat.ChatTurn
import app.freeraven.core.model.chat.FinishReason
import app.freeraven.core.model.chat.ModelRef
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Chat replies from the on-device model.
 *
 * llama.cpp keeps one conversation in memory. When the next request simply
 * continues that conversation, only the new user message is processed; after
 * switching chats, regenerating or editing, the history is replayed
 * ([ReplayPlan]). Only the newest turns that fit the context window are sent;
 * proper summarising of older turns is Phase 2.
 */
@Singleton
class LocalChatBackend @Inject constructor(
    private val engine: LlamaEngine,
    private val models: ModelRepository,
    private val settings: app.freeraven.core.data.SettingsRepository,
    private val tuning: ThreadTuning,
) : ChatBackend {
    private val lock = Mutex()
    private var fed: ReplayPlan.Fed? = null
    private var loadedCtx = 0
    private var loadedThreads = 0
    /** Other big models (the image generator) to free before a chat model loads. Run with [lock] held. */
    private val freeBeforeLoad = java.util.concurrent.CopyOnWriteArrayList<suspend () -> Unit>()

    override fun handles(modelRef: String) = ModelRef.isLocal(modelRef)

    /** Registers a model that must leave memory before a chat model loads (one big model in RAM at a time). */
    fun freeBeforeLoading(release: suspend () -> Unit) { freeBeforeLoad += release }

    /**
     * Runs [block] with the chat model out of memory and no on-device reply running, so another big model (the
     * image generator) can use the RAM. The next chat message loads the chat model again and re-reads the chat.
     * Lock order is always chat → other model, never the reverse.
     */
    suspend fun <T> withChatUnloaded(block: suspend () -> T): T = lock.withLock {
        if (engine.isLoaded) {
            AppLog.i("Model", "Freeing the chat model for another model")
            fed = null
            loadedCtx = 0
            loadedThreads = 0
            withContext(NonCancellable) { engine.unload() }
        }
        block()
    }

    private suspend fun freeOthersLocked() {
        for (release in freeBeforeLoad) runCatching { release() }.onFailure { AppLog.e("Model", "Could not free another model", it) }
    }

    override fun stream(request: ChatRequest): Flow<ChatEvent> = flow {
        val id = ModelRef.localId(request.modelRef) ?: throw ChatBackendException("Not a local model")
        val model = models.installedChatModel(id)
            ?: throw ChatBackendException("This model is not installed. Download it in Settings → Models.")
        lock.withLock {
            ensureLoadedLocked(model.ggufPath)
            val prep = TurnPrep(model.family, request.thinking)
            val replyTokens = if (request.thinking) THINKING_REPLY_TOKENS else MAX_REPLY_TOKENS
            val turns = ReplayPlan.fitToContext(request.systemPrompt, request.turns, engine.contextSize, replyTokens)
            val history = turns.dropLast(1)
            val last = turns.last()
            require(last.role == ChatTurn.Role.USER) { "The last turn must be a user message" }

            val reuse = ReplayPlan.canContinue(fed, request.systemPrompt, history)
            AppLog.d("Chat", "On-device turn · ${model.id} · system ${request.systemPrompt.length} chars · ${history.size} earlier turns · " +
                if (reuse) "memory reused" else "re-reading everything")
            if (!reuse) {
                fed = null
                engine.setSystemPrompt(stripControlTokens(request.systemPrompt))
                for (t in history) engine.appendMessage(t.role.native(), prep.text(t))
            }

            val filter = ThinkFilter(emitThoughts = request.thinking)
            val visible = StringBuilder()
            var completed = false
            try {
                var thought = false
                // The prompt already opened the think block: tell the filter, so the thought is not shown as the answer.
                if (prep.opensThink) for (ev in filter.feed("<think>")) { if (ev is ChatEvent.Thinking) thought = true; emit(ev) }
                // Photos: the model sees them when its vision projector is downloaded; otherwise only
                // the text read from them (added to the message by the chat) reaches the model.
                val photos = if (request.images.isEmpty()) emptyList() else {
                    val mmproj = models.visionProjectorFor(model.id)
                    if (mmproj != null && engine.loadVision(mmproj)) {
                        request.images.mapNotNull { runCatching { java.io.File(it).readBytes() }.getOrNull() }
                    } else {
                        AppLog.i("Chat", "Photo sent as its text only: " + if (mmproj == null) "no vision projector for ${model.id}" else "projector failed to load")
                        emptyList()
                    }
                }
                engine.generate(prep.text(last), replyTokens, prep.assistantPrefix, photos).collect { chunk ->
                    for (ev in filter.feed(chunk)) {
                        if (ev is ChatEvent.Text) visible.append(ev.text)
                        if (ev is ChatEvent.Thinking) thought = true
                        emit(ev)
                    }
                }
                for (ev in filter.finish()) {
                    if (ev is ChatEvent.Text) visible.append(ev.text)
                    emit(ev)
                }
                // Never end silently: say why there is no answer.
                AppLog.d("Chat", "Visible reply ${visible.length} chars" + if (thought) " (the model thought first)" else "")
                if (visible.isBlank()) {
                    AppLog.w("Chat", "Empty visible reply" + if (thought) " — everything was thinking" else "")
                    throw ChatBackendException(if (thought) "The model used its whole reply thinking and gave no answer. Tap Regenerate, or pick another model."
                        else "The model gave an empty answer. Tap Regenerate, or pick another model.")
                }
                completed = true
            } catch (e: LlamaException) {
                throw ChatBackendException(e.message ?: "Generation failed", e)
            } finally {
                // After a stop the model's memory holds a partial reply; replay next time.
                fed = if (completed) ReplayPlan.Fed(request.systemPrompt, history + last + ChatTurn(ChatTurn.Role.ASSISTANT, visible.toString().trim())) else null
            }
            emit(ChatEvent.Finished(when (engine.lastEndReason) {
                LlamaNative.END_LENGTH -> FinishReason.LENGTH
                LlamaNative.END_CONTEXT -> FinishReason.CONTEXT_FULL
                else -> FinishReason.STOP
            }))
        }
    }

    /** Loads [path] with the current context setting unless it is already loaded. Caller holds [lock]. */
    private suspend fun ensureLoadedLocked(path: String) {
        val wantCtx = settings.contextTokens.first()
        val wantThreads = tuning.threadsFor(path)
        if (engine.loadedPath == path && loadedCtx == wantCtx && loadedThreads == wantThreads) return
        fed = null
        try {
            withContext(NonCancellable) {
                freeOthersLocked()
                engine.load(path, LlamaConfig(contextSize = wantCtx, threads = wantThreads))
                loadedCtx = wantCtx
                loadedThreads = wantThreads
            }
        } catch (e: LlamaException) {
            throw ChatBackendException(e.message ?: "Could not load the model", e)
        }
    }

    /** Loads a model ahead of the first message (app opened). No-op if it is not installed. */
    suspend fun preload(modelId: String) {
        val model = models.installedChatModel(modelId) ?: return
        lock.withLock { runCatching { ensureLoadedLocked(model.ggufPath) } }
    }

    /**
     * Speed test (Phase 7): loads [modelId] with 4 and then 6 CPU threads, has it write the same short text,
     * and keeps the faster setting for this phone. Takes about a minute; nothing else runs meanwhile.
     */
    suspend fun benchmark(modelId: String, onProgress: (String) -> Unit = {}): List<BenchResult> = lock.withLock {
        val model = models.installedChatModel(modelId) ?: throw ChatBackendException("This model is not installed.")
        val results = mutableListOf<BenchResult>()
        try {
            for (threads in listOf(4, 6)) {
                onProgress("${model.name}: testing $threads threads…")
                fed = null
                withContext(NonCancellable) { freeOthersLocked(); engine.load(model.ggufPath, LlamaConfig(contextSize = 2048, threads = threads)) }
                loadedCtx = 0
                engine.setSystemPrompt("You are a test. Write plainly.")
                val start = System.currentTimeMillis()
                var first = 0L
                var pieces = 0
                engine.generate("Write two short paragraphs about the sea.", 96, TurnPrep(model.family).assistantPrefix).collect {
                    if (first == 0L) first = System.currentTimeMillis()
                    pieces++
                }
                val genS = (System.currentTimeMillis() - first) / 1000.0
                val tps = if (first > 0 && genS > 0 && pieces > 1) (pieces - 1) / genS else 0.0
                results += BenchResult(threads, if (first > 0) first - start else 0, tps)
                AppLog.i("Engine", String.format(java.util.Locale.US, "Speed test %s · %d threads · %.1f tokens/s", model.name, threads, tps))
            }
            val best = results.maxBy { it.tokensPerSecond }
            tuning.save(model.ggufPath, best.threads, String.format(java.util.Locale.US, "%.1f tokens/s with %d threads", best.tokensPerSecond, best.threads))
            results
        } finally {
            // The next chat loads the model again with the winning settings.
            fed = null
            loadedCtx = 0
            loadedThreads = 0
            withContext(NonCancellable) { engine.unload() }
        }
    }

    /** Frees the model's memory. Waits for a reply in progress to finish first. */
    suspend fun release() = lock.withLock {
        fed = null
        loadedCtx = 0
        engine.unload()
    }

    private fun ChatTurn.Role.native() = if (this == ChatTurn.Role.USER) "user" else "assistant"

    /** Per-family prompt details. Thinking is off: on a phone, replies should start at once. */
    internal class TurnPrep(private val family: String?, private val thinking: Boolean = false) {
        /** Qwen3: the "/no_think" soft switch in the user message (unless the chat has thinking on). */
        fun text(t: ChatTurn): String {
            val clean = stripControlTokens(t.text)
            return if (!thinking && family == "qwen3" && t.role == ChatTurn.Role.USER) "$clean /no_think" else clean
        }

        /**
         * Qwen3.5, Nemotron 3 and LFM2.5 (a reasoning model) have no soft switch: thinking is turned off
         * by pre-filling an empty think block. Nemotron's template opens the think block itself when
         * thinking is on ([opensThink]).
         */
        val assistantPrefix: String = when (family) {
            "qwen35" -> if (thinking) "" else "<think>\n\n</think>\n\n"
            "nemotron3" -> if (thinking) "<think>\n" else "<think></think>"
            "lfm2" -> if (thinking) "" else "<think></think>"
            else -> ""
        }

        /** The prefix leaves the reply inside a think block, so the reply's first text is thought. */
        val opensThink: Boolean get() = assistantPrefix.endsWith("<think>\n")
    }

    companion object {
        const val MAX_REPLY_TOKENS = 1024
        /** With thinking on, the thought and the answer share this budget. */
        const val THINKING_REPLY_TOKENS = 4096
        private val CONTROL = Regex("<\\|[A-Za-z0-9_]{1,40}\\|>")

        /**
         * Removes chat-template control tokens such as <|im_start|> from message text. Messages are
         * tokenised with special tokens on, so a web page or file could otherwise end the turn or
         * start a fake system message.
         */
        fun stripControlTokens(text: String): String = text.replace(CONTROL, "")
    }
}

/** Pure decisions about what to replay, kept separate so they can be unit-tested. */
object ReplayPlan {
    /** What the native session currently holds. */
    data class Fed(val system: String, val turns: List<ChatTurn>)

    /** True if the model's memory already contains exactly [history]. */
    fun canContinue(fed: Fed?, system: String, history: List<ChatTurn>): Boolean =
        fed != null && fed.system == system && fed.turns.size == history.size &&
            fed.turns.zip(history).all { (a, b) -> a.role == b.role && a.text.trim() == b.text.trim() }

    /** Rough token estimate (about 3.5 characters per token for English, plus template overhead). */
    fun estimateTokens(text: String): Int = text.length * 2 / 7 + 8

    /**
     * Keeps the newest turns that fit in the context window next to the system
     * prompt and a reply budget. The last (user) turn is always kept, and the
     * kept history starts with a user turn so templates stay valid.
     */
    fun fitToContext(system: String, turns: List<ChatTurn>, contextSize: Int, replyTokens: Int): List<ChatTurn> {
        if (turns.isEmpty()) return turns
        val budget = (contextSize * 0.9).toInt() - estimateTokens(system) - replyTokens
        var used = estimateTokens(turns.last().text)
        var start = turns.size - 1
        while (start > 0) {
            val cost = estimateTokens(turns[start - 1].text)
            if (used + cost > budget) break
            used += cost
            start--
        }
        while (start < turns.size - 1 && turns[start].role != ChatTurn.Role.USER) start++
        // The first message is the request itself (an agent's task): keep it when it still fits.
        if (start > 0 && turns[0].role == ChatTurn.Role.USER && used + estimateTokens(turns[0].text) <= budget) {
            return listOf(turns[0]) + turns.subList(start, turns.size)
        }
        return turns.subList(start, turns.size)
    }
}
