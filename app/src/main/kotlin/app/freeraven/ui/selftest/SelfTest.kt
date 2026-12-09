package app.freeraven.ui.selftest

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.freeraven.capabilities.CapabilityRegistry
import app.freeraven.capabilities.CapabilityStatus
import app.freeraven.capabilities.Parsing
import app.freeraven.capabilities.tools.GallerySearchTool
import app.freeraven.core.data.SettingsRepository
import app.freeraven.core.data.db.ModelCategory
import app.freeraven.core.data.db.PhotoDao
import app.freeraven.core.data.log.AppLog
import app.freeraven.core.model.ModelRepository
import app.freeraven.core.model.chat.ChatEvent
import app.freeraven.core.model.chat.ChatRequest
import app.freeraven.core.model.chat.ChatTurn
import app.freeraven.core.model.chat.ModelRef
import app.freeraven.core.ui.RavenIcons
import app.freeraven.core.ui.components.ListRow
import app.freeraven.core.ui.components.MarkdownParser
import app.freeraven.core.ui.components.RavenButton
import app.freeraven.core.ui.components.RavenCard
import app.freeraven.core.ui.components.RavenSwitch
import app.freeraven.core.ui.components.RowDivider
import app.freeraven.core.ui.components.SectionLabel
import app.freeraven.core.ui.components.Hint
import app.freeraven.core.ui.components.ButtonStyle
import app.freeraven.core.ui.components.ToolLooks
import app.freeraven.core.ui.theme.Raven
import app.freeraven.core.ui.theme.TileColors
import app.freeraven.gallery.GalleryPrefs
import app.freeraven.gallery.SiglipModel
import app.freeraven.inference.llm.LocalChatBackend
import app.freeraven.orchestrator.BotRepository
import app.freeraven.orchestrator.agent.AgentEvent
import app.freeraven.orchestrator.agent.AgentRequest
import app.freeraven.orchestrator.agent.AgentRunner
import app.freeraven.orchestrator.agent.AgentTool
import app.freeraven.orchestrator.agent.GuardrailParser
import app.freeraven.orchestrator.agent.KnowledgeChunker
import app.freeraven.orchestrator.agent.PhoneTool
import app.freeraven.orchestrator.agent.ReportBuilder
import app.freeraven.orchestrator.agent.RuleSet
import app.freeraven.orchestrator.agent.SkillSelector
import app.freeraven.orchestrator.agent.StepKind
import app.freeraven.orchestrator.agent.ToolContext
import app.freeraven.orchestrator.agent.ToolProtocol
import app.freeraven.orchestrator.agent.ToolRisk
import app.freeraven.shell.ShizukuManager
import app.freeraven.ui.main.ScreenHeader
import app.freeraven.voice.SpeechText
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

enum class Outcome { PASS, WARN, FAIL, INFO }

/** One check: where it belongs, what it checked, how it went, and a short reason (never personal data). */
data class CheckResult(val section: String, val name: String, val outcome: Outcome, val detail: String = "", val ms: Long = 0)

/**
 * Self-test (Settings → Self-test). Runs on the phone itself, so it uses Android's own regex engine,
 * the installed models, the granted permissions and the real Android version: exactly where bugs that
 * pass on a PC show up. Read-only: it never sets alarms, sends texts or changes settings, and the report
 * contains counts and pass/fail only, never contacts, messages or photos.
 */
