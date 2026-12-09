package app.freeraven.ui.rules

import app.freeraven.core.ui.components.RavenSwitch
import android.app.Application
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.freeraven.core.data.db.RuleEntity
import app.freeraven.core.data.db.RuleKind
import app.freeraven.core.ui.components.ButtonStyle
import app.freeraven.core.ui.components.ChipTone
import app.freeraven.core.ui.components.Hint
import app.freeraven.core.ui.components.ListRow
import app.freeraven.core.ui.components.RavenButton
import app.freeraven.core.ui.components.RavenCard
import app.freeraven.core.ui.components.RavenSheet
import app.freeraven.core.ui.components.RowDivider
import app.freeraven.core.ui.components.SectionLabel
import app.freeraven.core.ui.components.StatusChip
import app.freeraven.core.ui.theme.Raven
import app.freeraven.orchestrator.agent.PromptBuilder
import app.freeraven.orchestrator.agent.RuleSet
import app.freeraven.orchestrator.agent.RulesRepository
import app.freeraven.orchestrator.agent.Skill
import app.freeraven.orchestrator.agent.SkillLibrary
import app.freeraven.ui.main.ScreenHeader
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

private val fieldColors @Composable get() = OutlinedTextFieldDefaults.colors(focusedBorderColor = Raven.colors.accent, unfocusedBorderColor = Raven.colors.line)

@HiltViewModel
class RulesViewModel @Inject constructor(
    app: Application,
    val repo: RulesRepository,
    private val settings: app.freeraven.core.data.SettingsRepository,
) : AndroidViewModel(app) {
    val strict = settings.strictCheck.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "cloud")
    fun setStrict(v: String) = viewModelScope.launch { settings.setStrictCheck(v) }
    val rules: StateFlow<List<RuleEntity>> = repo.rules.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val error = MutableStateFlow<String?>(null)
    fun save(existing: RuleEntity?, kind: RuleKind, text: String, enforce: Boolean? = null, done: () -> Unit) = viewModelScope.launch {
        // Guardrails: store the structured form only if the user confirmed it (templates: when fully understood).
        val parsed = app.freeraven.orchestrator.agent.GuardrailParser.parse(text)
        val on = enforce ?: parsed.confident
        val e = repo.save(existing, kind, text, existing?.scope ?: "all", enforce = parsed.rule?.takeIf { on })
        error.value = e
        if (e == null) done()
    }
    fun toggle(r: RuleEntity, on: Boolean) = viewModelScope.launch { repo.setEnabled(r, on) }
    fun delete(r: RuleEntity) = viewModelScope.launch { repo.delete(r) }
}

