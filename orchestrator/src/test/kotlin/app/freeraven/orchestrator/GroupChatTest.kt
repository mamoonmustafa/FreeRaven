package app.freeraven.orchestrator

import app.freeraven.core.data.db.BotEntity
import app.freeraven.core.model.chat.ChatTurn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupChatTest {
    private fun bot(id: String, name: String, personality: String, model: String? = null) =
        BotEntity(id, name, 0, personality, "You are $name.", model, null, emptyList(), createdAt = 1, updatedAt = 1)

    private val raven = bot("r", "Raven", "General assistant, calm")
    private val nova = bot("n", "Nova", "Travel and shopping helper")
    private val sol = bot("s", "Sol", "Daily planning coach")
    private val group = listOf(raven, nova, sol)

    @Test fun mentionWinsThenNameThenTopicThenLead() {
        assertEquals("n", GroupChat.pickResponder(group, "what do you think @nova?").id)
        assertEquals("s", GroupChat.pickResponder(group, "Sol, plan my morning").id)
        assertEquals("n", GroupChat.pickResponder(group, "find a cheap travel deal to Rome").id)
        assertEquals("r", GroupChat.pickResponder(group, "hello there").id)
        // An email address is not a mention.
        assertEquals("r", GroupChat.pickResponder(group, "mail me at a@novatech.com").id)
    }

    @Test fun historyFromOneBotsPointOfView() {
        val lines = listOf(
            GroupChat.Line(null, "Plan a weekend in Rome"),
            GroupChat.Line("n", "Flights are cheapest on Friday."),
            GroupChat.Line("r", "I can draft the plan."),
            GroupChat.Line(null, "Raven, go ahead"),
        )
        val t = GroupChat.turns(lines, "r", mapOf("r" to "Raven", "n" to "Nova"))
        assertEquals(listOf(ChatTurn.Role.USER, ChatTurn.Role.ASSISTANT, ChatTurn.Role.USER), t.map { it.role })
        assertTrue(t[0].text.contains("[Nova]: Flights are cheapest"))
        assertEquals("I can draft the plan.", t[1].text)
        assertEquals("Raven, go ahead", t[2].text)
    }

    @Test fun mergeKeepsAlternationAndStartsWithUser() {
        val m = GroupChat.merge(listOf(
            ChatTurn(ChatTurn.Role.ASSISTANT, "stray"), ChatTurn(ChatTurn.Role.USER, "a"),
            ChatTurn(ChatTurn.Role.USER, "b"), ChatTurn(ChatTurn.Role.ASSISTANT, "c"),
        ))
        assertEquals(listOf(ChatTurn(ChatTurn.Role.USER, "a\n\nb"), ChatTurn(ChatTurn.Role.ASSISTANT, "c")), m)
    }

    @Test fun personaNamesTheOthersAndForbidsSpeakingForThem() {
        val p = GroupChat.persona(nova, group)
        assertTrue(p.startsWith("You are Nova."))
        assertTrue(p.contains("Raven (General assistant, calm)") && p.contains("Sol (Daily planning coach)"))
        assertFalse(p.contains("Nova (Travel"))
        assertTrue(p.contains("never write lines for the others"))
    }

    @Test fun mixedLocalModelsAndNameLookup() {
        assertFalse(GroupChat.mixedLocalModels(group))
        assertTrue(GroupChat.mixedLocalModels(listOf(bot("a", "A", "", "local:qwen3.5-4b"), bot("b", "B", "", "local:gemma4-e2b"))))
        assertFalse(GroupChat.mixedLocalModels(listOf(bot("a", "A", "", "local:qwen3.5-4b"), bot("b", "B", "", "cloud:openai/gpt"))))
        assertEquals("n", GroupChat.findByName(group, "@Nova")!!.id)
        assertEquals("s", GroupChat.findByName(group, "so")!!.id)
        assertNull(GroupChat.findByName(group, "Zed"))
    }
}
