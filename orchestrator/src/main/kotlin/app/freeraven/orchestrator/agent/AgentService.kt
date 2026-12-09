package app.freeraven.orchestrator.agent

import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import app.freeraven.core.data.log.AppLog
import app.freeraven.core.data.db.AgentDao
import app.freeraven.core.data.db.AgentEntity
import app.freeraven.core.data.db.ReportDao
import app.freeraven.core.data.db.ReportEntity
import app.freeraven.core.data.db.TaskDao
import app.freeraven.core.data.db.TaskEntity
import app.freeraven.core.data.db.TaskStatus
import app.freeraven.core.model.chat.ChatTurn
import app.freeraven.inference.cloud.CloudChatBackend
import app.freeraven.inference.llm.LocalChatBackend
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

internal val agentJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

/** The sections of a report. */
@Serializable
data class ReportBody(
    val summary: String,
    val findings: String,
    val sources: List<ReportSource>,
    val steps: List<AgentStep>,
    val notVerified: String?,
)

@Serializable
data class ReportSource(val title: String, val url: String)

object ReportBuilder {
    /** Splits a Markdown answer into report sections; the whole answer becomes findings if there are no headings. */
    fun build(answer: String, sources: List<Source>, steps: List<AgentStep>): ReportBody {
        val sections = Regex("(?m)^#{1,3}\\s*(.+)$").findAll(answer).toList()
        fun section(vararg names: String): String? {
            val idx = sections.indexOfFirst { m -> names.any { m.groupValues[1].trim().startsWith(it, ignoreCase = true) } }
            if (idx < 0) return null
            val start = sections[idx].range.last + 1
            val end = sections.getOrNull(idx + 1)?.range?.first ?: answer.length
            return answer.substring(start, end).trim().ifEmpty { null }
        }
        val summary = section("Summary", "TL;DR") ?: answer.trim().split(Regex("\\n\\s*\\n")).first().take(600)
        val notVerified = section("Not verified", "Could not verify", "Unverified", "Caveats")
        return ReportBody(summary, answer.trim(), sources.map { ReportSource(it.title, it.url) }, steps, notVerified)
    }
}

/** Live state of a running task, for the task screen. */
data class LiveTask(val taskId: String, val draft: String, val thinking: Boolean, val toolRunning: String?)

/**
 * Agents: definitions, running tasks, logs and reports.
 * Runs in an app-wide scope; [RunSupervisor] can stop everything at once.
 */
