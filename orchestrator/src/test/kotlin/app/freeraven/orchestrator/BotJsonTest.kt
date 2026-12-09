package app.freeraven.orchestrator

import app.freeraven.core.data.db.BotEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class BotJsonTest {
    private val bot = BotEntity(
        id = "b1", name = "Nova", avatarColor = 0xFF8AB4FF, personality = "Upbeat travel helper",
        systemPrompt = "Help plan trips. Émojis are fine 🙂", modelId = "cloud:openrouter/meta/llama", voiceId = null,
        toolIds = listOf("maps.navigate"), pinned = true, createdAt = 1, updatedAt = 2,
    )

    @Test fun roundTripKeepsDefinitionWithNewIdentity() {
        val json = BotJson.export(bot)
        val back = BotJson.import(json, now = 99)
        assertNotEquals(bot.id, back.id)
        assertEquals(bot.name, back.name)
        assertEquals(bot.systemPrompt, back.systemPrompt)
        assertEquals(bot.toolIds, back.toolIds)
        assertEquals(bot.modelId, back.modelId)
        assertFalse(back.pinned)
        assertEquals(99, back.createdAt)
    }

    @Test fun exportHasFormatMarkerAndNoInternalFields() {
        val json = BotJson.export(bot)
        assertTrue(json.contains("\"format\": \"freeraven-bot\""))
        assertFalse(json.contains("\"id\""))
        assertFalse(json.contains("pinned"))
    }

    @Test fun rejectsOtherFiles() {
        for (bad in listOf("{}", "not json", """{"format":"other","name":"x","personality":"","systemPrompt":"","avatarColor":1}""",
            """{"format":"freeraven-bot","version":9,"name":"x","personality":"","systemPrompt":"","avatarColor":1}""")) {
            try {
                BotJson.import(bad)
                fail("accepted $bad")
            } catch (e: IllegalArgumentException) {
                // expected
            }
        }
    }
}
