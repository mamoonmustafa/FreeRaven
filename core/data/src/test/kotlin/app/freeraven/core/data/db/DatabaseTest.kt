package app.freeraven.core.data.db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class DatabaseTest {
    private lateinit var db: FreeRavenDatabase

    @Before fun open() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, FreeRavenDatabase::class.java).allowMainThreadQueries().build()
    }

    @After fun close() = db.close()

    private fun bot(id: String, name: String, pinned: Boolean = false) = BotEntity(
        id = id, name = name, avatarColor = 0xFF3EE0C5, personality = "calm", systemPrompt = "Be brief.",
        modelId = null, voiceId = null, toolIds = listOf("alarm.set", "contacts.search"),
        pinned = pinned, createdAt = 1, updatedAt = 1,
    )

    @Test fun botToolListRoundTrips() = runTest {
        db.bots().upsert(bot("b1", "Raven"))
        assertEquals(listOf("alarm.set", "contacts.search"), db.bots().get("b1")!!.toolIds)
    }

    @Test fun pinnedBotsSortFirst() = runTest {
        db.bots().upsert(bot("b1", "Alpha"))
        db.bots().upsert(bot("b2", "Zed", pinned = true))
        assertEquals(listOf("Zed", "Alpha"), db.bots().observeActive().first().map { it.name })
    }

    @Test fun deletingConversationCascadesToMessagesAndParticipants() = runTest {
        db.bots().upsert(bot("b1", "Raven"))
        val c = ConversationEntity(id = "c1", title = "Chat", createdAt = 1, updatedAt = 1)
        db.conversations().upsert(c)
        db.conversations().addParticipants(listOf(ConversationParticipantEntity("c1", "b1")))
        db.messages().upsert(MessageEntity("m1", "c1", MessageRole.USER, null, "hi", createdAt = 2))
        assertEquals(1, db.conversations().participants("c1").size)

        db.conversations().delete(c)
        assertTrue(db.messages().recent("c1", 10).isEmpty())
        assertTrue(db.conversations().participants("c1").isEmpty())
    }

    @Test fun recentReturnsNewestTailOldestFirst() = runTest {
        db.conversations().upsert(ConversationEntity(id = "c1", title = "Chat", createdAt = 1, updatedAt = 1))
        for (i in 1..5) db.messages().upsert(MessageEntity("m$i", "c1", MessageRole.USER, null, "t$i", createdAt = i.toLong()))
        assertEquals(listOf("t4", "t5"), db.messages().recent("c1", 2).map { it.content })
    }

    @Test fun emergencyStopMarksStreamingAndActiveTasks() = runTest {
        db.conversations().upsert(ConversationEntity(id = "c1", title = "Chat", createdAt = 1, updatedAt = 1))
        db.messages().upsert(MessageEntity("m1", "c1", MessageRole.BOT, "b1", "par", status = MessageStatus.STREAMING, createdAt = 1))
        db.agents().upsert(AgentEntity(id = "a1", name = "Research Agent", description = "", modelId = null, toolIds = emptyList(), createdAt = 1))
        db.tasks().upsert(TaskEntity(id = "t1", agentId = "a1", conversationId = null, requestedByBotId = null, prompt = "x", status = TaskStatus.RUNNING, createdAt = 1))
        db.tasks().upsert(TaskEntity(id = "t2", agentId = "a1", conversationId = null, requestedByBotId = null, prompt = "y", status = TaskStatus.DONE, createdAt = 1))

        assertEquals(1, db.messages().stopAllStreaming())
        assertEquals(1, db.tasks().stopAllActive(now = 9))
        assertTrue(db.tasks().observeActive().first().isEmpty())
        assertEquals(MessageStatus.STOPPED, db.messages().recent("c1", 1).single().status)
    }

    @Test fun memoryEmbeddingBlobAndSharedScope() = runTest {
        val vec = byteArrayOf(1, 2, 3, 4)
        db.memories().upsert(MemoryEntity("x1", botId = "b1", agentId = null, content = "Prefers short answers", source = "chat", embedding = vec, createdAt = 1))
        db.memories().upsert(MemoryEntity("x2", botId = null, agentId = null, content = "Shared fact", source = "chat", createdAt = 2))
        db.memories().upsert(MemoryEntity("x3", botId = "other", agentId = null, content = "Not mine", source = "chat", createdAt = 3))
        val mine = db.memories().forBot("b1")
        assertEquals(setOf("x1", "x2"), mine.map { it.id }.toSet())
        assertTrue(mine.first { it.id == "x1" }.embedding!!.contentEquals(vec))
        assertEquals(setOf("x2", "x3"), db.memories().pendingEmbedding().map { it.id }.toSet())
    }

    @Test fun capabilityStateAuditAndModels() = runTest {
        db.capabilities().upsertAll(listOf(CapabilityEntity("wifi.set", CapabilityMethod.SHELL, CapabilityRisk.REVERSIBLE,
            CapabilityState.SHIZUKU_REQUIRED, emptyList())))
        db.capabilities().setState("wifi.set", CapabilityState.GRANTED)
        assertEquals(CapabilityState.GRANTED, db.capabilities().get("wifi.set")!!.state)

        db.audit().insert(AuditEntryEntity(timestamp = 5, actorType = ActorType.USER, actorId = null,
            action = "emergency_stop", argumentsJson = null, result = AuditResult.OK))
        assertEquals("emergency_stop", db.audit().observeRecent().first().single().action)

        db.models().upsert(ModelEntity("qwen3-4b", ModelCategory.CHAT, "Qwen3 4B", "qwen3-4b.gguf", 2_500_000_000, null))
        db.models().setProgress("qwen3-4b", ModelStatus.INSTALLED, 2_500_000_000)
        assertEquals(1, db.models().installed(ModelCategory.CHAT).size)
        assertNull(db.models().get("missing"))
    }
}
