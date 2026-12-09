package app.freeraven.ui.agents

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import app.freeraven.core.ui.components.IconAction
import app.freeraven.core.ui.components.IconTile
import app.freeraven.core.ui.components.ToolLooks
import app.freeraven.core.ui.theme.TileColors
import android.app.Application
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.freeraven.core.data.db.AgentEntity
import app.freeraven.core.data.db.TaskEntity
import app.freeraven.core.data.db.TaskStatus
import app.freeraven.core.ui.RavenIcons
import app.freeraven.core.ui.components.Avatar
import app.freeraven.core.ui.components.ButtonStyle
import app.freeraven.core.ui.components.ChipTone
import app.freeraven.core.ui.components.Hint
import app.freeraven.core.ui.components.ListRow
import app.freeraven.core.ui.components.MarkdownText
import app.freeraven.core.ui.components.RavenButton
import app.freeraven.core.ui.components.RavenCard
import app.freeraven.core.ui.components.RowDivider
import app.freeraven.core.ui.components.SectionLabel
import app.freeraven.core.ui.components.StatusChip
import app.freeraven.core.ui.theme.Raven
import app.freeraven.orchestrator.ChatService
import app.freeraven.orchestrator.agent.AgentService
import app.freeraven.orchestrator.agent.AgentStep
import app.freeraven.orchestrator.agent.LiveTask
import app.freeraven.orchestrator.agent.ReportBody
import app.freeraven.orchestrator.agent.StepKind
import app.freeraven.ui.approvals.ApprovalList
import app.freeraven.ui.chat.ModelOptions
import app.freeraven.ui.chat.ModelPickerSheet
import app.freeraven.ui.main.ScreenHeader
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import javax.inject.Inject

private val AGENT_COLORS = listOf(0xFFFFB454, 0xFF8AB4FF, 0xFFC9A8FF, 0xFF3EE0C5, 0xFFFF8FA3)

@HiltViewModel
class AgentsViewModel @Inject constructor(
    private val agents: AgentService,
    private val chat: ChatService,
) : ViewModel() {
    val list: StateFlow<List<AgentEntity>> = agents.allAgents.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val tasks: StateFlow<List<TaskEntity>> = agents.recentTasks.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val message = MutableStateFlow<String?>(null)

    init { viewModelScope.launch { agents.ensureDefaults() } }

    fun start(agent: AgentEntity, prompt: String, open: (String) -> Unit) = viewModelScope.launch {
        val model = chat.resolveDefaultModel(agent.modelId)
        if (model == null) {
            message.value = "No model is set up. Download one in Settings → Models, or add a cloud provider."
            return@launch
        }
        open(agents.start(agent.id, prompt, model))
    }
}

/** An agent's icon and tile colour, from what it is for. */
private fun agentLook(name: String): Pair<androidx.compose.ui.graphics.vector.ImageVector, Color> {
    val n = name.lowercase()
    return when {
        "research" in n -> RavenIcons.Globe to TileColors.Blue
        "personal" in n || "assistant" in n -> RavenIcons.Spark to TileColors.Purple
        "mail" in n -> RavenIcons.Mail to TileColors.Red
        "calendar" in n -> RavenIcons.Calendar to TileColors.Red
        "phone" in n -> RavenIcons.Phone to TileColors.Green
        "shop" in n -> RavenIcons.Cart to TileColors.Orange
        else -> RavenIcons.Agents to TileColors.Brand
    }
}