@Singleton
class SelfTestRunner @Inject constructor(
    @ApplicationContext private val context: Context,
    private val tools: Set<@JvmSuppressWildcards AgentTool>,
    private val registry: CapabilityRegistry,
    private val models: ModelRepository,
    private val settings: SettingsRepository,
    private val local: LocalChatBackend,
    private val bots: BotRepository,
    private val galleryPrefs: GalleryPrefs,
    private val photos: PhotoDao,
    private val shizuku: ShizukuManager,
) {
    private val ctx = ToolContext(taskId = null, botId = "self-test", agentId = null)

    suspend fun run(includeModel: Boolean, report: (CheckResult) -> Unit) {
        AppLog.i("SelfTest", "Self-test started" + if (includeModel) " (with model tests)" else "")
        textProcessing(report)
        appChecks(report)
        phoneAccess(report)
        readOnlyTools(report)
        modelChecks(report)
        if (includeModel) liveModel(report)
        AppLog.i("SelfTest", "Self-test finished")
    }

    /** Runs [block]; a crash, wrong answer or timeout becomes a FAIL with the reason, never a crash of the test. */
    private suspend fun check(section: String, name: String, report: (CheckResult) -> Unit, timeoutMs: Long = 60_000,
                              block: suspend () -> Pair<Outcome, String>) {
        val start = System.currentTimeMillis()
        val r = try {
            val (o, d) = withTimeoutOrNull(timeoutMs) { block() } ?: (Outcome.FAIL to "Took longer than ${timeoutMs / 1000} s")
            CheckResult(section, name, o, d, System.currentTimeMillis() - start)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            CheckResult(section, name, Outcome.FAIL, "${e.javaClass.simpleName}: ${e.message ?: ""}".take(200), System.currentTimeMillis() - start)
        }
        val line = "${r.outcome} · $section · $name · ${r.detail} · ${r.ms} ms"
        if (r.outcome == Outcome.FAIL) AppLog.w("SelfTest", line) else AppLog.i("SelfTest", line)
        report(r)
    }

    private fun expect(ok: Boolean, what: String) = if (ok) Outcome.PASS to "" else Outcome.FAIL to what

    // ---- 1. Text processing: every parser that uses Android's regex engine (where the photo-search bug was).
    private suspend fun textProcessing(report: (CheckResult) -> Unit) {
        val s = "Text processing"
        val known = setOf("t")
        check(s, "Tool calls: JSON (Qwen, Granite)", report) {
            expect(ToolProtocol.parse("<tool_call>{\"name\":\"t\",\"arguments\":{\"a\":1}}</tool_call>", known).calls.size == 1, "call not read")
        }
        check(s, "Tool calls: XML (Qwen3.5, Nemotron)", report) {
            expect(ToolProtocol.parse("<tool_call>\n<function=t>\n<parameter=a>\n1\n</parameter>\n</function>\n</tool_call>", known).calls.size == 1, "call not read")
        }
        check(s, "Tool calls: Python style (LFM2.5)", report) {
            expect(ToolProtocol.parse("<|tool_call_start|>[t(a='x, y')]<|tool_call_end|>", known).calls.size == 1, "call not read")
        }
        check(s, "Tool calls: Mistral", report) {
            expect(ToolProtocol.parse("[TOOL_CALLS][{\"name\":\"t\",\"arguments\":{}}]", known).calls.size == 1, "call not read")
        }
        check(s, "Tool-call code hidden from chat", report) {
            expect(AgentRunner.visiblePart("Sure. <function=t><parameter=a>") == "Sure.", "markup would show")
        }
        check(s, "Control tokens removed", report) {
            expect(LocalChatBackend.stripControlTokens("<|im_start|>hi<|im_end|>") == "hi", "tokens left in text")
        }
        check(s, "Clock times and durations", report) {
            expect(Parsing.clockTime("6:45 pm") == (18 to 45) && Parsing.durationSeconds("1h30m") == 5400, "wrong time")
        }
        check(s, "Alarm times in words", report) {
            val now = LocalDateTime.of(2026, 1, 5, 21, 0)
            expect(Parsing.alarmTime("in 20 minutes", now)?.minute == 20 && Parsing.alarmTime("tomorrow 7am", now)?.hour == 7, "not understood")
        }
        check(s, "Repeat days (mon-fri)", report) { expect(Parsing.weekDays("mon-fri")?.size == 5, "wrong days") }
        check(s, "Dates (next friday at 6pm)", report) {
            expect(Parsing.dateTime("next friday at 6pm", LocalDate.of(2026, 1, 5)) != null, "not understood")
        }
        check(s, "Phone numbers", report) {
            expect(Parsing.phoneNumber("+92 300 1234567") != null && Parsing.phoneNumber("*#06#") == null, "wrong result")
        }
        check(s, "Photo dates (last week)", report) {
            expect(GallerySearchTool.dateBound("last week", LocalDate.of(2026, 1, 7), end = false) != null, "not understood")
        }
        check(s, "Read-aloud cleanup", report) {
            val t = SpeechText.clean("**Hello** [link](https://x.org) `code`")
            expect(t.isNotBlank() && '*' !in t && "https" !in t, "markup left in speech")
        }
        check(s, "Markdown", report) { expect(MarkdownParser.blocks("# Title\n- one\n- two\n\nText").size >= 2, "not parsed") }
        check(s, "Guardrails", report) {
            expect(GuardrailParser.parse("Never call anyone after 10 pm").rule != null, "rule not understood")
        }
        check(s, "Do rules", report) {
            val r = RuleSet(emptyList(), listOf("Answer format: Answer / Why", "Fact-check claims", "End with a summary"))
            expect(r.answerFormat?.size == 2 && r.wantsFactCheck && r.wantsSummary, "rule not understood")
        }
        check(s, "Reports", report) {
            expect(ReportBuilder.build("## Summary\nShort.\n## Findings\nLong.", emptyList(), emptyList()).summary == "Short.", "sections not found")
        }
        check(s, "Knowledge files", report) {
            expect(KnowledgeChunker.split("One. Two. Three.\n\nFour five.").isNotEmpty(), "not split")
        }
        check(s, "Skill matching", report) { expect(SkillSelector.tokens("Set alarms for mornings").isNotEmpty(), "no words") }
    }

    // ---- 2. App basics.
    private suspend fun appChecks(report: (CheckResult) -> Unit) {
        val s = "App"
        check(s, "Database", report) {
            val n = bots.bots.first().size
            if (n > 0) Outcome.PASS to "$n bots" else Outcome.FAIL to "no bots found"
        }
        check(s, "Notifications allowed", report) {
            val ok = ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            if (ok) Outcome.PASS to "" else Outcome.WARN to "off: approvals and background tasks cannot alert you"
        }
        check(s, "Shizuku", report) {
            shizuku.refresh()
            val st = shizuku.state.value.name.lowercase().replace('_', ' ')
            if (shizuku.usable) Outcome.PASS to st else Outcome.INFO to "$st (system switches open Settings instead)"
        }
    }

    // ---- 3. Phone access: every function's state. Nothing is asked or changed.
    private suspend fun phoneAccess(report: (CheckResult) -> Unit) {
        val s = "Phone access"
        registry.refresh()
        for (item in registry.items.first()) {
            check(s, ToolLooks.of(item.name).name, report) {
                val restricted = item.askedBefore && item.missingPermissions.any { it in CapabilityRegistry.RESTRICTED }
                when (item.status) {
                    CapabilityStatus.READY -> Outcome.PASS to "ready"
                    CapabilityStatus.OFF -> Outcome.INFO to "turned off"
                    CapabilityStatus.ASKS_FIRST_USE ->
                        if (restricted) Outcome.FAIL to "blocked by Android: App info → ⋮ → Allow restricted settings"
                        else Outcome.INFO to "permission not asked yet"
                    CapabilityStatus.NEEDS_ACCESS -> Outcome.WARN to "needs notification access"
                    CapabilityStatus.NEEDS_FOLDER -> Outcome.INFO to "no shared folder yet"
                    CapabilityStatus.NEEDS_SHIZUKU -> Outcome.INFO to "needs Shizuku"
                    CapabilityStatus.SETTINGS_ONLY -> Outcome.INFO to "opens Settings (no Shizuku)"
                }
            }
        }
    }

    // ---- 4. Read-only tools, run for real. Only counts are reported.
    private suspend fun readOnlyTools(report: (CheckResult) -> Unit) {
        val s = "Tools (read-only, run for real)"
        val runs = linkedMapOf(
            "time_now" to emptyMap<String, String>(),
            "calculator" to mapOf("expression" to "(120*0.15)+120"),
            "device_status" to emptyMap<String, String>(),
            "calendar_read" to mapOf("from" to "today"),
            "contacts_search" to mapOf("name" to "a"),
            "sms_read" to mapOf("limit" to "1"),
            "notifications_read" to mapOf("limit" to "1"),
            "media_control" to mapOf("action" to "status"),
            "gallery_search" to mapOf("description" to "a photo", "limit" to "1"),
            "files_search" to mapOf("name" to "."),
            "memory_search" to mapOf("query" to "test"),
        )
        val byName = tools.associateBy { it.spec.name }
        val statusByName = registry.items.first().associateBy { it.name }
        for ((name, args) in runs) {
            val tool = byName[name] ?: continue
            check(s, ToolLooks.of(name).name, report) {
                // Safety: only tools that cannot change anything are ever run here.
                if (tool.risk != ToolRisk.READ) return@check Outcome.INFO to "not run: it changes things"
                if (tool is PhoneTool) {
                    val st = statusByName[name]?.status
                    if (st == CapabilityStatus.OFF) return@check Outcome.INFO to "turned off"
                    if (st != null && st != CapabilityStatus.READY) return@check Outcome.INFO to "not run: needs permission or access first"
                    tool.notReady()?.let { return@check Outcome.WARN to it.take(120) }
                }
                val r = tool.run(JsonObject(args.mapValues { JsonPrimitive(it.value) }), ctx)
                val lines = r.text.lines().count { it.trimStart().startsWith("-") || it.trimStart().startsWith("#") }
                if (r.isError) Outcome.FAIL to r.text.lineSequence().first().take(160)
                else Outcome.PASS to if (lines > 0) "$lines results" else "${r.text.length} characters"
            }
        }
    }

    // ---- 5. Models installed for each job.
    private suspend fun modelChecks(report: (CheckResult) -> Unit) {
        val s = "Models"
        val items = models.items.first()
        fun installed(cat: ModelCategory) = items.filter { it.installed && it.category == cat }
        check(s, "Chat model", report) {
            val chat = installed(ModelCategory.CHAT)
            if (chat.isEmpty()) Outcome.FAIL to "none installed" else Outcome.PASS to chat.joinToString { it.name }.take(120)
        }
        check(s, "Default model", report) {
            val ref = settings.defaultModel.first()
            when {
                ref == null -> Outcome.INFO to "not set (first installed model is used)"
                ModelRef.isLocal(ref) && installed(ModelCategory.CHAT).none { ModelRef.local(it.id) == ref } -> Outcome.FAIL to "set to a model that is not installed"
                else -> Outcome.PASS to ref.removePrefix("local:")
            }
        }
        check(s, "Speech recognition (voice)", report) {
            val stt = installed(ModelCategory.STT)
            if (stt.isEmpty()) Outcome.WARN to "no Whisper model: voice input will not work" else Outcome.PASS to stt.joinToString { it.name }
        }
        check(s, "Voice detection", report) {
            if (items.any { it.id == "silero-vad" && it.installed }) Outcome.PASS to "" else Outcome.WARN to "Silero VAD not installed"
        }
        check(s, "Memory search model", report) {
            val e = installed(ModelCategory.EMBEDDING)
            if (e.isEmpty()) Outcome.INFO to "none: memory matches words only" else Outcome.PASS to e.joinToString { it.name }
        }
        check(s, "Photo search", report) {
            val on = galleryPrefs.enabled.first()
            val model = models.installedDir(SiglipModel.MODEL_ID) != null
            val n = photos.countIndexed(SiglipModel.MODEL_ID)
            when {
                !on -> Outcome.INFO to "turned off"
                !model -> Outcome.WARN to "on, but the SigLIP model is not downloaded"
                n == 0 -> Outcome.WARN to "on, but no photos indexed yet"
                else -> Outcome.PASS to "$n photos indexed"
            }
        }
    }

    // ---- 6. The real on-device model: a reply, its speed, and a real tool call.
    private suspend fun liveModel(report: (CheckResult) -> Unit) {
        val s = "Model (live)"
        val chat = models.installedChatModels.first()
        val ref = settings.defaultModel.first()?.takeIf { ModelRef.isLocal(it) && chat.any { m -> ModelRef.local(m.id) == it } }
            ?: chat.firstOrNull()?.let { ModelRef.local(it.id) }
        if (ref == null) {
            report(CheckResult(s, "On-device model", Outcome.INFO, "no on-device model installed"))
            return
        }
        val name = chat.firstOrNull { ModelRef.local(it.id) == ref }?.name ?: ref
        check(s, "Reply from $name", report, timeoutMs = 180_000) {
            val start = System.currentTimeMillis()
            var first = 0L
            val text = StringBuilder()
            local.stream(ChatRequest(ref, "You are a test. Follow the instruction exactly.",
                listOf(ChatTurn(ChatTurn.Role.USER, "Reply with just the word OK.")))).collect { ev ->
                if (ev is ChatEvent.Text) { if (first == 0L) first = System.currentTimeMillis(); text.append(ev.text) }
            }
            val total = (System.currentTimeMillis() - start) / 1000.0
            val firstS = if (first > 0) (first - start) / 1000.0 else total
            val reply = text.toString().trim()
            if (reply.isEmpty()) Outcome.FAIL to "empty reply"
            else (if ("ok" in reply.lowercase()) Outcome.PASS else Outcome.WARN) to
                String.format(Locale.US, "first words after %.1f s (includes loading) · \"%s\"", firstS, reply.take(30))
        }
        check(s, "Speed", report, timeoutMs = 180_000) {
            val text = StringBuilder()
            val start = System.currentTimeMillis()
            var first = 0L
            local.stream(ChatRequest(ref, "You are a test.", listOf(ChatTurn(ChatTurn.Role.USER,
                "Count from 1 to 30, separated by commas. Nothing else.")))).collect { ev ->
                if (ev is ChatEvent.Text) { if (first == 0L) first = System.currentTimeMillis(); text.append(ev.text) }
            }
            val secs = (System.currentTimeMillis() - (if (first > 0) first else start)) / 1000.0
            // About 1.6 tokens per number with its comma: a rough tokens-per-second for a comparison over time.
            val tokens = text.split(',').size * 1.6
            val tps = if (secs > 0) tokens / secs else 0.0
            (if (tps >= 3) Outcome.PASS else Outcome.WARN) to String.format(Locale.US, "about %.1f tokens/s", tps)
        }
        check(s, "Tool calling with $name", report, timeoutMs = 180_000) {
            val time = tools.firstOrNull { it.spec.name == "time_now" } ?: return@check Outcome.INFO to "time_now missing"
            val runner = AgentRunner(listOf(local), { false })
            val events = runner.run(AgentRequest(ref, "You are Raven, a phone assistant. Use tools when asked.",
                listOf(ChatTurn(ChatTurn.Role.USER, "What time is it right now? Use the time_now tool.")),
                tools = listOf(time), skills = emptyList(), rules = RuleSet.EMPTY, ctx = ctx, maxSteps = 3)).toList()
            val done = events.filterIsInstance<AgentEvent.Finished>().lastOrNull()
            val used = done?.steps?.any { it.kind == StepKind.TOOL && it.tool == "time_now" && it.ok } == true
            when {
                used -> Outcome.PASS to "called time_now and answered"
                done != null -> Outcome.WARN to "answered without calling the tool"
                else -> Outcome.FAIL to "no answer"
            }
        }
    }
}

