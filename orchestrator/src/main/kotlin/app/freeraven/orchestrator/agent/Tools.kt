package app.freeraven.orchestrator.agent

import kotlinx.serialization.json.JsonObject

/** How dangerous a tool is; decides whether it runs straight away or asks first. */
enum class ToolRisk { READ, REVERSIBLE, SENSITIVE }

/** What the model sees: name, one-line description, JSON Schema of the arguments. */
data class ToolSpec(val name: String, val description: String, val parameters: JsonObject)

data class Source(val title: String, val url: String)

data class ToolResult(
    val text: String,
    val isError: Boolean = false,
    /** Web pages or documents the result came from; collected into the report. */
    val sources: List<Source> = emptyList(),
    /** Image files to show the user (screenshots), not sent to the model. */
    val images: List<String> = emptyList(),
)

/** Who is running a tool, for logs and approvals. */
data class ToolContext(
    val taskId: String?,
    val botId: String?,
    val agentId: String?,
    val modelRef: String? = null,
    /** Chat the tool runs in (group hand-overs need it). */
    val conversationId: String? = null,
)

/** A function an agent or bot can call. Phone capabilities (Phase 3) implement this too. */
interface AgentTool {
    val spec: ToolSpec
    val risk: ToolRisk
    /**
     * Returns the user's personal data (contacts, calendar, location, notifications).
     * With a cloud model the result leaves the phone, so the user is asked first.
     */
    val personal: Boolean get() = false
    /**
     * What this call will actually do, in plain words, worked out before approval
     * (e.g. "Uninstall Spotify (com.spotify.music) for this user"). Shown on the approval card.
     */
    suspend fun describe(args: JsonObject): String? = null

    /** Longest a call may take; null = no limit (it waits for the user or another agent). */
    val timeoutMs: Long? get() = DEFAULT_TOOL_TIMEOUT_MS

    /** False while the tool could only fail (e.g. its model is not downloaded): it is then not offered to the model. */
    suspend fun available(): Boolean = true

    suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult
}

data class ApprovalRequest(
    val toolName: String,
    val summary: String,
    val risk: ToolRisk,
    val ctx: ToolContext,
    /** Asked because the result (personal data) would be sent to a cloud model. */
    val sharesWithCloud: Boolean = false,
    /** Asked because this guardrail says so. */
    val guardrail: String? = null,
    /** The call's arguments, one per line on the card (key to value). */
    val details: List<Pair<String, String>> = emptyList(),
    /** The tool's own plain description of the action, if it gives one (e.g. "Uninstall Spotify (…)"). */
    val described: String? = null,
)

/** Shows an approval card and waits for the user. The app provides the real one. */
fun interface ApprovalGate {
    suspend fun approve(request: ApprovalRequest): Boolean
}

/** Whether a tool can run right now (permissions, special access, Shizuku). */
sealed interface Readiness {
    data object Ready : Readiness
    /** Cannot run; [reason] is told to the model and the user. */
    data class Unavailable(val reason: String) : Readiness
}

/**
 * Phone-capability checks around every tool call.
 * Built-in tools that need nothing are always ready.
 */
fun interface ToolGate {
    /** Without side effects: is the capability on, and can it run now? Runs before guardrails. */
    suspend fun check(tool: AgentTool, ctx: ToolContext): Readiness

    /**
     * After guardrails and approval: asks Android for missing permissions through the
     * visible screen. Never runs for a call that was blocked or not approved.
     */
    suspend fun acquire(tool: AgentTool, ctx: ToolContext): Readiness = Readiness.Ready

    /** Whether the model is offered the tool at all (off in the Settings → Phone access → no). */
    suspend fun offered(tool: AgentTool): Boolean = true

    companion object {
        val OPEN = ToolGate { _, _ -> Readiness.Ready }
    }
}

enum class AuditOutcome { OK, FAILED, BLOCKED, DENIED, UNAVAILABLE }

/** Last step of every tool call: one audit-log entry (Settings → Privacy). */
fun interface AuditSink {
    suspend fun record(tool: String, summary: String, outcome: AuditOutcome, detail: String?, ctx: ToolContext)

    companion object {
        val NONE = AuditSink { _, _, _, _, _ -> }
    }
}

/** Code-level guardrail check before every tool call. */
fun interface GuardrailEnforcer {
    /** Returns null to allow, or the guardrail text that blocks the call. */
    suspend fun blocks(toolName: String, args: JsonObject, ctx: ToolContext): String?

    /** Returns the guardrail text if it requires asking the user first ("…without showing me first"). */
    suspend fun asks(toolName: String, args: JsonObject, ctx: ToolContext): String? = null

    companion object {
        val NONE = GuardrailEnforcer { _, _, _ -> null }
    }
}

/** The usual limit for a tool call (the runner may use a shorter one in tests). */
const val DEFAULT_TOOL_TIMEOUT_MS = 60_000L
