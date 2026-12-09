package app.freeraven.orchestrator.agent

import app.freeraven.core.data.log.AppLog
import app.freeraven.core.model.chat.ChatBackend
import app.freeraven.core.model.chat.ChatBackendException
import app.freeraven.core.model.chat.ChatEvent
import app.freeraven.core.model.chat.ChatRequest
import app.freeraven.core.model.chat.ChatTurn
import app.freeraven.core.model.chat.FinishReason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

data class AgentRequest(
    val modelRef: String,
    val persona: String,
    /** Conversation so far; the last turn is the user's request. */
    val history: List<ChatTurn>,
    /** Tools this bot/agent is allowed to use (already shortlisted). */
    val tools: List<AgentTool>,
    val skills: List<Skill>,
    val rules: RuleSet,
    val ctx: ToolContext,
    val maxSteps: Int = 8,
    /** Check the final answer against content guardrails. */
    val strictCheck: Boolean = false,
    /** Let the model think before answering (the chat's Thinking switch). */
    val thinking: Boolean = false,
    /** Photos sent with the request (files on the phone), for models that can see. */
    val images: List<String> = emptyList(),
)

@Serializable
enum class StepKind { MODEL, TOOL, BLOCKED, DENIED, REWRITE, SKILLS, CHECK }

/** One line of the task log. */
@Serializable
data class AgentStep(
    val kind: StepKind,
    val tool: String? = null,
    val detail: String,
    val ok: Boolean = true,
    val durationMs: Long = 0,
)

enum class StopReason { ANSWERED, STEP_LIMIT, REFUSED }

sealed interface AgentEvent {
    /** The visible part of what the model is writing right now (tool-call markup removed). */
    data class Draft(val text: String) : AgentEvent
    data class Thinking(val active: Boolean) : AgentEvent
    /** Live thinking text (only with thinking on). */
    data class Thought(val text: String) : AgentEvent
    data class ToolStarted(val name: String, val summary: String) : AgentEvent
    data class Step(val step: AgentStep) : AgentEvent
    data class Finished(val answer: String, val sources: List<Source>, val steps: List<AgentStep>, val reason: StopReason,
                        val images: List<String> = emptyList(),
                        /** How the last model reply ended (token limit, full context). */
                        val modelFinish: FinishReason = FinishReason.STOP) : AgentEvent
}

/**
 * The plan → act → observe loop shared by bots in chat and by agents.
 *
 * Each model turn is streamed; if it ends in a tool call the tool runs (after
 * the guardrail check and, for non-read tools, the user's approval) and its
 * result goes back to the model. Do rules that are steps rather than words
 * (fact-check, summary, answer format) run after the first answer, with one
 * extra round at most so replies stay quick on the phone.
 */