/** Agents tab: recent tasks with status icons, then the agents. */
@Composable
fun AgentsScreen(onTask: (String) -> Unit, onEdit: (String) -> Unit, vm: AgentsViewModel = hiltViewModel()) {
    val agents by vm.list.collectAsStateWithLifecycle()
    val tasks by vm.tasks.collectAsStateWithLifecycle()
    val msg by vm.message.collectAsStateWithLifecycle()
    var chosen by remember { mutableStateOf<AgentEntity?>(null) }
    var prompt by rememberSaveable { mutableStateOf("") }
    val names = agents.associate { it.id to it.name }
    val c = Raven.colors

    Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState())) {
        ScreenHeader("Agents", actions = { IconAction(RavenIcons.Plus, "New agent", { onEdit("new") }) })
        Column(Modifier.padding(horizontal = 16.dp)) {
            if (tasks.isNotEmpty()) {
                SectionLabel("Recent tasks")
                RavenCard {
                    tasks.take(30).forEachIndexed { i, t ->
                        if (i > 0) RowDivider()
                        val waiting = t.status == TaskStatus.WAITING_APPROVAL
                        ListRow(t.prompt.lineSequence().first().take(70),
                            subtitle = (names[t.agentId] ?: t.agentId) + " · " + when (t.status) {
                                TaskStatus.RUNNING, TaskStatus.QUEUED -> "working"
                                TaskStatus.WAITING_APPROVAL -> "needs you"
                                TaskStatus.DONE -> "report ready · " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(t.createdAt))
                                TaskStatus.FAILED -> "failed"
                                TaskStatus.STOPPED -> "stopped"
                            },
                            subtitleColor = if (waiting) c.warn else null,
                            leading = { TaskStatusTile(t.status) }, chevron = true, onClick = { onTask(t.id) })
                    }
                }
            }
            SectionLabel("Give a job to")
            RavenCard {
                agents.forEachIndexed { i, a ->
                    if (i > 0) RowDivider()
                    val (icon, color) = agentLook(a.name)
                    ListRow(a.name, subtitle = a.description, icon = icon, iconColor = color, onClick = { chosen = if (chosen?.id == a.id) null else a },
                        trailing = {
                            if (chosen?.id == a.id) Icon(RavenIcons.Check, "Selected", tint = c.accent, modifier = Modifier.size(22.dp))
                            IconAction(RavenIcons.Info, "Edit ${a.name}", { onEdit(a.id) }, tint = c.accent, size = 22.dp)
                        })
                }
            }
            chosen?.let { a ->
                Column(Modifier.padding(top = 12.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.surface1).padding(14.dp)) {
                    Text("What should ${a.name} do?", style = MaterialTheme.typography.bodySmall, color = c.muted)
                    Box(Modifier.padding(top = 4.dp)) {
                        if (prompt.isEmpty()) Text("Compare the best wireless earbuds under €150", color = c.faint, style = MaterialTheme.typography.bodyLarge)
                        BasicTextField(prompt, { prompt = it }, minLines = 2, maxLines = 6, textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.text),
                            cursorBrush = SolidColor(c.accent), modifier = Modifier.fillMaxWidth())
                    }
                }
                RavenButton("Start", { vm.start(a, prompt, onTask); prompt = "" }, Modifier.padding(top = 10.dp), enabled = prompt.isNotBlank(),
                    icon = RavenIcons.Play)
            }
            msg?.let { Hint(it) }
            Hint("Agents are workers: they plan, use tools and finish with a report. Bots in chat can hand jobs to them too.")
            RoutinesSection(onTask = onTask)
        }
    }
}

/** A task's state as an icon: spinner while working, tick when done, alert when it needs you. */
@Composable
private fun TaskStatusTile(s: TaskStatus) {
    when (s) {
        TaskStatus.RUNNING, TaskStatus.QUEUED -> Box(Modifier.size(30.dp).clip(RoundedCornerShape(8.dp)).background(Raven.colors.surface2),
            contentAlignment = Alignment.Center) {
            androidx.compose.material3.CircularProgressIndicator(Modifier.size(16.dp), color = Raven.colors.accent, strokeWidth = 2.dp, trackColor = Raven.colors.surface3)
        }
        TaskStatus.WAITING_APPROVAL -> IconTile(RavenIcons.Warn, TileColors.Orange)
        TaskStatus.DONE -> IconTile(RavenIcons.Check, TileColors.Green)
        TaskStatus.FAILED -> IconTile(RavenIcons.Warn, TileColors.Red)
        TaskStatus.STOPPED -> IconTile(RavenIcons.Stop, TileColors.Gray)
    }
}

data class TaskUi(val task: TaskEntity? = null, val live: LiveTask? = null, val steps: List<AgentStep> = emptyList(), val report: ReportBody? = null)

@HiltViewModel
class TaskViewModel @Inject constructor(saved: SavedStateHandle, private val agents: AgentService) : ViewModel() {
    private val id: String = checkNotNull(saved["id"])
    private val report = MutableStateFlow<ReportBody?>(null)

