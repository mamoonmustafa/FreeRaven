package app.freeraven.orchestrator.agent

import app.freeraven.core.model.chat.ChatBackend
import app.freeraven.core.model.chat.ChatEvent
import app.freeraven.core.model.chat.ChatRequest
import app.freeraven.core.model.chat.ChatTurn
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Summary of the older part of a chat, stored on the conversation. */
@Serializable
data class ChatSummary(
    /** How many of the conversation's turns (from the start) the summary covers. */
    val coveredTurns: Int,
    val text: String,
)

object ContextManager {
    private val json = Json { ignoreUnknownKeys = true }

    fun decode(raw: String?): ChatSummary? = raw?.let { runCatching { json.decodeFromString(ChatSummary.serializer(), it) }.getOrNull() }
    fun encode(s: ChatSummary): String = json.encodeToString(ChatSummary.serializer(), s)

    fun estimate(turns: List<ChatTurn>): Int = turns.sumOf { it.text.length * 2 / 7 + 8 }

    /**
     * Decides what to send. If the chat fits in [budgetTokens], everything goes.
     * Otherwise the newest [keepRecent] turns go verbatim and everything before
     * them must be covered by a summary; returns which turns still need
     * summarising (empty if the stored summary already covers them).
     */
    data class Plan(val send: List<ChatTurn>, val summary: String?, val toSummarise: List<ChatTurn>, val newCoverage: Int)

    fun plan(turns: List<ChatTurn>, stored: ChatSummary?, budgetTokens: Int, keepRecent: Int = 8): Plan {
        if (estimate(turns) <= budgetTokens || turns.size <= keepRecent) return Plan(turns, null, emptyList(), stored?.coveredTurns ?: 0)
        var start = (turns.size - keepRecent).coerceAtLeast(1)
        while (start < turns.size - 1 && turns[start].role != ChatTurn.Role.USER) start++ // recent part starts with the user
        val covered = stored?.coveredTurns ?: 0
        val missing = if (covered >= start) emptyList() else turns.subList(covered, start)
        return Plan(turns.subList(start, turns.size), stored?.text, missing, start)
    }

    fun summaryPrompt(previous: String?, turns: List<ChatTurn>): ChatRequest = ChatRequest(
        modelRef = "",
        systemPrompt = "You write short running summaries of conversations so an assistant can continue them.",
        turns = listOf(ChatTurn(ChatTurn.Role.USER, buildString {
            if (previous != null) appendLine("Summary so far:\n$previous\n")
            appendLine("New part of the conversation:")
            for (t in turns) appendLine("${if (t.role == ChatTurn.Role.USER) "User" else "Assistant"}: ${t.text.take(1500)}")
            appendLine()
            append("Write an updated summary in under 150 words. Keep names, numbers, decisions, the user's preferences and open questions. No preamble.")
        })),
    )

    suspend fun summarise(backend: ChatBackend, modelRef: String, previous: String?, turns: List<ChatTurn>): String {
        val out = StringBuilder()
        backend.stream(summaryPrompt(previous, turns).copy(modelRef = modelRef)).collect { if (it is ChatEvent.Text) out.append(it.text) }
        return out.toString().trim().take(1500)
    }

    /** Persona with the summary of earlier turns appended. */
    fun withSummary(persona: String, summary: String?): String =
        if (summary.isNullOrBlank()) persona else "$persona\n\n# Earlier in this conversation (summary)\n$summary".trim()
}