class AgentRunner(
    private val backends: List<ChatBackend>,
    private val approvals: ApprovalGate,
    private val guardrails: GuardrailEnforcer = GuardrailEnforcer.NONE,
    private val toolTimeoutMs: Long = 60_000,
    private val gate: ToolGate = ToolGate.OPEN,
    private val audit: AuditSink = AuditSink.NONE,
    /** Whether REVERSIBLE tools ask first (user setting). SENSITIVE tools always ask. */
    private val reversibleAsks: suspend () -> Boolean = { true },
) {
    fun run(req: AgentRequest): Flow<AgentEvent> = flow {
        val backend = backends.firstOrNull { it.handles(req.modelRef) }
            ?: throw ChatBackendException("No backend for ${req.modelRef}")
        val toolsByName = req.tools.associateBy { it.spec.name }
        val system = PromptBuilder.build(req.persona, req.rules, req.skills, req.tools.map { it.spec })
        val turns = req.history.toMutableList()
        val steps = mutableListOf<AgentStep>()
        if (req.skills.isNotEmpty() || !req.rules.isEmpty) {
            val parts = buildList {
                if (req.skills.isNotEmpty()) add("Skills: " + req.skills.joinToString { it.name })
                if (req.rules.guardrails.isNotEmpty()) add("${req.rules.guardrails.size} guardrail(s)")
                if (req.rules.doRules.isNotEmpty()) add("${req.rules.doRules.size} do rule(s)")
            }
            steps += AgentStep(StepKind.SKILLS, detail = parts.joinToString(" · "))
            emit(AgentEvent.Step(steps.last()))
        }
        val sources = mutableListOf<Source>()
        val images = mutableListOf<String>()
        var answer: String? = null
        var reason = StopReason.ANSWERED
        var usedTools = false
        var postStepDone = false
        var formatRetried = false
        var lastFinish = FinishReason.STOP
        var step = 0
        /** Calls that failed in this run (name + arguments → why), so they are not run again. */
        val failed = HashMap<String, String>()

        while (answer == null) {
            step++
            val atLimit = step > req.maxSteps
            if (atLimit) turns += ChatTurn(ChatTurn.Role.USER, "You have used all your steps. Answer now with what you have, without <tool_call>.")
            val started = System.currentTimeMillis()
            // Photos go with the user's message only, on the first model turn (later turns end in a tool result).
            val (raw, finish) = modelTurn(backend, ChatRequest(req.modelRef, system, turns.toList(), thinking = req.thinking,
                images = if (step == 1) req.images else emptyList()))
            steps += AgentStep(StepKind.MODEL, detail = "model turn $step", durationMs = System.currentTimeMillis() - started)
            lastFinish = finish
            AppLog.d("Agent", "Model turn $step: ${raw.length} chars, ended ${finish.name.lowercase()}")
            if (finish == FinishReason.REFUSED) {
                answer = raw.ifBlank { "The model's provider declined this request." }
                reason = StopReason.REFUSED
                break
            }

            val parsed = if (atLimit) ParsedReply(emptyList(), raw) else ToolProtocol.parse(raw, toolsByName.keys)
            if (parsed.unreadable) AppLog.w("Agent", parsed.unknownTool?.let { "Model called \"$it\", which is not available here" } ?: "Model wrote a tool call that could not be read")
            if (parsed.calls.isEmpty() && parsed.unreadable && !formatRetried && !atLimit) {
                // The model tried to use a tool but the call could not be read, or the tool is not
                // available to this bot: one retry with a precise reason.
                formatRetried = true
                turns += ChatTurn(ChatTurn.Role.ASSISTANT, raw.trim())
                turns += ChatTurn(ChatTurn.Role.USER, parsed.unknownTool?.let { name ->
                    ToolProtocol.toolResponse(name, ToolResult("$name is not available for this request. Available tools: " +
                        toolsByName.keys.sorted().joinToString().ifEmpty { "none" } + ". Use one of those, or answer without a tool.", isError = true))
                } ?: ToolProtocol.FORMAT_REMINDER)
                steps += AgentStep(StepKind.REWRITE, detail = "Tool call could not be read; asked again", ok = false)
                emit(AgentEvent.Step(steps.last()))
                emit(AgentEvent.Draft(""))
                continue
            }
            if (parsed.calls.isEmpty()) {
                var text = parsed.text
                if (atLimit) reason = StopReason.STEP_LIMIT
                // Do-rule steps: one extra round at most.
                val follow = if (!postStepDone && !atLimit) postStepInstruction(req.rules, text, usedTools, toolsByName.keys) else null
                if (follow != null) {
                    postStepDone = true
                    turns += ChatTurn(ChatTurn.Role.ASSISTANT, raw.trim())
                    turns += ChatTurn(ChatTurn.Role.USER, follow)
                    steps += AgentStep(StepKind.REWRITE, detail = follow)
                    emit(AgentEvent.Step(steps.last()))
                    emit(AgentEvent.Draft(""))
                    continue
                }
                answer = text
                break
            }

            usedTools = true
            val call = parsed.calls.first() // one tool at a time keeps small models on track
            turns += ChatTurn(ChatTurn.Role.ASSISTANT, raw.trim())
            // Small models retry a failing call word for word: run it once, then say it failed.
            val signature = call.name + call.arguments.toString()
            val result = failed[signature]?.let { why ->
                AppLog.i("Tool", "${call.name} not retried: the same call already failed")
                ToolResult("This exact call already failed: $why Do not try it again. Tell the user what went wrong, or try something different.", isError = true)
            } ?: execute(call, toolsByName.getValue(call.name), req.ctx, steps).also { r ->
                if (r.isError) failed[signature] = r.text.lineSequence().firstOrNull().orEmpty().take(300)
            }
            sources += result.sources
            images += result.images
            turns += ChatTurn(ChatTurn.Role.USER, ToolProtocol.toolResponse(call.name, result))
        }

        // Never show tool-call markup (e.g. at the step limit, or a call that was never readable).
        var final = AgentRunner.visiblePart(answer!!).trim()
        if (final.isBlank() && reason == StopReason.STEP_LIMIT) {
            final = "I used all my steps before I could finish. Ask me to continue, or narrow the request."
        }
        // Never save a blank reply as if it were an answer: say why.
        if (final.isBlank()) throw ChatBackendException(when (lastFinish) {
            FinishReason.LENGTH -> "The model reached its length limit before answering. Tap Regenerate, or try another model."
            FinishReason.CONTEXT_FULL -> "The conversation no longer fits in the model's memory. Start a new chat, or turn on summaries."
            else -> "The model gave no answer. Tap Regenerate, or try another model."
        })
        if (req.strictCheck && req.rules.guardrails.isNotEmpty() && reason != StopReason.REFUSED && final.isNotEmpty()) {
            final = strictCheck(backend, req, system, turns, final, steps)
        }
        emit(AgentEvent.Finished(final, sources.distinctBy { it.url }, steps, reason, images.distinct(), lastFinish))
    }

    /**
     * Asks for a one-word verdict on the answer against the guardrails; only when
     * it reports a problem is the answer rewritten (one extra turn), so a clean
     * answer costs a few tokens.
     */
    private suspend fun FlowCollector<AgentEvent>.strictCheck(
        backend: ChatBackend, req: AgentRequest, system: String, turns: MutableList<ChatTurn>, answer: String, steps: MutableList<AgentStep>,
    ): String {
        val started = System.currentTimeMillis()
        val check = turns + ChatTurn(ChatTurn.Role.ASSISTANT, answer) + ChatTurn(ChatTurn.Role.USER,
            "Check your last answer against the guardrails at the top. Reply with only OK if it breaks none, otherwise only the number of the guardrail it breaks.")
        // A strict check that fails must not cost the user their answer.
        val verdict = runCatching { silentTurn(backend, ChatRequest(req.modelRef, system, check)).first }.getOrElse { return answer }
        if (STRICT_OK.containsMatchIn(verdict.trim().take(20))) {
            steps += AgentStep(StepKind.CHECK, detail = "Strict check: no guardrail broken", durationMs = System.currentTimeMillis() - started)
            emit(AgentEvent.Step(steps.last()))
            return answer
        }
        val rewrite = check + ChatTurn(ChatTurn.Role.ASSISTANT, verdict) + ChatTurn(ChatTurn.Role.USER,
            "Rewrite your answer so it breaks no guardrail. Give only the corrected answer.")
        emit(AgentEvent.Draft(""))
        val (fixed, _) = modelTurn(backend, ChatRequest(req.modelRef, system, rewrite))
        steps += AgentStep(StepKind.CHECK, detail = "Strict check: rewrote the answer (guardrail ${verdict.trim().take(10)})",
            ok = false, durationMs = System.currentTimeMillis() - started)
        emit(AgentEvent.Step(steps.last()))
        return AgentRunner.visiblePart(fixed).ifBlank { answer }
    }

    /** A model turn whose text is not shown to the user. */
    private suspend fun silentTurn(backend: ChatBackend, request: ChatRequest): Pair<String, FinishReason> {
        val text = StringBuilder()
        var finish = FinishReason.STOP
        backend.stream(request).collect { ev ->
            when (ev) {
                is ChatEvent.Text -> text.append(ev.text)
                is ChatEvent.Finished -> finish = ev.reason
                else -> Unit
            }
        }
        return text.toString() to finish
    }

    /** Streams one model reply, emitting drafts; returns the full raw text and how it ended. */
    private suspend fun FlowCollector<AgentEvent>.modelTurn(backend: ChatBackend, request: ChatRequest): Pair<String, FinishReason> {
        val text = StringBuilder()
        var finish = FinishReason.STOP
        backend.stream(request).collect { ev ->
            when (ev) {
                is ChatEvent.Text -> {
                    text.append(ev.text)
                    emit(AgentEvent.Draft(visiblePart(text.toString())))
                }
                is ChatEvent.Thinking -> emit(AgentEvent.Thinking(ev.active))
                is ChatEvent.ThoughtText -> emit(AgentEvent.Thought(ev.text))
                is ChatEvent.Finished -> finish = ev.reason
            }
        }
        return text.toString() to finish
    }

    /**
     * The fixed check sequence for every tool call, all in code:
     * 1. check (on, special access, screen) → 2. guardrails → 3. approval (SENSITIVE always,
     * REVERSIBLE per setting, personal data before it goes to a cloud model) →
     * 4. acquire (Android permission dialog) → 5. run → 6. audit.
     * The model never decides a tool's risk, and nothing is asked of Android for a call
     * that a guardrail blocks or the user turns down.
     */
    private suspend fun FlowCollector<AgentEvent>.execute(call: ToolCall, tool: AgentTool, ctx: ToolContext, steps: MutableList<AgentStep>): ToolResult {
        // Sensitive actions show every argument in full on the approval card.
        val summary = runCatching { tool.describe(call.arguments) }.getOrNull()
            ?: summarize(call.arguments, full = tool.risk == ToolRisk.SENSITIVE)
        (gate.check(tool, ctx) as? Readiness.Unavailable)?.let { return unavailable(call, summary, it, ctx, steps) }
        guardrails.blocks(call.name, call.arguments, ctx)?.let { rule ->
            AppLog.i("Tool", "${call.name} blocked by a guardrail")
            steps += AgentStep(StepKind.BLOCKED, call.name, "Blocked by guardrail: $rule", ok = false)
            emit(AgentEvent.Step(steps.last()))
            audit.record(call.name, summary, AuditOutcome.BLOCKED, rule, ctx)
            return ToolResult("Blocked by the user's guardrail: \"$rule\". Do not try again. Tell the user this guardrail stopped it.", isError = true)
        }
        val toCloud = tool.personal && ctx.modelRef?.startsWith("cloud:") == true
        val guardAsk = guardrails.asks(call.name, call.arguments, ctx)
        val mustAsk = toCloud || guardAsk != null || when (tool.risk) {
            ToolRisk.SENSITIVE -> true
            ToolRisk.REVERSIBLE -> reversibleAsks()
            ToolRisk.READ -> false
        }
        // The card shows each argument on its own line, in full for sensitive actions.
        val details = call.arguments.entries.map { (k, v) ->
            val text = (v as? kotlinx.serialization.json.JsonPrimitive)?.content ?: v.toString()
            k to if (tool.risk == ToolRisk.SENSITIVE) text else text.take(200)
        }
        if (mustAsk && !approvals.approve(ApprovalRequest(call.name, summary, tool.risk, ctx, sharesWithCloud = toCloud, guardrail = guardAsk,
                details = details, described = runCatching { tool.describe(call.arguments) }.getOrNull()))) {
            AppLog.i("Tool", "${call.name} not approved")
            steps += AgentStep(StepKind.DENIED, call.name, "Not approved: $summary", ok = false)
            emit(AgentEvent.Step(steps.last()))
            audit.record(call.name, summary, AuditOutcome.DENIED, null, ctx)
            return ToolResult("The user did not approve this action. Do not retry it; continue without it.", isError = true)
        }
        (gate.acquire(tool, ctx) as? Readiness.Unavailable)?.let { return unavailable(call, summary, it, ctx, steps) }
        emit(AgentEvent.ToolStarted(call.name, summary))
        val started = System.currentTimeMillis()
        val result = try {
            val limit = tool.timeoutMs?.let { if (it == DEFAULT_TOOL_TIMEOUT_MS) toolTimeoutMs else it }
            if (limit != null) withTimeout(limit) { tool.run(call.arguments, ctx) } else tool.run(call.arguments, ctx)
        } catch (e: TimeoutCancellationException) {
            ToolResult("The tool took too long and was stopped.", isError = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // Errors too (out of memory on a big photo, a class that failed to load): one broken tool
            // must not end the whole reply; the model hears what went wrong and carries on.
            AppLog.e("Tool", "${call.name} crashed: ${AppLog.reason(e)}", e)
            ToolResult("Tool error: ${e.message ?: e.javaClass.simpleName}", isError = true)
        }
        steps += AgentStep(StepKind.TOOL, call.name, "$summary → ${result.text.lineSequence().firstOrNull().orEmpty().take(120)}",
            ok = !result.isError, durationMs = System.currentTimeMillis() - started)
        if (result.isError) AppLog.w("Tool", "${call.name} failed after ${System.currentTimeMillis() - started} ms: ${result.text.lineSequence().firstOrNull().orEmpty().take(200)}")
        else AppLog.i("Tool", "${call.name} OK in ${System.currentTimeMillis() - started} ms")
        emit(AgentEvent.Step(steps.last()))
        audit.record(call.name, summary, if (result.isError) AuditOutcome.FAILED else AuditOutcome.OK,
            result.text.lineSequence().firstOrNull()?.take(200), ctx)
        return result
    }

    private suspend fun FlowCollector<AgentEvent>.unavailable(
        call: ToolCall, summary: String, u: Readiness.Unavailable, ctx: ToolContext, steps: MutableList<AgentStep>,
    ): ToolResult {
        AppLog.w("Tool", "${call.name} not available: ${u.reason}")
        steps += AgentStep(StepKind.DENIED, call.name, "Not available: ${u.reason}", ok = false)
        emit(AgentEvent.Step(steps.last()))
        audit.record(call.name, summary, AuditOutcome.UNAVAILABLE, u.reason, ctx)
        return ToolResult("This action is not available right now: ${u.reason} Tell the user.", isError = true)
    }

    companion object {
        private val STRICT_OK = Regex("^\\W*ok\\b", RegexOption.IGNORE_CASE)

        /** Text before any tool-call markup, so the user never sees raw JSON. */
        // Qwen/Granite JSON, Mistral, fenced JSON, Qwen3.5/Nemotron XML, LFM Python-style.
        private val MARKERS = listOf("<tool_call>", "[TOOL_CALLS]", "```json", "<function=", "<|tool_call_start|>")

        fun visiblePart(raw: String): String {
            val cut = MARKERS.map { raw.indexOf(it) }.filter { it >= 0 }.minOrNull()
            var head = if (cut != null) raw.substring(0, cut) else raw
            // While streaming, a marker can be half-received ("<tool_c"); hold that back too.
            val partial = MARKERS.maxOf { m -> (minOf(m.length - 1, head.length) downTo 1).firstOrNull { head.endsWith(m.substring(0, it)) } ?: 0 }
            head = head.substring(0, head.length - partial)
            return if (head.trimStart().startsWith("{")) "" else head.trim()
        }

        fun summarize(args: JsonObject, full: Boolean = false): String =
            args.entries.joinToString(", ") { (k, v) ->
                val text = (v as? kotlinx.serialization.json.JsonPrimitive)?.content ?: v.toString()
                "$k=" + if (full) text else text.take(60)
            }.ifEmpty { "no arguments" }

        /**
         * The single follow-up turn that turns do rules into steps, or null when the
         * answer already complies.
         */
        fun postStepInstruction(rules: RuleSet, answer: String, usedTools: Boolean, tools: Set<String>): String? {
            val asks = mutableListOf<String>()
            if (rules.wantsFactCheck && !usedTools && "web_search" in tools) {
                asks += "Fact-check the main claims with web_search before you finish, and add the sources."
            }
            rules.answerFormat?.let { sections ->
                val missing = sections.filter { !answer.contains(it, ignoreCase = true) }
                if (missing.isNotEmpty()) asks += "Use exactly these sections, in this order: ${sections.joinToString(" / ")}."
            }
            if (rules.wantsSummary && !answer.contains("summary", ignoreCase = true)) {
                asks += "End with a short section titled Summary."
            }
            if (asks.isEmpty()) return null
            return "Before you finish, follow the user's do rules: " + asks.joinToString(" ") + " Then give the complete final answer."
        }
    }
}