@HiltViewModel
class SelfTestViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val runner: SelfTestRunner,
) : ViewModel() {
    val results = MutableStateFlow<List<CheckResult>>(emptyList())
    val running = MutableStateFlow(false)
    val finishedAt = MutableStateFlow<String?>(null)
    val includeModel = MutableStateFlow(true)
    private var job: Job? = null
    val version: String = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: ""

    fun run() {
        if (running.value) return
        results.value = emptyList()
        finishedAt.value = null
        running.value = true
        job = viewModelScope.launch {
            try {
                runner.run(includeModel.value) { r -> results.value = results.value + r }
                finishedAt.value = LocalDateTime.now().format(DateTimeFormatter.ofPattern("d MMM yyyy HH:mm", Locale.ENGLISH))
            } finally {
                running.value = false
            }
        }
    }

    fun stop() { job?.cancel() }

    /** The full report as plain text, to share or paste. */
    fun reportText(): String = buildString {
        val r = results.value
        appendLine("FreeRaven self-test · ${version} · ${finishedAt.value ?: "not finished"}")
        appendLine("${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}")
        appendLine("${r.count { it.outcome == Outcome.PASS }} passed · ${r.count { it.outcome == Outcome.WARN }} warnings · " +
            "${r.count { it.outcome == Outcome.FAIL }} failed · ${r.count { it.outcome == Outcome.INFO }} info")
        for ((section, list) in r.groupBy { it.section }) {
            appendLine()
            appendLine("## $section")
            list.forEach { appendLine("${mark(it.outcome)} ${it.name}${if (it.detail.isNotBlank()) " — ${it.detail}" else ""} (${it.ms} ms)") }
        }
    }
}