    val ui: StateFlow<TaskUi> = combine(agents.task(id), agents.live.map { it[id] }, report) { t, live, r ->
        if (t?.status == TaskStatus.DONE && r == null) viewModelScope.launch { report.value = agents.report(id) }
        TaskUi(t, live, t?.let(agents::steps).orEmpty(), r)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), TaskUi())

    fun stop() = agents.stop(id)
}

/** A task: the job, what the agent is doing as a timeline, and the report. */
@Composable
fun TaskScreen(onBack: () -> Unit, vm: TaskViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val t = ui.task
    val context = LocalContext.current
    val uri = LocalUriHandler.current
    val c = Raven.colors
    val pdfSaver = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/pdf")) { dest ->
        val r = ui.report
        if (dest != null && r != null) {
            val ok = runCatching { context.contentResolver.openOutputStream(dest)!!.use { ReportPdf.write(t?.prompt.orEmpty(), r, it) } }.isSuccess
            android.widget.Toast.makeText(context, if (ok) "Report saved as PDF" else "Could not save the PDF", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    val running = t?.status in setOf(TaskStatus.RUNNING, TaskStatus.QUEUED, TaskStatus.WAITING_APPROVAL)
    fun share(r: ReportBody) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, reportMarkdown(t?.prompt.orEmpty(), r))
        context.startActivity(Intent.createChooser(send, "Share report"))
    }
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Task", subtitle = when (t?.status) {
            TaskStatus.RUNNING, TaskStatus.QUEUED -> "Working"
            TaskStatus.WAITING_APPROVAL -> "Needs you"
            TaskStatus.DONE -> "Report ready"
            TaskStatus.FAILED -> "Failed"
            TaskStatus.STOPPED -> "Stopped"
            null -> null
        }, onBack = onBack, backLabel = "Agents", actions = {
            if (running) Text("Stop", color = c.danger, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.minimumInteractiveComponentSize().clip(RoundedCornerShape(8.dp)).clickable { vm.stop() }.padding(horizontal = 10.dp))
        })
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            Text(t?.prompt.orEmpty(), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(top = 4.dp, bottom = 4.dp))
            ApprovalList()
            // Timeline: one icon per step; the current step glows while the agent works.
            if (ui.steps.isNotEmpty() || ui.live != null) {
                SectionLabel("What the agent did")
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.surface1).padding(14.dp)) {
                    ui.steps.forEachIndexed { i, s -> TimelineStep(s, last = i == ui.steps.lastIndex && ui.live == null) }
                    ui.live?.let { live ->
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Box(Modifier.size(34.dp).clip(CircleShape).background(c.accentDim), contentAlignment = Alignment.Center) {
                                val look = live.toolRunning?.let { ToolLooks.of(it.substringBefore(':')) }
                                Icon(look?.icon ?: RavenIcons.Spark, null, tint = c.accent, modifier = Modifier.size(18.dp))
                            }
                            Column(Modifier.padding(top = 6.dp)) {
                                Text(live.toolRunning?.let { ToolLooks.of(it.substringBefore(':')).name } ?: if (live.thinking) "Thinking…" else "Working…",
                                    style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                if (live.draft.isNotBlank()) Text(live.draft.takeLast(240), style = MaterialTheme.typography.bodySmall, color = c.muted)
                            }
                        }
                    }
                }
            }
            if (t?.status == TaskStatus.FAILED) Hint("Failed: ${t.result ?: "unknown error"}")
            ui.report?.let { r ->
                Spacer(Modifier.height(20.dp))
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                    .background(Brush.linearGradient(listOf(c.accentDim, c.surface1))).padding(14.dp)) {
                    Text("Report", style = MaterialTheme.typography.titleLarge)
                    SelectionContainer { MarkdownText(r.summary, Modifier.padding(top = 6.dp)) }
                    Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ReportAction(RavenIcons.Share, "Share") { share(r) }
                        ReportAction(RavenIcons.Doc, "PDF") { pdfSaver.launch("${t?.prompt.orEmpty().lineSequence().first().take(40).ifBlank { "report" }}.pdf") }
                        ReportAction(RavenIcons.Copy, "Copy") {
                            context.getSystemService(android.content.ClipboardManager::class.java)
                                ?.setPrimaryClip(android.content.ClipData.newPlainText("Report", reportMarkdown(t?.prompt.orEmpty(), r)))
                        }
                    }
                }
                SectionLabel("Findings")
                RavenCard { SelectionContainer { MarkdownText(r.findings, Modifier.padding(14.dp)) } }
                if (r.sources.isNotEmpty()) {
                    SectionLabel("Sources")
                    RavenCard {
                        r.sources.forEachIndexed { i, s ->
                            if (i > 0) RowDivider()
                            ListRow("${i + 1}. ${s.title.ifBlank { s.url }}", subtitle = s.url, icon = RavenIcons.Globe, iconColor = TileColors.Blue,
                                chevron = true, onClick = { runCatching { uri.openUri(s.url) } })
                        }
                    }
                }
                r.notVerified?.let { SectionLabel("Not verified"); RavenCard { MarkdownText(it, Modifier.padding(14.dp)) } }
            }
            Hint("Reports stay on this phone. Share sends Markdown to the app you pick.")
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun ReportAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    val c = Raven.colors
    Column(Modifier.width(80.dp).clip(RoundedCornerShape(12.dp)).background(c.surface1).clickable(onClick = onClick).padding(vertical = 9.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Icon(icon, null, tint = c.accent, modifier = Modifier.size(22.dp))
        Text(label, style = MaterialTheme.typography.bodySmall, color = c.accent)
    }
}

