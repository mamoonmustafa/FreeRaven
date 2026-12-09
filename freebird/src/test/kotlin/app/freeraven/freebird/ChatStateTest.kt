package app.freeraven.freebird

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatStateTest {
    private fun m(id: String, thread: String = "t1", status: String = "done", text: String = id) =
        FbMessage(id, thread, "bot", "b1", listOf(FbPart("text", text = text)), status)

    @Test fun createdAppendsAndUpdatedReplacesInPlace() {
        var s = ChatState()
        s = s.apply("t1", FbEvent.MessageCreated(m("a", status = "streaming", text = "")))
        s = s.apply("t1", FbEvent.MessageCreated(m("b")))
        s = s.apply("t1", FbEvent.MessageUpdated(m("a", text = "final")))
        assertEquals(listOf("a", "b"), s.messages.map { it.id })
        assertEquals("final", s.messages[0].text)
    }

    @Test fun otherThreadsAreIgnored() {
        val s = ChatState().apply("t1", FbEvent.MessageCreated(m("x", thread = "t2")))
            .apply("t1", FbEvent.Activity("t2", "thinking"))
            .apply("t1", FbEvent.MessageDelta("t2", "x", "hey", "text"))
        assertTrue(s.messages.isEmpty()); assertEquals("idle", s.activity); assertTrue(s.streaming.isEmpty())
    }

    @Test fun deltasAccumulateUntilFinalMessageArrives() {
        var s = ChatState().apply("t1", FbEvent.MessageCreated(m("a", status = "streaming", text = "")))
        s = s.apply("t1", FbEvent.MessageDelta("t1", "a", "Hel", "text"))
            .apply("t1", FbEvent.MessageDelta("t1", "a", "lo", "text"))
            .apply("t1", FbEvent.MessageDelta("t1", "a", "(thinking)", "reasoning"))
        assertEquals("Hello", s.streaming["a"])
        s = s.apply("t1", FbEvent.MessageUpdated(m("a", text = "Hello")))
        assertTrue(s.streaming.isEmpty())
    }

    @Test fun busyFollowsActivityAndStreaming() {
        assertFalse(ChatState().busy)
        assertTrue(ChatState().apply("t1", FbEvent.Activity("t1", "thinking")).busy)
        assertFalse(ChatState().apply("t1", FbEvent.Activity("t1", "waiting_user")).busy)
        assertTrue(ChatState(messages = listOf(m("a", status = "streaming"))).busy)
    }

    @Test fun pairingIsStoredAndForgotten() = kotlinx.coroutines.runBlocking {
        val store = MemoryConnectionStore(FbConnection("http://x:1", "t", "d"))
        val repo = FreeBirdRepository(store)
        assertEquals("t", repo.connection.value?.token)
        assertTrue(repo.client() != null)
        repo.unpair()
        assertEquals(null, store.load()); assertEquals(null, repo.client())
    }
}
