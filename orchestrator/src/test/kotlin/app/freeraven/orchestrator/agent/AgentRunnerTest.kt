package app.freeraven.orchestrator.agent

import app.freeraven.core.model.chat.ChatBackend
import app.freeraven.core.model.chat.ChatEvent
import app.freeraven.core.model.chat.ChatRequest
import app.freeraven.core.model.chat.ChatTurn
import app.freeraven.core.model.chat.FinishReason
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Plays back scripted model replies and records every request it got. */
private class ScriptedBackend(vararg replies: String, private val finish: FinishReason = FinishReason.STOP) : ChatBackend {
    private val queue = ArrayDeque(replies.toList())
    val requests = mutableListOf<ChatRequest>()
    override fun handles(modelRef: String) = true
    override fun stream(request: ChatRequest): Flow<ChatEvent> = flow {
        requests += request
        val r = queue.removeFirstOrNull() ?: "fallback answer"
        r.chunked(7).forEach { emit(ChatEvent.Text(it)) }
        emit(ChatEvent.Finished(finish))
    }
}

private class FakeTool(name: String, override val risk: ToolRisk = ToolRisk.READ, private val body: suspend (JsonObject) -> ToolResult) : AgentTool {
    override val spec = ToolSpec(name, "fake $name", JsonObject(emptyMap()))
    var calls = 0
    override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult { calls++; return body(args) }
}

class AgentRunnerTest {
    private val ctx = ToolContext(null, "raven", null)
    private fun req(tools: List<AgentTool>, rules: RuleSet = RuleSet.EMPTY, maxSteps: Int = 8) =
        AgentRequest("local:x", "You are Raven.", listOf(ChatTurn(ChatTurn.Role.USER, "find earbuds")), tools, emptyList(), rules, ctx, maxSteps)

    private fun call(name: String, args: String = "{}") = "<tool_call>{\"name\":\"$name\",\"arguments\":$args}</tool_call>"

    @Test fun toolThenAnswerWithSourcesAndLog() = runTest {
        val search = FakeTool("web_search") { a -> ToolResult("1. Pick A\n2. Pick B", sources = listOf(Source("Review", "https://r.example/1"))) }
        val backend = ScriptedBackend("Searching. " + call("web_search", "{\"query\":\"earbuds\"}"), "Pick A is best [1].")
        val events = AgentRunner(listOf(backend), { true }).run(req(listOf(search))).toList()
        val done = events.last() as AgentEvent.Finished
        assertEquals("Pick A is best [1].", done.answer)
        assertEquals(listOf("https://r.example/1"), done.sources.map { it.url })
        assertEquals(1, search.calls)
        assertTrue(done.steps.any { it.kind == StepKind.TOOL && it.tool == "web_search" && it.ok })
        // The tool result went back to the model as a tool_response turn.
        val second = backend.requests[1].turns
        assertTrue(second.last().text.startsWith("<tool_response>"))
        assertEquals(ChatTurn.Role.ASSISTANT, second[second.size - 2].role)
        // Drafts never show tool-call markup.
        assertTrue(events.filterIsInstance<AgentEvent.Draft>().none { it.text.contains("tool_call") })
    }

    @Test fun aFailedCallIsNotRunAgainWordForWord() = runTest {
        // Seen on the phone: a small model repeated the same failing gallery_search five times.
        val photos = FakeTool("gallery_search") { ToolResult("Tool error: Syntax error in regexp pattern", isError = true) }
        val same = call("gallery_search", "{\"description\":\"a kid\"}")
        val backend = ScriptedBackend(same, same, same, "Photo search is not working right now.")
        val done = AgentRunner(listOf(backend), { true }).run(req(listOf(photos))).toList().last() as AgentEvent.Finished
        assertEquals(1, photos.calls)
        assertTrue(backend.requests[2].turns.last().text.contains("already failed"))
        assertEquals("Photo search is not working right now.", done.answer)
        // A different call to the same tool still runs.
        val other = FakeTool("gallery_search") { ToolResult("error", isError = true) }
        AgentRunner(listOf(ScriptedBackend(same, call("gallery_search", "{\"description\":\"a dog\"}"), "done")), { true })
            .run(req(listOf(other))).toList()
        assertEquals(2, other.calls)
    }