/** One step on the timeline: a round icon joined to the next by a line. */
@Composable
private fun TimelineStep(s: AgentStep, last: Boolean) {
    val c = Raven.colors
    val look = s.tool?.let { ToolLooks.of(it) }
    val icon = when (s.kind) {
        StepKind.TOOL -> look?.icon ?: RavenIcons.Spark
        StepKind.MODEL -> RavenIcons.Spark
        StepKind.SKILLS -> RavenIcons.Book
        StepKind.REWRITE -> RavenIcons.Refresh
        StepKind.CHECK -> RavenIcons.Shield
        StepKind.BLOCKED, StepKind.DENIED -> RavenIcons.Warn
    }
    val bg = when {
        !s.ok -> c.dangerDim
        else -> c.accent
    }
    val fg = if (!s.ok) c.danger else c.onAccent
    Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(34.dp).clip(CircleShape).background(bg), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = fg, modifier = Modifier.size(18.dp))
            }
            if (!last) Box(Modifier.width(2.dp).weight(1f).background(c.accent.copy(alpha = 0.5f)))
        }
        Column(Modifier.padding(top = 6.dp, bottom = 14.dp)) {
            Text(stepTitle(s), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Text(s.detail.take(160) + if (s.durationMs > 0) " · ${"%.1f".format(s.durationMs / 1000.0)} s" else "",
                style = MaterialTheme.typography.bodySmall, color = c.muted)
        }
    }
}

private fun stepTitle(s: AgentStep) = when (s.kind) {
    StepKind.MODEL -> "Thought it through"
    StepKind.TOOL -> ToolLooks.of(s.tool.orEmpty()).name
    StepKind.BLOCKED -> "Blocked by a guardrail: ${ToolLooks.of(s.tool.orEmpty()).name}"
    StepKind.DENIED -> "Not done: ${ToolLooks.of(s.tool.orEmpty()).name}"
    StepKind.REWRITE -> "Followed your do rules"
    StepKind.SKILLS -> "Skills and rules applied"
    StepKind.CHECK -> if (s.ok) "Strict check passed" else "Strict check: answer rewritten"
}

fun reportMarkdown(title: String, r: ReportBody): String = buildString {
    appendLine("# ${title.lineSequence().first()}")
    appendLine(); appendLine("## Summary"); appendLine(r.summary)
    appendLine(); appendLine("## Findings"); appendLine(r.findings)
    if (r.sources.isNotEmpty()) {
        appendLine(); appendLine("## Sources")
        r.sources.forEachIndexed { i, s -> appendLine("${i + 1}. [${s.title.ifBlank { s.url }}](${s.url})") }
    }
    r.notVerified?.let { appendLine(); appendLine("## Not verified"); appendLine(it) }
}

