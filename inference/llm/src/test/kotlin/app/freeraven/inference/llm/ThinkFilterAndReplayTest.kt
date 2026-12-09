package app.freeraven.inference.llm

import app.freeraven.core.model.chat.ChatEvent
import app.freeraven.core.model.chat.ChatTurn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThinkFilterTest {
    private fun run(chunks: List<String>): Pair<String, List<Boolean>> {
        val f = ThinkFilter()
        val events = chunks.flatMap { f.feed(it) } + f.finish()
        return events.filterIsInstance<ChatEvent.Text>().joinToString("") { it.text } to
            events.filterIsInstance<ChatEvent.Thinking>().map { it.active }
    }

    @Test fun plainTextPassesThrough() {
        assertEquals("Hello there" to emptyList<Boolean>(), run(listOf("Hello", " there")))
    }

    @Test fun thinkBlockIsHiddenAndSignalled() {
        val (text, thinking) = run(listOf("<think>\nlet me see", " more</think>\n\nThe answer is 4."))
        assertEquals("The answer is 4.", text)
        assertEquals(listOf(true, false), thinking)
    }

    @Test fun emptyNoThinkBlockFromQwen3() {
        assertEquals("Hi!" to listOf(true, false), run(listOf("<think>\n\n</think>\n\n", "Hi!")))
    }

    @Test fun tagsSplitAcrossEveryCharacter() {
        val text = "<think>abc</think>\n\nDone <b>bold</b>"
        val (out, thinking) = run(text.map { it.toString() })
        assertEquals("Done <b>bold</b>", out)
        assertEquals(listOf(true, false), thinking)
    }

    @Test fun unterminatedThinkIsClosedAtEnd() {
        val (out, thinking) = run(listOf("<think>never ends"))
        assertEquals("", out)
        assertEquals(listOf(true, false), thinking)
    }

    @Test fun mistralThinkTags() {
        val (out, thinking) = run(listOf("[THI", "NK]plan it[/TH", "INK]\n\nAnswer: 42"))
        assertEquals("Answer: 42", out)
        assertEquals(listOf(true, false), thinking)
    }

    @Test fun lessThanSignThatIsNotATagIsKept() {
        assertEquals("a < b and <t", run(listOf("a < b and <t")).first)
    }
}

class ReplayPlanTest {
    private fun u(t: String) = ChatTurn(ChatTurn.Role.USER, t)
    private fun a(t: String) = ChatTurn(ChatTurn.Role.ASSISTANT, t)

    @Test fun continuesOnlyWhenHistoryMatchesExactly() {
        val fed = ReplayPlan.Fed("sys", listOf(u("hi"), a("hello")))
        assertTrue(ReplayPlan.canContinue(fed, "sys", listOf(u("hi"), a("hello"))))
        assertFalse(ReplayPlan.canContinue(fed, "other", listOf(u("hi"), a("hello"))))
        assertFalse(ReplayPlan.canContinue(fed, "sys", listOf(u("hi"), a("edited"))))
        assertFalse(ReplayPlan.canContinue(null, "sys", emptyList()))
        // Regenerate: the last assistant turn is gone, so history is shorter than what was fed.
        assertFalse(ReplayPlan.canContinue(fed, "sys", listOf(u("hi"))))
    }

    @Test fun shortHistoryIsKeptWhole() {
        val turns = listOf(u("a"), a("b"), u("c"))
        assertEquals(turns, ReplayPlan.fitToContext("sys", turns, 8192, 1024))
    }

    @Test fun longHistoryKeepsNewestTurnsStartingWithUser() {
        val long = "x".repeat(7000) // ~2000 tokens each
        val turns = listOf(u(long), a(long), u(long), a(long), u("latest"))
        val kept = ReplayPlan.fitToContext("sys", turns, 4096, 512)
        assertEquals("latest", kept.last().text)
        assertEquals(ChatTurn.Role.USER, kept.first().role)
        assertTrue(kept.size < turns.size)
    }

    @Test fun lastTurnAlwaysKeptEvenIfHuge() {
        val turns = listOf(u("old"), a("old"), u("y".repeat(100_000)))
        assertEquals(1, ReplayPlan.fitToContext("sys", turns, 4096, 512).size)
    }
}