    @Test fun guardrailBlocksBeforeApprovalAndToolNeverRuns() = runTest {
        val sms = FakeTool("sms_send", ToolRisk.SENSITIVE) { ToolResult("sent") }
        var asked = false
        val enforcer = GuardrailEnforcer { name, _, _ -> if (name == "sms_send") "Never text anyone after 10 pm" else null }
        val backend = ScriptedBackend(call("sms_send"), "I can't: your guardrail stops texts after 10 pm.")
        val done = AgentRunner(listOf(backend), { asked = true; true }, enforcer).run(req(listOf(sms))).toList().last() as AgentEvent.Finished
        assertEquals(0, sms.calls)
        assertFalse(asked)
        assertTrue(done.steps.any { it.kind == StepKind.BLOCKED })
        assertTrue(backend.requests[1].turns.last().text.contains("Never text anyone after 10 pm"))
    }

    @Test fun nonReadToolNeedsApproval() = runTest {
        val save = FakeTool("memory_save", ToolRisk.REVERSIBLE) { ToolResult("saved") }
        val denied = AgentRunner(listOf(ScriptedBackend(call("memory_save"), "OK, not saved.")), { false }).run(req(listOf(save))).toList()
        assertEquals(0, save.calls)
        assertTrue((denied.last() as AgentEvent.Finished).steps.any { it.kind == StepKind.DENIED })
        AgentRunner(listOf(ScriptedBackend(call("memory_save"), "Saved.")), { true }).run(req(listOf(save))).toList()
        assertEquals(1, save.calls)
    }

    @Test fun stepLimitForcesAnAnswer() = runTest {
        val t = FakeTool("web_search") { ToolResult("more") }
        val backend = ScriptedBackend(call("web_search"), call("web_search"), call("web_search"), "Best I can say: A.")
        val done = AgentRunner(listOf(backend), { true }).run(req(listOf(t), maxSteps = 2)).toList().last() as AgentEvent.Finished
        assertEquals(2, t.calls)
        assertEquals(StopReason.STEP_LIMIT, done.reason)
        assertTrue(backend.requests.last().turns.last().text.contains("used all your steps"))
    }

    @Test fun toolErrorsAndTimeoutsBecomeResultsNotCrashes() = runTest {
        val boom = FakeTool("web_read") { throw IllegalStateException("network down") }
        val slow = FakeTool("web_search") { delay(5_000); ToolResult("late") }
        val b1 = ScriptedBackend(call("web_read"), "The page could not be read.")
        AgentRunner(listOf(b1), { true }).run(req(listOf(boom))).toList()
        assertTrue(b1.requests[1].turns.last().text.contains("network down"))
        val b2 = ScriptedBackend(call("web_search"), "Search timed out.")
        AgentRunner(listOf(b2), { true }, toolTimeoutMs = 100).run(req(listOf(slow))).toList()
        assertTrue(b2.requests[1].turns.last().text.contains("too long"))
    }

    @Test fun doRulesBecomeOneFollowUpRound() = runTest {
        val search = FakeTool("web_search") { ToolResult("fact", sources = listOf(Source("S", "https://s"))) }
        val rules = RuleSet(emptyList(), listOf("Fact-check claims and give sources", "Answer in this format: Answer / Why"))
        val backend = ScriptedBackend("Paris is the capital.", call("web_search", "{\"query\":\"capital of France\"}"), "Answer: Paris.\nWhy: confirmed [1].")
        val done = AgentRunner(listOf(backend), { true }).run(req(listOf(search), rules)).toList().last() as AgentEvent.Finished
        assertEquals(1, search.calls)
        assertEquals("Answer: Paris.\nWhy: confirmed [1].", done.answer)
        val followUp = backend.requests[1].turns.last().text
        assertTrue(followUp.contains("Fact-check") && followUp.contains("Answer / Why"))
        assertEquals(1, done.steps.count { it.kind == StepKind.REWRITE })
    }

    @Test fun compliantAnswerNeedsNoFollowUp() {
        assertEquals(null, AgentRunner.postStepInstruction(RuleSet(emptyList(), listOf("Use bullet points")), "- a", false, setOf("web_search")))
        val fmt = RuleSet(emptyList(), listOf("Answer in this format: Answer / Why"))
        assertEquals(null, AgentRunner.postStepInstruction(fmt, "Answer: x\nWhy: y", false, emptySet()))
    }