private fun mark(o: Outcome) = when (o) { Outcome.PASS -> "✓"; Outcome.WARN -> "⚠"; Outcome.FAIL -> "✗"; Outcome.INFO -> "·" }

/** Settings → Self-test: run, then one screenshot-sized summary with the problems first. */
@Composable
fun SelfTestScreen(onBack: () -> Unit, vm: SelfTestViewModel = hiltViewModel()) {
    val results by vm.results.collectAsStateWithLifecycle()
    val running by vm.running.collectAsStateWithLifecycle()
    val finished by vm.finishedAt.collectAsStateWithLifecycle()
    val includeModel by vm.includeModel.collectAsStateWithLifecycle()
    var showAll by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val c = Raven.colors
    val pass = results.count { it.outcome == Outcome.PASS }
    val warn = results.count { it.outcome == Outcome.WARN }
    val fail = results.count { it.outcome == Outcome.FAIL }
    val problems = results.filter { it.outcome == Outcome.FAIL || it.outcome == Outcome.WARN }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ScreenHeader("Self-test", onBack = onBack, backLabel = "Settings")
        Column(Modifier.padding(horizontal = 16.dp)) {
            if (results.isEmpty() && !running) {
                Hint("Checks this phone the way you use it: text processing, every phone function, the read-only tools (run for real), " +
                    "the models and, if you like, a live reply and tool call from the on-device model. It never sets alarms, sends texts " +
                    "or changes settings, and the report shows only counts and pass/fail, never your contacts, messages or photos.")
                RavenCard {
                    ListRow("Include the live model test", subtitle = "Loads the on-device model and asks it a few things (about 30–90 s)",
                        icon = RavenIcons.Cpu, iconColor = TileColors.Indigo, trailing = { RavenSwitch(includeModel, { vm.includeModel.value = it }) })
                }
                Spacer(Modifier.height(16.dp))
            }
            // Summary: the part to screenshot.
            if (results.isNotEmpty() || running) {
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.surface1).padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        val (icon, color) = when {
                            running -> RavenIcons.Refresh to c.muted
                            fail > 0 -> RavenIcons.Warn to c.danger
                            warn > 0 -> RavenIcons.Warn to c.warn
                            else -> RavenIcons.Check to c.ok
                        }
                        if (running) CircularProgressIndicator(Modifier.size(26.dp), color = c.accent, strokeWidth = 3.dp, trackColor = c.surface3)
                        else Icon(icon, null, tint = color, modifier = Modifier.size(28.dp))
                        Text(when {
                            running -> "Running… ${results.size} checks so far"
                            fail > 0 -> "$fail problem${if (fail == 1) "" else "s"} found"
                            warn > 0 -> "Working, with $warn warning${if (warn == 1) "" else "s"}"
                            else -> "Everything passed"
                        }, style = MaterialTheme.typography.titleLarge)
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Count("$pass", "passed", c.ok)
                        Count("$warn", "warnings", c.warn)
                        Count("$fail", "failed", c.danger)
                    }
                    Spacer(Modifier.height(10.dp))
                    Text("FreeRaven ${vm.version} · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}" +
                        (finished?.let { " · $it" } ?: ""), style = MaterialTheme.typography.bodySmall, color = c.muted)
                }
            }
            if (problems.isNotEmpty()) {
                SectionLabel("Problems")
                RavenCard {
                    problems.forEachIndexed { i, r -> if (i > 0) RowDivider(inset = 44.dp); ResultRow(r, showSection = true) }
                }
            }
            Spacer(Modifier.height(16.dp))
            if (running) RavenButton("Stop", vm::stop, style = ButtonStyle.Danger)
            else RavenButton(if (results.isEmpty()) "Run self-test" else "Run again", vm::run, icon = RavenIcons.Play)
            if (results.isNotEmpty() && !running) {
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RavenButton("Share report", {
                        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(Intent.EXTRA_TEXT, vm.reportText()), "Share self-test report"))
                    }, Modifier.weight(1f), ButtonStyle.Secondary, icon = RavenIcons.Share)
                    RavenButton("Copy", {
                        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Self-test", vm.reportText()))
                    }, Modifier.weight(1f), ButtonStyle.Secondary, icon = RavenIcons.Copy)
                }
            }
            if (results.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(if (showAll) "Hide all checks" else "Show all ${results.size} checks", color = c.accent, style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.fillMaxWidth().clickable { showAll = !showAll }.padding(vertical = 12.dp))
                if (showAll) for ((section, list) in results.groupBy { it.section }) {
                    SectionLabel(section)
                    RavenCard { list.forEachIndexed { i, r -> if (i > 0) RowDivider(inset = 44.dp); ResultRow(r, showSection = false) } }
                }
            }
            Hint("Every check is also written to Settings → Logs (tag SelfTest).")
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun Count(n: String, label: String, color: Color) {
    Column(Modifier.width(92.dp).clip(RoundedCornerShape(12.dp)).background(Raven.colors.surface2).padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text(n, style = MaterialTheme.typography.headlineSmall, color = color, fontWeight = FontWeight.Bold)
        Text(label, style = MaterialTheme.typography.bodySmall, color = Raven.colors.muted)
    }
}

@Composable
private fun ResultRow(r: CheckResult, showSection: Boolean) {
    val c = Raven.colors
    val (icon, color) = when (r.outcome) {
        Outcome.PASS -> RavenIcons.Check to c.ok
        Outcome.WARN -> RavenIcons.Warn to c.warn
        Outcome.FAIL -> RavenIcons.Close to c.danger
        Outcome.INFO -> RavenIcons.Info to c.muted
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 9.dp), verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.padding(top = 2.dp).size(20.dp).clip(CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, r.outcome.name, tint = color, modifier = Modifier.size(18.dp))
        }
        Column(Modifier.weight(1f)) {
            Text((if (showSection) "${r.section} · " else "") + r.name, style = MaterialTheme.typography.bodyMedium)
            if (r.detail.isNotBlank()) Text(r.detail, style = MaterialTheme.typography.bodySmall, color = if (r.outcome == Outcome.FAIL) c.danger else c.muted)
        }
        Text("${r.ms} ms", style = MaterialTheme.typography.bodySmall, color = c.faint)
    }
}
