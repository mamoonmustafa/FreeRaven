package app.freeraven.orchestrator

import app.freeraven.core.data.db.BotEntity
import app.freeraven.core.model.chat.ChatTurn
import app.freeraven.core.model.chat.ModelRef
import app.freeraven.orchestrator.agent.SkillSelector

/**
 * Phone-friendly group chats:
 * - one bot answers each message (the one @mentioned, else the best match, else the lead bot);
 * - on-device, every bot uses the same loaded model, so nothing is swapped in or out;
 * - bot-to-bot only as an explicit hand-over (`ask_bot`), at most [MAX_HANDOVERS] per message.
 */
object GroupChat {
    const val MAX_HANDOVERS = 2

    /** A message as the group sees it: who wrote it and what it says. */
    data class Line(val fromBotId: String?, val text: String)

    fun pickResponder(bots: List<BotEntity>, userText: String): BotEntity {
        require(bots.isNotEmpty())
        val t = userText.trim()
        // 1. "@Nova" anywhere.
        bots.firstOrNull { b -> Regex("(^|\\s)@${Regex.escape(b.name)}\\b", RegexOption.IGNORE_CASE).containsMatchIn(t) }?.let { return it }
        // 2. Addressed by name at the start: "Nova, ..." / "Nova: ...".
        bots.firstOrNull { b -> Regex("^${Regex.escape(b.name)}\\s*[,:]", RegexOption.IGNORE_CASE).containsMatchIn(t) }?.let { return it }
        // 3. Best topic match against each bot's name and personality.
        val q = SkillSelector.tokens(t).toSet()
        val best = bots.map { b -> b to SkillSelector.tokens("${b.name} ${b.personality}").count { it in q } }.maxByOrNull { it.second }
        if (best != null && best.second > 0) return best.first
        // 4. The lead (first) bot.
        return bots.first()
    }

    /**
     * History from [selfId]'s point of view: its own messages are assistant turns,
     * the user's and other bots' are user turns (other bots labelled "[Name]: ").
     * Adjacent turns with the same role are merged, because many chat templates
     * require user and assistant turns to alternate.
     */
    fun turns(lines: List<Line>, selfId: String, names: Map<String, String>): List<ChatTurn> {
        val raw = lines.map { l ->
            when {
                l.fromBotId == null -> ChatTurn(ChatTurn.Role.USER, l.text)
                l.fromBotId == selfId -> ChatTurn(ChatTurn.Role.ASSISTANT, l.text)
                else -> ChatTurn(ChatTurn.Role.USER, "[${names[l.fromBotId] ?: "Another bot"}]: ${l.text}")
            }
        }
        return merge(raw)
    }

    fun merge(turns: List<ChatTurn>): List<ChatTurn> {
        val out = mutableListOf<ChatTurn>()
        for (t in turns) {
            val last = out.lastOrNull()
            if (last != null && last.role == t.role) out[out.size - 1] = ChatTurn(t.role, last.text + "\n\n" + t.text) else out += t
        }
        // A conversation must start with the user.
        while (out.isNotEmpty() && out.first().role != ChatTurn.Role.USER) out.removeAt(0)
        return out
    }

    fun persona(self: BotEntity, everyone: List<BotEntity>): String {
        val others = everyone.filter { it.id != self.id }
        return buildString {
            append(self.systemPrompt.trim())
            appendLine(); appendLine()
            appendLine("# Group chat")
            appendLine("You are ${self.name} in a group chat with the user and: " +
                others.joinToString("; ") { "${it.name} (${it.personality.ifBlank { "assistant" }})" } + ".")
            appendLine("Messages from the other bots start with [Name]. Answer only as ${self.name}; never write lines for the others.")
            append("If another bot is clearly better for part of the request, use ask_bot once instead of guessing.")
        }.trim()
    }

    /**
     * True when the group's bots name different on-device models: in a group they
     * all share one loaded model, so the user is told their own picks are ignored.
     */
    fun mixedLocalModels(bots: List<BotEntity>): Boolean =
        bots.mapNotNull { it.modelId?.takeIf(ModelRef::isLocal) }.distinct().size > 1

    fun findByName(bots: List<BotEntity>, name: String): BotEntity? {
        val n = name.trim().removePrefix("@")
        return bots.firstOrNull { it.name.equals(n, ignoreCase = true) } ?: bots.firstOrNull { it.name.startsWith(n, ignoreCase = true) }
    }
}