/** Settings → Rules: guardrails (never) and do rules (always). */
@Composable
fun RulesScreen(onBack: () -> Unit, vm: RulesViewModel = hiltViewModel()) {
    val rules by vm.rules.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableStateOf(RuleKind.GUARDRAIL) }
    var editing by remember { mutableStateOf<Pair<RuleEntity?, String>?>(null) }
    val shown = rules.filter { it.kind == tab }
    val budget = PromptBuilder.ruleTokens(RuleSet(rules.filter { it.enabled && it.kind == RuleKind.GUARDRAIL }.map { it.text },
        rules.filter { it.enabled && it.kind == RuleKind.DO }.map { it.text }))

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ScreenHeader("Rules", subtitle = "Every bot and agent follows these, every time", onBack = onBack, backLabel = "Settings")
        Column(Modifier.padding(horizontal = 16.dp)) {
            RavenCard {
                ListRow("Guardrails", subtitle = "Things agents must never do", onClick = { tab = RuleKind.GUARDRAIL },
                    trailing = { if (tab == RuleKind.GUARDRAIL) StatusChip("Showing", ChipTone.Ok) })
                RowDivider()
                ListRow("Do rules", subtitle = "Things agents must always do", onClick = { tab = RuleKind.DO },
                    trailing = { if (tab == RuleKind.DO) StatusChip("Showing", ChipTone.Ok) })
            }
            SectionLabel(if (tab == RuleKind.GUARDRAIL) "Your guardrails" else "Your do rules")
            RavenCard {
                if (shown.isEmpty()) ListRow("None yet", subtitle = "Add one below or pick a template")
                shown.forEachIndexed { i, r ->
                    if (i > 0) RowDivider()
                    ListRow(r.text, subtitle = (if (r.scope == "all") "All bots and agents" else "Some bots and agents") +
                        if (r.kind == RuleKind.GUARDRAIL) (if (r.enforcedJson != null) " · enforced in code" else " · prompt only") else "",
                        onClick = { editing = r to r.text },
                        trailing = {
                            RavenSwitch(r.enabled, { vm.toggle(r, it) }, colors = SwitchDefaults.colors(checkedTrackColor = Raven.colors.accent))
                        })
                }
            }
            RavenButton(if (tab == RuleKind.GUARDRAIL) "Add a guardrail" else "Add a do rule", { editing = null to "" }, Modifier.padding(top = 8.dp))
            SectionLabel("Templates")
            RavenCard {
                vm.repo.templates.filter { it.kind == tab && rules.none { r -> r.text == it.text } }.forEachIndexed { i, t ->
                    if (i > 0) RowDivider()
                    ListRow(t.text, onClick = { vm.save(null, t.kind, t.text) {} }, trailing = { StatusChip("Add", ChipTone.Neutral) })
                }
            }
            Hint("Rules are always in every prompt. Enabled rules use about $budget tokens of the context window" +
                if (budget > 600) ", which is a lot for a 4B on-device model. Consider fewer, shorter rules." else ".")
            if (tab == RuleKind.GUARDRAIL) {
                val strict by vm.strict.collectAsStateWithLifecycle()
                SectionLabel("Strict check of answers")
                RavenCard {
                    listOf("off" to "Off", "cloud" to "Cloud models only (recommended)", "always" to "Always (slower on the phone)").forEachIndexed { i, (v, label) ->
                        if (i > 0) RowDivider()
                        ListRow(label, onClick = { vm.setStrict(v) }, trailing = { if (strict == v) StatusChip("On", ChipTone.Ok) })
                    }
                }
                Hint("After each answer the model checks it against your guardrails and rewrites it only if one was broken.")
            }
            if (tab == RuleKind.GUARDRAIL) Hint("Guardrails about actions (calls, texts, location, apps, settings) are also enforced in code before every " +
                "tool call, so a model cannot get around them. Rules about wording stay in every prompt.")
            else Hint("\"Fact-check\", \"summary\" and \"Answer in this format: A / B / C\" rules also add a real step: the agent searches, adds a summary, or reformats once.")
        }
    }

    editing?.let { (existing, start) ->
        var text by remember(existing) { mutableStateOf(start) }
        val parsed = remember(text) { app.freeraven.orchestrator.agent.GuardrailParser.parse(text) }
        // null: follow the parser's confidence until the user flips the switch.
        var enforceChoice by remember(existing) { mutableStateOf(if (existing == null) null else existing.enforcedJson != null) }
        val enforce = enforceChoice ?: parsed.confident
        RavenSheet(onDismiss = { editing = null }, title = if (existing == null) "New rule" else "Edit rule",
            body = if (tab == RuleKind.GUARDRAIL) "Start with \"Never…\". Keep it short." else "Say what agents should always do.") {
            OutlinedTextField(text, { text = it.take(RuleSet.MAX_RULE_CHARS + 20) }, Modifier.fillMaxWidth(), minLines = 2, colors = fieldColors,
                supportingText = { Text("${text.length} / ${RuleSet.MAX_RULE_CHARS}") })
            if ((existing?.kind ?: tab) == RuleKind.GUARDRAIL && text.isNotBlank()) {
                RavenCard {
                    if (parsed.rule == null) {
                        ListRow("Prompt only", subtitle = parsed.description)
                    } else {
                        ListRow("Enforce in code", subtitle = parsed.description + if (parsed.unclear.isEmpty()) "" else
                            ". It can't check “${parsed.unclear.joinToString(" ")}”, so turning this on applies it more widely than you wrote.",
                            trailing = { RavenSwitch(enforce, { enforceChoice = it }, colors = SwitchDefaults.colors(checkedTrackColor = Raven.colors.accent)) })
                    }
                }
            }
            error?.let { Text(it, color = Raven.colors.danger) }
            RavenButton("Save", { vm.save(existing, existing?.kind ?: tab, text, enforce) { editing = null } })
            if (existing != null) RavenButton("Delete", { vm.delete(existing); editing = null }, style = ButtonStyle.Danger)
        }
    }
}

@HiltViewModel
class SkillsViewModel @Inject constructor(private val app: Application, val library: SkillLibrary) : AndroidViewModel(app) {
    val skills: StateFlow<List<Skill>> = library.skills.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val message = MutableStateFlow<String?>(null)
    fun toggle(s: Skill, on: Boolean) = viewModelScope.launch { library.setEnabled(s, on) }
    fun saveCustom(id: String?, name: String, desc: String, instructions: String, tools: String, done: () -> Unit) = viewModelScope.launch {
        if (name.isBlank() || instructions.isBlank()) { message.value = "A skill needs a name and instructions."; return@launch }
        library.saveCustom(id, name, desc.ifBlank { name }, instructions, tools.split(',', ' ').map { it.trim() }.filter { it.isNotEmpty() })
        message.value = "Saved ${name.trim()}."
        done()
    }
    fun delete(s: Skill) = viewModelScope.launch { library.deleteCustom(s.id) }
    fun import(uri: Uri) = viewModelScope.launch {
        message.value = runCatching {
            val text = withContext(Dispatchers.IO) { app.contentResolver.openInputStream(uri)!!.use { it.readBytes().toString(Charsets.UTF_8) } }
            library.import(text); "Skill imported."
        }.getOrElse { it.message ?: "Import failed" }
    }
    fun export(s: Skill, uri: Uri) = viewModelScope.launch {
        message.value = runCatching {
            withContext(Dispatchers.IO) { app.contentResolver.openOutputStream(uri)!!.use { it.write(library.export(s).toByteArray()) } }
            "Exported ${s.name}."
        }.getOrElse { it.message ?: "Export failed" }
    }
}

