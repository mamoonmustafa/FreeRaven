package app.freeraven.orchestrator.agent

import app.freeraven.core.model.chat.ChatTurn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextManagerTest {
    private fun u(t: String) = ChatTurn(ChatTurn.Role.USER, t)
    private fun a(t: String) = ChatTurn(ChatTurn.Role.ASSISTANT, t)
    private val long = "x".repeat(3500) // ~1000 tokens

    @Test fun shortChatsGoWhole() {
        val turns = listOf(u("hi"), a("hello"), u("how are you"))
        val p = ContextManager.plan(turns, null, budgetTokens = 4000)
        assertEquals(turns, p.send)
        assertTrue(p.toSummarise.isEmpty())
        assertNull(p.summary)
    }

    @Test fun longChatsKeepRecentTurnsAndSummariseTheRest() {
        val turns = (1..10).flatMap { listOf(u("$it $long"), a("$it $long")) } + u("latest")
        val p = ContextManager.plan(turns, null, budgetTokens = 4000, keepRecent = 4)
        assertEquals("latest", p.send.last().text)
        assertEquals(ChatTurn.Role.USER, p.send.first().role)
        assertEquals(turns.size - p.send.size, p.toSummarise.size)
        assertEquals(p.toSummarise.size, p.newCoverage)
    }

    @Test fun storedSummaryOnlyNeedsTheNewTurns() {
        val turns = (1..10).flatMap { listOf(u("$it $long"), a("$it $long")) } + u("latest")
        val first = ContextManager.plan(turns, null, 4000, 4)
        val again = ContextManager.plan(turns + listOf(a("ok"), u("more")), ChatSummary(first.newCoverage, "earlier stuff"), 4000, 4)
        assertEquals("earlier stuff", again.summary)
        assertEquals(again.newCoverage - first.newCoverage, again.toSummarise.size)
    }

    @Test fun summaryRoundTripAndPersona() {
        val s = ChatSummary(12, "User likes short answers.")
        assertEquals(s, ContextManager.decode(ContextManager.encode(s)))
        assertNull(ContextManager.decode("not json"))
        assertTrue(ContextManager.withSummary("You are Raven.", s.text).contains("# Earlier in this conversation"))
        assertEquals("You are Raven.", ContextManager.withSummary("You are Raven.", null))
    }
}