@Singleton
class AgentService @Inject constructor(
    private val agents: AgentDao,
    private val tasks: TaskDao,
    private val reports: ReportDao,
    private val skills: SkillLibrary,
    private val rules: RulesRepository,
    private val tools: Set<@JvmSuppressWildcards AgentTool>,
    private val approvals: ApprovalBroker,
    private val settings: app.freeraven.core.data.SettingsRepository,
    local: LocalChatBackend,
    cloud: CloudChatBackend,
    private val gate: ToolGate,
    auditLog: AuditLog,
    guardrails: RuleGuardrails,
    private val mcp: McpRegistry,
) {
    private val runner = AgentRunner(listOf(local, cloud), approvals, guardrails, gate = gate, audit = auditLog,
        reversibleAsks = { settings.askReversible.first() })
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + kotlinx.coroutines.CoroutineExceptionHandler { _, e ->
        // Background work must never close the app; log it instead.
        app.freeraven.core.data.log.AppLog.e("AgentService", "Background error", e)
    })
    private val jobs = ConcurrentHashMap<String, Job>()

    init {
        // Tasks still "running" from before the app was killed can never finish: close them.
        scope.launch { tasks.stopAllActive(System.currentTimeMillis()) }
    }
    private val _live = MutableStateFlow<Map<String, LiveTask>>(emptyMap())
    val live: StateFlow<Map<String, LiveTask>> = _live

    val allAgents: Flow<List<AgentEntity>> = agents.observeAll()
    val recentTasks: Flow<List<TaskEntity>> = tasks.observeRecent()
    fun task(id: String): Flow<TaskEntity?> = tasks.observe(id)
    suspend fun report(taskId: String): ReportBody? = reports.forTask(taskId)?.let { agentJson.decodeFromString(ReportBody.serializer(), it.bodyJson) }

    val toolNames: List<String> get() = tools.map { it.spec.name }.sorted()

    suspend fun get(id: String) = agents.get(id)
    suspend fun save(agent: AgentEntity) = agents.upsert(agent)
    suspend fun delete(agent: AgentEntity) = agents.delete(agent)

    /** Creates the default agents once, and gives existing ones tools added later. There is no coding agent (user decision). */
    suspend fun ensureDefaults() {
        if (agents.observeAll().first().isEmpty()) {
            val now = System.currentTimeMillis()
            agents.upsert(AgentEntity("research", "Research Agent", "Searches the web, reads sources and writes a report with links.",
                modelId = null, maxSteps = 8, toolIds = listOf("web_search", "web_read", "calculator", "time_now"), createdAt = now))
            agents.upsert(AgentEntity("assistant", "Personal Assistant", "Reminders, notes, plans and daily briefings.",
                modelId = null, maxSteps = 6, toolIds = listOf("memory_save", "memory_search", "time_now", "calculator", "web_search") +
                    ASSISTANT_PHONE_TOOLS, createdAt = now + 1))
            settings.setAgentToolsVersion(AGENT_TOOLS_VERSION)
            return
        }
        // Existing installs: add the phone tools once, without re-adding any the user removed later.
        if (settings.agentToolsVersion() < AGENT_TOOLS_VERSION) {
            agents.get("assistant")?.let { a ->
                val add = ASSISTANT_PHONE_TOOLS.filter { it !in a.toolIds }
                if (add.isNotEmpty()) agents.upsert(a.copy(toolIds = a.toolIds + add))
            }
            settings.setAgentToolsVersion(AGENT_TOOLS_VERSION)
        }
    }

    fun isRunning(taskId: String) = jobs[taskId]?.isActive == true

    /**
     * Starts a task and returns its id. [modelRef] is the resolved model; the
     * caller (UI or a bot delegating) decides it.
     */
    suspend fun start(agentId: String, prompt: String, modelRef: String, conversationId: String? = null, requestedBy: String? = null): String {
        val agent = agents.get(agentId) ?: error("Unknown agent $agentId")
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        tasks.upsert(TaskEntity(id, agentId, conversationId, requestedBy, prompt.trim(), TaskStatus.RUNNING, createdAt = now, startedAt = now))
        AppLog.i("Agent", "Task started · agent ${agent.name} · model $modelRef")
        jobs[id] = scope.launch { runTask(id, agent, prompt, modelRef) }
        return id
    }

    /** Runs a task to completion and returns its answer (used when a bot delegates). */
    suspend fun runAndWait(agentId: String, prompt: String, modelRef: String, requestedBy: String?): Pair<String, String> {
        val id = start(agentId, prompt, modelRef, requestedBy = requestedBy)
        jobs[id]?.join()
        val t = tasks.get(id)
        return id to (t?.result ?: "The agent stopped without an answer.")
    }

    /** Waits for a task and returns its final row. */
    suspend fun await(taskId: String): TaskEntity? {
        jobs[taskId]?.join()
        return tasks.get(taskId)
    }

    fun stop(taskId: String) {
        val job = jobs[taskId]
        if (job != null) job.cancel()
        // No job (the app was restarted): just mark the row stopped.
        else scope.launch { tasks.get(taskId)?.let { if (it.status in ACTIVE) tasks.upsert(it.copy(status = TaskStatus.STOPPED, finishedAt = System.currentTimeMillis())) } }
    }
    fun stopAll() = jobs.values.forEach { it.cancel() }

    private suspend fun runTask(id: String, agent: AgentEntity, prompt: String, modelRef: String) {
        val stepsSoFar = mutableListOf<AgentStep>()
        var waitWatch: Job? = null
        try {
            val allowed = tools.filter { it.spec.name in agent.toolIds && gate.offered(it) } + mcp.toolsFor(agent.toolIds)
            val names = allowed.map { it.spec.name }.toSet()
            val picked = SkillSelector(skills.usable().filter { s -> names.containsAll(s.tools) }).select(prompt)
            val shortlisted = ToolShortlist.pick(prompt, allowed, picked, max = 6).ifEmpty { allowed.take(6) }
            val request = AgentRequest(
                modelRef = modelRef,
                persona = "You are ${agent.name}. ${agent.description}\nFinish with sections: ## Summary, ## Findings, ## Not verified.",
                history = listOf(ChatTurn(ChatTurn.Role.USER, prompt)),
                tools = shortlisted, skills = picked, rules = rules.ruleSetFor(agent.id),
                ctx = ToolContext(id, null, agent.id, modelRef), maxSteps = agent.maxSteps,
                strictCheck = when (settings.strictCheck.first()) {
                    "always" -> true; "cloud" -> !app.freeraven.core.model.chat.ModelRef.isLocal(modelRef); else -> false
                },
            )
            _live.update { it + (id to LiveTask(id, "", false, null)) }
            // "Needs you" while one of this task's actions waits for the user's approval.
            waitWatch = scope.launch {
                approvals.pending.map { list -> list.any { it.request.ctx.taskId == id } }.distinctUntilChanged().collect { waiting ->
                    val t = tasks.get(id) ?: return@collect
                    if (t.status == TaskStatus.RUNNING || t.status == TaskStatus.WAITING_APPROVAL) {
                        tasks.upsert(t.copy(status = if (waiting) TaskStatus.WAITING_APPROVAL else TaskStatus.RUNNING))
                    }
                }
            }
            runner.run(request).collect { ev ->
                when (ev) {
                    is AgentEvent.Draft -> _live.update { m -> m + (id to (m[id] ?: LiveTask(id, "", false, null)).copy(draft = ev.text, toolRunning = null)) }
                    is AgentEvent.Thinking -> _live.update { m -> m + (id to (m[id] ?: LiveTask(id, "", false, null)).copy(thinking = ev.active)) }
                    is AgentEvent.Thought -> Unit // agents keep thinking off
                    is AgentEvent.ToolStarted -> _live.update { m -> m + (id to (m[id] ?: LiveTask(id, "", false, null)).copy(toolRunning = "${ev.name}: ${ev.summary}")) }
                    is AgentEvent.Step -> {
                        stepsSoFar += ev.step
                        saveSteps(id, stepsSoFar, TaskStatus.RUNNING)
                    }
                    is AgentEvent.Finished -> {
                        val body = ReportBuilder.build(ev.answer, ev.sources, ev.steps)
                        reports.upsert(ReportEntity(UUID.randomUUID().toString(), id, titleFor(prompt),
                            agentJson.encodeToString(ReportBody.serializer(), body), System.currentTimeMillis()))
                        val t = tasks.get(id) ?: return@collect
                        AppLog.i("Agent", "Task done · ${ev.steps.size} steps · ${ev.sources.size} sources")
                        tasks.upsert(t.copy(status = TaskStatus.DONE, result = ev.answer,
                            stepsJson = agentJson.encodeToString(ListSerializer(AgentStep.serializer()), ev.steps), finishedAt = System.currentTimeMillis()))
                    }
                }
            }
        } catch (e: CancellationException) {
            withContext(NonCancellable) { saveSteps(id, stepsSoFar, TaskStatus.STOPPED, finished = true) }
            throw e
        } catch (e: Throwable) { // every failure, not only Exception
            stepsSoFar += AgentStep(StepKind.MODEL, detail = "Failed: ${e.message ?: e.javaClass.simpleName}", ok = false)
            AppLog.e("Agent", "Task failed: ${e.message ?: e.javaClass.simpleName}", e)
            saveSteps(id, stepsSoFar, TaskStatus.FAILED, finished = true, result = e.message)
        } finally {
            waitWatch?.cancel()
            _live.update { it - id }
            jobs.remove(id)
        }
    }

    private suspend fun saveSteps(id: String, steps: List<AgentStep>, status: TaskStatus, finished: Boolean = false, result: String? = null) {
        val t = tasks.get(id) ?: return
        tasks.upsert(t.copy(status = status, stepsJson = agentJson.encodeToString(ListSerializer(AgentStep.serializer()), steps),
            result = result ?: t.result, finishedAt = if (finished) System.currentTimeMillis() else t.finishedAt))
    }

    private fun titleFor(prompt: String) = prompt.trim().lineSequence().first().take(60)

    fun steps(task: TaskEntity): List<AgentStep> =
        runCatching { agentJson.decodeFromString(ListSerializer(AgentStep.serializer()), task.stepsJson) }.getOrDefault(emptyList())
}