/** Settings → Skills: built-in and custom skills; agents pick them automatically (§2.12). */
@Composable
fun SkillsScreen(onBack: () -> Unit, vm: SkillsViewModel = hiltViewModel()) {
    val skills by vm.skills.collectAsStateWithLifecycle()
    val msg by vm.message.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<Skill?>(null) }
    var creating by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf<Skill?>(null) }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::import) }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val s = exporting; if (uri != null && s != null) vm.export(s, uri); exporting = null
    }
    val available = vm.library.availablePhase

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ScreenHeader("Skills", subtitle = "${skills.count { it.enabled && it.phase <= available }} active · picked automatically", onBack = onBack, backLabel = "Settings")
        Column(Modifier.padding(horizontal = 16.dp)) {
            Hint("For each request, the best 1–3 skills are chosen automatically and only their tools are given to the model.")
            val own = skills.filter { !it.builtIn }
            if (own.isNotEmpty()) {
                SectionLabel("Your skills")
                RavenCard {
                    own.forEachIndexed { i, s ->
                        if (i > 0) RowDivider()
                        ListRow(s.name, subtitle = s.description, onClick = { editing = s },
                            trailing = { RavenSwitch(s.enabled, { vm.toggle(s, it) }, colors = SwitchDefaults.colors(checkedTrackColor = Raven.colors.accent)) })
                    }
                }
            }
            for ((phase, group) in skills.filter { it.builtIn }.groupBy { it.phase }.toSortedMap()) {
                SectionLabel(if (phase <= available) "Built in" else "Built in · arrives with Phase $phase")
                RavenCard {
                    group.forEachIndexed { i, s ->
                        if (i > 0) RowDivider()
                        ListRow(s.name, subtitle = s.description, onClick = { editing = s },
                            trailing = {
                                if (phase <= available) RavenSwitch(s.enabled, { vm.toggle(s, it) }, colors = SwitchDefaults.colors(checkedTrackColor = Raven.colors.accent))
                                else StatusChip("Phase $phase", ChipTone.Neutral)
                            })
                    }
                }
            }
            Column(Modifier.padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                RavenButton("Write a skill", { creating = true })
                RavenButton("Import a skill file", { importer.launch(arrayOf("application/json", "*/*")) }, style = ButtonStyle.Secondary)
            }
            msg?.let { Hint(it) }
        }
    }

    editing?.let { s ->
        RavenSheet(onDismiss = { editing = null }, title = s.name, body = s.description) {
            Text(s.instructions, color = Raven.colors.text)
            if (s.tools.isNotEmpty()) Hint("Tools: ${s.tools.joinToString()}")
            RavenButton("Export", { exporting = s; exporter.launch("${s.name}.freeraven-skill.json"); editing = null }, style = ButtonStyle.Secondary)
            if (!s.builtIn) RavenButton("Delete", { vm.delete(s); editing = null }, style = ButtonStyle.Danger)
        }
    }
    if (creating) {
        var name by remember { mutableStateOf("") }
        var desc by remember { mutableStateOf("") }
        var instr by remember { mutableStateOf("") }
        var tools by remember { mutableStateOf("") }
        RavenSheet(onDismiss = { creating = false }, title = "Write a skill", body = "Plain instructions; the agent follows them when your request matches the description.") {
            OutlinedTextField(name, { name = it.take(60) }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true, colors = fieldColors)
            OutlinedTextField(desc, { desc = it.take(160) }, Modifier.fillMaxWidth(), label = { Text("When to use it (one line)") }, colors = fieldColors)
            OutlinedTextField(instr, { instr = it }, Modifier.fillMaxWidth(), label = { Text("Instructions") }, minLines = 4, colors = fieldColors)
            OutlinedTextField(tools, { tools = it }, Modifier.fillMaxWidth(), label = { Text("Tools (optional), e.g. web_search, web_read") }, singleLine = true, colors = fieldColors)
            RavenButton("Save", { vm.saveCustom(null, name, desc, instr, tools) { creating = false } })
        }
    }
}