@HiltViewModel
class AgentEditViewModel @Inject constructor(
    saved: SavedStateHandle,
    app: Application,
    private val agents: AgentService,
    val modelOptions: ModelOptions,
) : AndroidViewModel(app) {
    private val id: String = checkNotNull(saved["id"])
    val draft = MutableStateFlow<AgentEntity?>(null)
    val toolNames: List<String> get() = agents.toolNames.filter { it != "agent_delegate" && it != "ask_bot" } // agents never delegate

    init {
        viewModelScope.launch {
            draft.value = if (id == "new") AgentEntity(java.util.UUID.randomUUID().toString(), "", "", null, 6,
                listOf("web_search", "web_read", "time_now"), createdAt = System.currentTimeMillis()) else agents.get(id)
        }
    }

    fun update(f: (AgentEntity) -> AgentEntity) { draft.value?.let { draft.value = f(it) } }
    fun save(done: () -> Unit) = viewModelScope.launch { draft.value?.takeIf { it.name.isNotBlank() }?.let { agents.save(it); done() } }
    fun delete(done: () -> Unit) = viewModelScope.launch { draft.value?.let { agents.delete(it) }; done() }
}

@Composable
fun AgentEditScreen(onBack: () -> Unit, vm: AgentEditViewModel = hiltViewModel()) {
    val a by vm.draft.collectAsStateWithLifecycle()
    val options by vm.modelOptions.options.collectAsStateWithLifecycle()
    val agent = a ?: return
    var pick by remember { mutableStateOf(false) }
    val colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Raven.colors.accent, unfocusedBorderColor = Raven.colors.line)
    Column(Modifier.fillMaxSize().imePadding()) {
        ScreenHeader(if (agent.name.isBlank()) "New agent" else agent.name, onBack = onBack)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(agent.name, { v -> vm.update { it.copy(name = v.take(40)) } }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true, colors = colors)
            OutlinedTextField(agent.description, { v -> vm.update { it.copy(description = v.take(300)) } }, Modifier.fillMaxWidth(),
                label = { Text("What it does") }, minLines = 2, colors = colors)
            SectionLabel("Settings")
            RavenCard {
                ListRow("Model", icon = RavenIcons.Cpu, iconColor = TileColors.Indigo, chevron = true,
                    value = agent.modelId?.let { ref -> options.firstOrNull { it.ref == ref }?.label ?: "Not available" } ?: "App default", onClick = { pick = true })
                RowDivider()
                ListRow("Most steps per task", subtitle = "More steps = more thorough but slower", icon = RavenIcons.Sliders, iconColor = TileColors.Gray,
                    trailing = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            StatusChip("−", ChipTone.Neutral, onClick = { vm.update { it.copy(maxSteps = (it.maxSteps - 1).coerceAtLeast(2)) } })
                            Text("  ${agent.maxSteps}  ")
                            StatusChip("+", ChipTone.Neutral, onClick = { vm.update { it.copy(maxSteps = (it.maxSteps + 1).coerceAtMost(20)) } })
                        }
                    })
            }
            SectionLabel("Tools it may use")
            RavenCard {
                vm.toolNames.forEachIndexed { i, n ->
                    if (i > 0) RowDivider()
                    val look = ToolLooks.of(n)
                    ListRow(look.name, icon = look.icon, iconColor = look.color, trailing = {
                        app.freeraven.core.ui.components.RavenSwitch(n in agent.toolIds, { on -> vm.update { it.copy(toolIds = if (on) it.toolIds + n else it.toolIds - n) } })
                    })
                }
            }
            Hint("Calls, texts and system changes always ask before they run. Your guardrails always apply.")
            RavenButton("Save", { vm.save(onBack) }, enabled = agent.name.isNotBlank())
            RavenButton("Delete agent", { vm.delete(onBack) }, style = ButtonStyle.Danger)
        }
    }
    if (pick) ModelPickerSheet(options, agent.modelId, allowDefault = true, onDismiss = { pick = false }) { ref -> vm.update { it.copy(modelId = ref) }; pick = false }
}
