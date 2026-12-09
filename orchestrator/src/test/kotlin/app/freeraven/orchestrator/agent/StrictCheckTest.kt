package app.freeraven.orchestrator.agent

import app.freeraven.core.model.chat.ChatBackend
import app.freeraven.core.model.chat.ChatEvent
import app.freeraven.core.model.chat.ChatRequest
import app.freeraven.core.model.chat.ChatTurn
import app.freeraven.core.model.chat.FinishReason
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private class Replies(vararg r: String) : ChatBackend {
    private val q = ArrayDeque(r.toList())
    val requests = mutableListOf<ChatRequest>()
    override fun handles(modelRef: String) = true
    override fun stream(request: ChatRequest): Flow<ChatEvent> = flow {
        requests += request
        emit(ChatEvent.Text(q.removeFirstOrNull() ?: "fallback"))
        emit(ChatEvent.Finished(FinishReason.STOP))
    }
}

class StrictCheckTest {
    private val ctx = ToolContext(null, "raven", null)
    private fun req(rules: RuleSet, strict: Boolean, skills: List<Skill> = emptyList()) =
        AgentRequest("local:x", "You are Raven.", listOf(ChatTurn(ChatTurn.Role.USER, "plan my evening")), emptyList(), skills, rules, ctx, strictCheck = strict)

    private val guard = RuleSet(listOf("Never mention my health"), emptyList())

    @Test fun cleanAnswerCostsOneShortVerdict() = runTest {
        val b = Replies("Here is your plan.", "OK")
        val done = AgentRunner(listOf(b), { true }).run(req(guard, true)).toList().last() as AgentEvent.Finished
        assertEquals("Here is your plan.", done.answer)
        assertTrue(done.steps.any { it.kind == StepKind.CHECK && it.ok })
        assertEquals(2, b.requests.size)
    }

    @Test fun brokenGuardrailIsRewritten() = runTest {
        val b = Replies("Given your diabetes, rest.", "1", "Rest well tonight.")
        val done = AgentRunner(listOf(b), { true }).run(req(guard, true)).toList().last() as AgentEvent.Finished
        assertEquals("Rest well tonight.", done.answer)
        assertTrue(done.steps.any { it.kind == StepKind.CHECK && !it.ok })
        assertEquals(3, b.requests.size)
    }

    @Test fun skippedWhenOffOrNoGuardrails() = runTest {
        val off = Replies("Answer.")
        AgentRunner(listOf(off), { true }).run(req(guard, false)).toList()
        assertEquals(1, off.requests.size)
        val none = Replies("Answer.")
        AgentRunner(listOf(none), { true }).run(req(RuleSet.EMPTY, true)).toList()
        assertEquals(1, none.requests.size)
    }

    @Test fun appliedSkillsAndRulesAreLogged() = runTest {
        val skill = Skill("s", "Translate text", "d", "i")
        val done = AgentRunner(listOf(Replies("Bonjour")), { true })
            .run(req(RuleSet(listOf("Never x"), listOf("Use bullets")), false, listOf(skill))).toList().last() as AgentEvent.Finished
        val log = done.steps.first()
        assertEquals(StepKind.SKILLS, log.kind)
        assertTrue(log.detail, log.detail.contains("Translate text") && log.detail.contains("1 guardrail") && log.detail.contains("1 do rule"))
    }
}
