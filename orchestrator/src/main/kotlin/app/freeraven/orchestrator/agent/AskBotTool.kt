package app.freeraven.orchestrator.agent

import app.freeraven.orchestrator.ChatService
import kotlinx.serialization.json.JsonObject
import javax.inject.Inject
import javax.inject.Provider

/**
 * Bot-to-bot hand-over in a group chat. Only offered in groups; the answer is
 * posted into the chat as the other bot, and the asking bot gets it back.
 */
class AskBotTool @Inject constructor(private val chat: Provider<ChatService>) : AgentTool {
    override val spec = ToolSpec(
        "ask_bot",
        "In a group chat, ask another bot in the group for its part of the answer.",
        schema("bot" to "Name of the other bot", "question" to "What to ask it"),
    )
    override val risk = ToolRisk.READ
    // A whole second reply from another bot runs inside this call.
    override val timeoutMs: Long? get() = null

    override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
        val conversation = ctx.conversationId ?: return ToolResult("ask_bot only works in group chats.", isError = true)
        val name = args.str("bot") ?: return ToolResult("Missing bot name", isError = true)
        val question = args.str("question") ?: return ToolResult("Missing question", isError = true)
        return ToolResult(chat.get().askBot(conversation, name, question, ctx.botId, ctx.modelRef))
    }
}