    @Test fun refusalStopsTheLoop() = runTest {
        val done = AgentRunner(listOf(ScriptedBackend("", finish = FinishReason.REFUSED)), { true }).run(req(emptyList())).toList().last() as AgentEvent.Finished
        assertEquals(StopReason.REFUSED, done.reason)
    }

    @Test fun visiblePartHidesCallMarkup() {
        assertEquals("Let me check.", AgentRunner.visiblePart("Let me check. <tool_call>{\"name\""))
        assertEquals("Setting it.", AgentRunner.visiblePart("Setting it. <function=alarm_set><parameter=time>7:00"))
        assertEquals("On it.", AgentRunner.visiblePart("On it.<|tool_call_start|>[alarm_set(time=\"7:00\")]<|tool_call_end|>"))
        assertEquals("On it.", AgentRunner.visiblePart("On it.<|tool_c"))
        // LFM2.5's own call format is understood.
        val p = ToolProtocol.parse("<|tool_call_start|>[alarm_set(time=\"07:30\", label='Gym, early', days=None)]<|tool_call_end|>", setOf("alarm_set"))
        assertEquals("alarm_set", p.calls.single().name)
        assertEquals("Gym, early", (p.calls.single().arguments["label"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertEquals("", AgentRunner.visiblePart("{\"name\": \"web_search\""))
        assertEquals("Checking", AgentRunner.visiblePart("Checking <tool_c"))
        assertEquals("a < b", AgentRunner.visiblePart("a < b"))
        assertEquals("a=1, b=x", AgentRunner.summarize(JsonObject(mapOf("a" to JsonPrimitive(1), "b" to JsonPrimitive("x")))))
        assertEquals("x", JsonPrimitive("x").jsonPrimitive.content)
    }

    /** Records every audit entry the runner writes. */
    private class Recorder : AuditSink {
        val entries = mutableListOf<Pair<String, AuditOutcome>>()
        override suspend fun record(tool: String, summary: String, outcome: AuditOutcome, detail: String?, ctx: ToolContext) {
            entries += tool to outcome
        }
    }

    @Test fun unavailableToolStopsBeforeGuardrailsAndApproval() = runTest {
        val contacts = FakeTool("contacts_search") { ToolResult("Ana") }
        var guardChecked = false
        var asked = false
        val audit = Recorder()
        val gate = ToolGate { _, _ -> Readiness.Unavailable("Android permission not granted (read contacts).") }
        val backend = ScriptedBackend(call("contacts_search"), "I need contacts permission.")
        val done = AgentRunner(listOf(backend), { asked = true; true }, { _, _, _ -> guardChecked = true; null },
            gate = gate, audit = audit).run(req(listOf(contacts))).toList().last() as AgentEvent.Finished
        assertEquals(0, contacts.calls)
        assertFalse(guardChecked)
        assertFalse(asked)
        assertTrue(done.steps.any { it.kind == StepKind.DENIED && it.detail.contains("read contacts") })
        assertEquals(listOf("contacts_search" to AuditOutcome.UNAVAILABLE), audit.entries)
        assertTrue(backend.requests[1].turns.last().text.contains("read contacts"))
    }

    @Test fun reversibleSettingSkipsApprovalButSensitiveAlwaysAsks() = runTest {
        val alarm = FakeTool("alarm_set", ToolRisk.REVERSIBLE) { ToolResult("set") }
        val call = FakeTool("phone_call", ToolRisk.SENSITIVE) { ToolResult("calling") }
        val asked = mutableListOf<String>()
        val audit = Recorder()
        val backend = ScriptedBackend(call("alarm_set"), call("phone_call"), "Done.")
        AgentRunner(listOf(backend), { asked += it.toolName; false }, audit = audit, reversibleAsks = { false })
            .run(req(listOf(alarm, call))).toList()
        assertEquals(1, alarm.calls)
        assertEquals(0, call.calls)
        assertEquals(listOf("phone_call"), asked)
        assertEquals(listOf("alarm_set" to AuditOutcome.OK, "phone_call" to AuditOutcome.DENIED), audit.entries)
    }

    @Test fun everyOutcomeIsAudited() = runTest {
        val fails = FakeTool("flashlight_toggle") { ToolResult("camera in use", isError = true) }
        val sms = FakeTool("sms_send", ToolRisk.SENSITIVE) { ToolResult("sent") }
        val audit = Recorder()
        val backend = ScriptedBackend(call("flashlight_toggle"), call("sms_send"), "Sorry.")
        AgentRunner(listOf(backend), { true }, { name, _, _ -> if (name == "sms_send") "No texts" else null }, audit = audit)
            .run(req(listOf(fails, sms))).toList()
        assertEquals(listOf("flashlight_toggle" to AuditOutcome.FAILED, "sms_send" to AuditOutcome.BLOCKED), audit.entries)
    }

    @Test fun sensitiveApprovalShowsFullArguments() = runTest {
        val long = "x".repeat(200)
        val sms = FakeTool("sms_send", ToolRisk.SENSITIVE) { ToolResult("sent") }
        var shown = ""
        val backend = ScriptedBackend(call("sms_send", "{\"to\":\"Ana\",\"text\":\"$long\"}"), "Sent.")
        AgentRunner(listOf(backend), { shown = it.summary; true }).run(req(listOf(sms))).toList()
        assertEquals("to=Ana, text=$long", shown)
    }

    @Test fun permissionDialogOnlyAfterGuardrailsAndApproval() = runTest {
        val call = FakeTool("phone_call", ToolRisk.SENSITIVE) { ToolResult("calling") }
        val sms = FakeTool("sms_send", ToolRisk.SENSITIVE) { ToolResult("sent") }
        val acquired = mutableListOf<String>()
        val gate = object : ToolGate {
            override suspend fun check(tool: AgentTool, ctx: ToolContext) = Readiness.Ready
            override suspend fun acquire(tool: AgentTool, ctx: ToolContext): Readiness { acquired += tool.spec.name; return Readiness.Ready }
        }
        val backend = ScriptedBackend(call("phone_call"), call("sms_send"), "Done.")
        // phone_call is blocked by a guardrail, sms_send is turned down by the user.
        AgentRunner(listOf(backend), { false }, { name, _, _ -> if (name == "phone_call") "Never call anyone" else null }, gate = gate)
            .run(req(listOf(call, sms))).toList()
        assertEquals(emptyList<String>(), acquired)
        assertEquals(0, call.calls + sms.calls)
    }

    @Test fun personalDataAsksBeforeGoingToACloudModel() = runTest {
        val contacts = object : AgentTool {
            override val spec = ToolSpec("contacts_search", "", JsonObject(emptyMap()))
            override val risk = ToolRisk.READ
            override val personal = true
            override suspend fun run(args: JsonObject, ctx: ToolContext) = ToolResult("Ana +34 600 000 000")
        }
        val asks = mutableListOf<ApprovalRequest>()
        suspend fun runWith(model: String) {
            val r = AgentRequest(model, "You are Raven.", listOf(ChatTurn(ChatTurn.Role.USER, "Ana's number?")), listOf(contacts),
                emptyList(), RuleSet.EMPTY, ToolContext(null, "raven", null, modelRef = model), 8)
            AgentRunner(listOf(ScriptedBackend(call("contacts_search"), "Here.")), { asks += it; true }).run(r).toList()
        }
        runWith("local:qwen3.5-4b")
        assertTrue(asks.isEmpty())
        runWith("cloud:anthropic/claude-sonnet-5-5")
        assertTrue(asks.single().sharesWithCloud)
    }

    @Test fun unreadableCallGetsOneRetryThenAnswer() = runTest {
        val search = FakeTool("web_search") { ToolResult("results") }
        val backend = ScriptedBackend("<tool_call>{\"name\": \"websearch\"}</tool_call>", "Here is the answer.")
        val done = AgentRunner(listOf(backend), { true }).run(req(listOf(search))).toList().last() as AgentEvent.Finished
        assertEquals("Here is the answer.", done.answer)
        // A well-formed call to a tool this bot lacks gets a precise reason, not "could not be read".
        assertTrue(backend.requests[1].turns.last().text.contains("websearch is not available for this request"))
    }

    @Test fun blankAnswerIsAnErrorNotAnEmptyMessage() = runTest {
        val failed = runCatching { AgentRunner(listOf(ScriptedBackend("   ")), { true }).run(req(emptyList())).toList() }
        assertTrue(failed.exceptionOrNull()?.message?.contains("no answer") == true)
    }
}
