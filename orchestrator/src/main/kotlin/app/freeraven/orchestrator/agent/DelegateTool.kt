package app.freeraven.orchestrator.agent

import kotlinx.serialization.json.JsonObject
import javax.inject.Inject
import javax.inject.Provider

/**
 * Lets a bot hand a multi-step job to an agent and report back.
 * Agents themselves never get this tool, so delegation cannot loop.
 */
class DelegateTool @Inject constructor(private val agents: Provider<AgentService>) : AgentTool {
    override val spec = ToolSpec(
        "agent_delegate",
        "Give a multi-step job to an agent and get its report. Agents: research (web research with sources), assistant (plans, notes, reminders).",
        schema("agent" to "research or assistant", "task" to "The job, in one or two sentences"),
    )
    override val risk = ToolRisk.READ
    // An agent can take minutes (and wait for approvals); the chat's Stop still stops it.
    override val timeoutMs: Long? get() = null

    override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
        if (ctx.agentId != null) return ToolResult("Agents cannot delegate to other agents.", isError = true)
        val agentId = args.str("agent")?.lowercase() ?: "research"
        val task = args.str("task") ?: return ToolResult("Missing task", isError = true)
        val model = ctx.modelRef ?: return ToolResult("No model is available for the agent.", isError = true)
        val service = agents.get()
        if (service.get(agentId) == null) return ToolResult("Unknown agent \"$agentId\". Use research or assistant.", isError = true)
        val taskId = service.start(agentId, task, model, conversationId = ctx.conversationId, requestedBy = ctx.botId)
        val t = try {
            service.await(taskId)
        } catch (e: kotlinx.coroutines.CancellationException) {
            service.stop(taskId) // the chat was stopped: stop the agent too
            throw e
        }
        if (t?.status != app.freeraven.core.data.db.TaskStatus.DONE) {
            return ToolResult("Agent $agentId did not finish (${t?.status?.name?.lowercase() ?: "unknown"}): ${t?.result ?: "no answer"}", isError = true)
        }
        val report = service.report(taskId)
        val sources = report?.sources.orEmpty().map { Source(it.title, it.url) }
        return ToolResult("Agent $agentId finished (task $taskId):\n${t.result.orEmpty()}", sources = sources)
    }
}
