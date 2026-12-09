package app.freeraven.inference.llm

import app.freeraven.core.model.chat.ChatEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThoughtTextTest {
    private fun run(filter: ThinkFilter, vararg chunks: String): List<ChatEvent> =
        chunks.flatMap { filter.feed(it) } + filter.finish()

    @Test fun thinkingOnShowsTheThoughtLiveAndKeepsTheAnswerSeparate() {
        val ev = run(ThinkFilter(emitThoughts = true), "<think>The user", " says hi.</th", "ink>\n\nHello!")
        val thought = ev.filterIsInstance<ChatEvent.ThoughtText>().joinToString("") { it.text }
        val answer = ev.filterIsInstance<ChatEvent.Text>().joinToString("") { it.text }
        assertEquals("The user says hi.", thought)
        assertEquals("Hello!", answer)
    }

    @Test fun thinkingOffNeverEmitsThoughtText() {
        val ev = run(ThinkFilter(), "<think>secret plan</think>Hi")
        assertTrue(ev.none { it is ChatEvent.ThoughtText })
        assertEquals("Hi", ev.filterIsInstance<ChatEvent.Text>().joinToString("") { it.text })
    }

    @Test fun qwen35ThinkingSwitch() {
        assertEquals("<think>\n\n</think>\n\n", LocalChatBackend.TurnPrep("qwen35", thinking = false).assistantPrefix)
        assertEquals("", LocalChatBackend.TurnPrep("qwen35", thinking = true).assistantPrefix)
        val user = app.freeraven.core.model.chat.ChatTurn(app.freeraven.core.model.chat.ChatTurn.Role.USER, "hi")
        assertEquals("hi /no_think", LocalChatBackend.TurnPrep("qwen3", thinking = false).text(user))
        assertEquals("hi", LocalChatBackend.TurnPrep("qwen3", thinking = true).text(user))
    }

    @Test fun nemotronLfmAndGraniteThinkingSwitch() {
        assertEquals("<think></think>", LocalChatBackend.TurnPrep("nemotron3", thinking = false).assistantPrefix)
        val on = LocalChatBackend.TurnPrep("nemotron3", thinking = true)
        assertEquals("<think>\n", on.assistantPrefix)
        assertTrue(on.opensThink)
        assertEquals("<think></think>", LocalChatBackend.TurnPrep("lfm2", thinking = false).assistantPrefix)
        assertEquals("", LocalChatBackend.TurnPrep("lfm2", thinking = true).assistantPrefix)
        assertEquals("", LocalChatBackend.TurnPrep("granite4", thinking = false).assistantPrefix)
        assertTrue(!LocalChatBackend.TurnPrep("qwen35", thinking = false).opensThink)
    }

    @Test fun promptOpenedThinkBlockKeepsTheThoughtOutOfTheAnswer() {
        // Nemotron with thinking on: the prompt ends in "<think>\n", so the reply starts mid-thought.
        val f = ThinkFilter(emitThoughts = true)
        val ev = f.feed("<think>") + run(f, "Plan it.\n</think>", "\nDone.")
        assertEquals("Plan it.\n", ev.filterIsInstance<ChatEvent.ThoughtText>().joinToString("") { it.text })
        assertEquals("Done.", ev.filterIsInstance<ChatEvent.Text>().joinToString("") { it.text })
    }
}