/**
 * Holds approval requests until the UI answers them (approval cards in chat and
 * on the task screen). Requests nobody answers within two minutes are denied.
 */
@Singleton
class ApprovalBroker @Inject constructor() : ApprovalGate {
    data class Pending(val id: String, val request: ApprovalRequest, val answer: kotlinx.coroutines.CompletableDeferred<Boolean>)

    private val _pending = MutableStateFlow<List<Pending>>(emptyList())
    val pending: StateFlow<List<Pending>> = _pending

    override suspend fun approve(request: ApprovalRequest): Boolean {
        val p = Pending(UUID.randomUUID().toString(), request, kotlinx.coroutines.CompletableDeferred())
        _pending.update { it + p }
        AppLog.i("Approval", "Waiting for approval: ${request.toolName}")
        return try {
            kotlinx.coroutines.withTimeoutOrNull(120_000) { p.answer.await() } ?: false
        } finally {
            _pending.update { list -> list.filterNot { it.id == p.id } }
        }
    }

    fun answer(id: String, approved: Boolean) {
        _pending.value.firstOrNull { it.id == id }?.answer?.complete(approved)
    }

    /** Emergency stop: deny everything waiting. */
    fun denyAll() = _pending.value.forEach { it.answer.complete(false) }
}

private val ACTIVE = setOf(TaskStatus.QUEUED, TaskStatus.RUNNING, TaskStatus.WAITING_APPROVAL)

/** Bump when [ASSISTANT_PHONE_TOOLS] grows, so existing installs get the new tools once. */
private const val AGENT_TOOLS_VERSION = 2

/** Phone tools the Personal Assistant gets: reads, and actions that ask first. No calls or texts (opt-in per agent). */
private val ASSISTANT_PHONE_TOOLS = listOf("alarm_set", "timer_start", "calendar_read", "calendar_create_event", "contacts_search",
    "notifications_read", "sms_read", "device_status")
