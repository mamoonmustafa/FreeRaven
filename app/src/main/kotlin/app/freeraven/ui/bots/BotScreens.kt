package app.freeraven.ui.bots

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import app.freeraven.core.ui.components.EmptyState
import app.freeraven.core.ui.components.IconAction
import app.freeraven.core.ui.components.SearchField
import app.freeraven.core.ui.components.ToolLooks
import app.freeraven.core.ui.components.rememberTick
import app.freeraven.core.ui.theme.TileColors
import app.freeraven.core.ui.components.RavenSwitch
import android.app.Application
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.freeraven.core.data.db.BotEntity
import app.freeraven.core.ui.RavenIcons
import app.freeraven.core.ui.components.Avatar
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
import app.freeraven.orchestrator.BotJson
import app.freeraven.orchestrator.BotRepository
import app.freeraven.orchestrator.ChatService
import app.freeraven.ui.chat.ModelOptions
import app.freeraven.ui.chat.ModelPickerSheet
import app.freeraven.ui.main.ScreenHeader
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class BotsViewModel @Inject constructor(
    private val app: Application,
    private val repo: BotRepository,
) : AndroidViewModel(app) {
    val query = MutableStateFlow("")
    val message = MutableStateFlow<String?>(null)
    val bots: StateFlow<List<BotEntity>> = combine(repo.bots, query) { list, q ->
        if (q.isBlank()) list else list.filter { it.name.contains(q, true) || it.personality.contains(q, true) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun import(uri: Uri) = viewModelScope.launch {
        message.value = try {
            val text = withContext(Dispatchers.IO) {
                app.contentResolver.openInputStream(uri)!!.use { it.readBytes().take(200_000).toByteArray().toString(Charsets.UTF_8) }
            }
            val bot = BotJson.import(text)
            repo.save(bot)
            "Imported ${bot.name}"
        } catch (e: Exception) {
            e.message ?: "Import failed"
        }
    }
}

/** Bots tab: icon avatars, search, import and group chat as plain rows. */
@Composable
fun BotsScreen(onOpen: (String) -> Unit, onNew: () -> Unit, vm: BotsViewModel = hiltViewModel()) {
    val bots by vm.bots.collectAsStateWithLifecycle()
    val q by vm.query.collectAsStateWithLifecycle()
    val msg by vm.message.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::import) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ScreenHeader("Bots", actions = { IconAction(RavenIcons.Plus, "New bot", onNew) })
        Column(Modifier.padding(horizontal = 16.dp)) {
            SearchField(q, { vm.query.value = it }, placeholder = "Search bots", modifier = Modifier.padding(bottom = 16.dp))
            if (bots.isEmpty() && q.isNotBlank()) EmptyState(RavenIcons.Search, "No results", "No bot matches “$q”.")
            else if (bots.isEmpty()) EmptyState(RavenIcons.Bots, "No bots yet", "A bot is a personality you talk to, with its own model, voice and instructions.",
                action = "New bot", onAction = onNew)
            else RavenCard {
                bots.forEachIndexed { i, b ->
                    if (i > 0) RowDivider(inset = 78.dp)
                    ListRow(b.name, subtitle = b.personality.ifBlank { "No personality set" }, onClick = { onOpen(b.id) }, chevron = true,
                        titleWeight = FontWeight.SemiBold,
                        leading = { Avatar(b.name.ifBlank { "?" }, Color(b.avatarColor), icon = RavenIcons.avatar(b.avatarIcon, b.id), size = 48.dp) },
                        trailing = { if (b.pinned) Icon(RavenIcons.Pin, "Pinned", tint = Raven.colors.muted, modifier = Modifier.size(15.dp)) })
                }
            }
            Spacer(Modifier.height(24.dp))
            RavenCard {
                ListRow("Import a bot", subtitle = "From a FreeRaven bot file (.json)", icon = RavenIcons.Download, iconColor = TileColors.Blue,
                    chevron = true, onClick = { picker.launch(arrayOf("application/json", "text/*", "*/*")) })
            }
            Hint("A bot is a personality you talk to. To put several in one chat, tap the compose button in Chats and choose New group chat.")
            msg?.let { Hint(it) }
        }
    }
}

data class BotDraft(
    val bot: BotEntity? = null,
    val isNew: Boolean = false,
    val saved: Boolean = false,
    val message: String? = null,
)

@HiltViewModel
class BotEditViewModel @Inject constructor(
    saved: SavedStateHandle,
    private val app: Application,
    private val repo: BotRepository,
    private val chat: ChatService,
    val modelOptions: ModelOptions,
    agents: app.freeraven.orchestrator.agent.AgentService,
    private val memory: app.freeraven.orchestrator.agent.MemoryStore,
    val mcp: app.freeraven.orchestrator.agent.McpRegistry,
    private val tts: app.freeraven.inference.speech.AndroidTts,
    private val speaker: app.freeraven.voice.ReplySpeaker,
) : AndroidViewModel(app) {
    /** The phone's offline text-to-speech voices (loaded when the picker opens). */
    val voices = MutableStateFlow<List<app.freeraven.inference.speech.Voice>?>(null)
    fun loadVoices() = viewModelScope.launch {
        if (voices.value == null) voices.value = runCatching { tts.voices() }.getOrDefault(emptyList())
    }
    fun preview(voiceId: String?) {
        speaker.stop()
        speaker.say("Hi, I'm ${draft.value.bot?.name?.ifBlank { null } ?: "your assistant"}. This is how I sound.", voiceId)
    }
    private val id: String = checkNotNull(saved["id"])
    val knowledge = if (id == "new") kotlinx.coroutines.flow.flowOf(emptyList()) else memory.knowledge(id)

    fun addKnowledge(uri: Uri) = viewModelScope.launch {
        val b = draft.value.bot ?: return@launch
        val msg = runCatching {
            val (name, text) = withContext(Dispatchers.IO) {
                val r = app.contentResolver
                var name = "file"
                r.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) name = c.getString(0) ?: name }
                val bytes = r.openInputStream(uri)!!.use { it.readBytes() }
                require(bytes.take(4096).none { it == 0.toByte() }) { "$name is not a text file. PDFs come later." }
                name to bytes.toString(Charsets.UTF_8).take(400_000)
            }
            repo.save(b)
            val n = memory.addKnowledge(b.id, name, text)
            "Added $name ($n parts). The bot can now look things up in it."
        }.getOrElse { it.message ?: "Could not add the file" }
        draft.value = draft.value.copy(message = msg)
    }

    fun removeKnowledge(source: String) = viewModelScope.launch {
        draft.value.bot?.let { memory.removeKnowledge(it.id, source) }
    }
    val toolNames: List<String> = agents.toolNames.filter { it != "ask_bot" }
    val draft = MutableStateFlow(BotDraft())

    init {
        viewModelScope.launch {
            draft.value = if (id == "new") BotDraft(repo.newBot(), isNew = true) else BotDraft(repo.get(id))
        }
    }

    fun update(f: (BotEntity) -> BotEntity) { draft.value.bot?.let { draft.value = draft.value.copy(bot = f(it), saved = false) } }

    fun save(then: () -> Unit = {}) = viewModelScope.launch {
        val b = draft.value.bot ?: return@launch
        if (b.name.isBlank()) {
            draft.value = draft.value.copy(message = "Give the bot a name first.")
            return@launch
        }
        repo.save(b)
        draft.value = draft.value.copy(isNew = false, saved = true, message = "Saved")
        then()
    }

    fun delete(then: () -> Unit) = viewModelScope.launch {
        draft.value.bot?.let { repo.delete(it) }
        then()
    }

    fun export(uri: Uri) = viewModelScope.launch {
        val b = draft.value.bot ?: return@launch
        val msg = runCatching {
            withContext(Dispatchers.IO) { app.contentResolver.openOutputStream(uri)!!.use { it.write(BotJson.export(b).toByteArray()) } }
            "Exported ${b.name}. The file has no keys or chats."
        }.getOrElse { it.message ?: "Export failed" }
        draft.value = draft.value.copy(message = msg)
    }

    fun startChat(open: (String) -> Unit) = viewModelScope.launch {
        val b = draft.value.bot ?: return@launch
        if (b.name.isBlank()) return@launch
        repo.save(b)
        open(chat.newConversation(b.id))
    }
}

/** A bot's page, laid out like a contact card: big icon, quick actions, then settings. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun BotEditScreen(onBack: () -> Unit, onOpenChat: (String) -> Unit, vm: BotEditViewModel = hiltViewModel()) {
    val d by vm.draft.collectAsStateWithLifecycle()
    val options by vm.modelOptions.options.collectAsStateWithLifecycle()
    val b = d.bot ?: return
    var pickModel by remember { mutableStateOf(false) }
    var pickVoice by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { it?.let(vm::export) }
    val c = Raven.colors
    val tick = rememberTick()

    Column(Modifier.fillMaxSize().imePadding()) {
        ScreenHeader(if (d.isNew) "New bot" else b.name.ifBlank { "Bot" }, onBack = onBack, backLabel = "Bots", actions = {
            Text("Save", color = c.accent, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.minimumInteractiveComponentSize().clip(RoundedCornerShape(8.dp)).clickable { tick(); vm.save() }.padding(horizontal = 10.dp))
        })
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            // Profile header.
            Column(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Avatar(b.name.ifBlank { "?" }, Color(b.avatarColor), icon = RavenIcons.avatar(b.avatarIcon, b.id), size = 88.dp)
                Text(b.name.ifBlank { "New bot" }, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(top = 10.dp))
                if (b.personality.isNotBlank()) Text(b.personality, style = MaterialTheme.typography.bodyMedium, color = c.muted)
                Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    QuickAction(RavenIcons.Chat, "Chat", enabled = b.name.isNotBlank()) { vm.startChat(onOpenChat) }
                    if (!d.isNew) QuickAction(RavenIcons.Share, "Share") { exporter.launch("${b.name.ifBlank { "bot" }}.freeraven-bot.json") }
                    QuickAction(RavenIcons.Check, "Save") { tick(); vm.save() }
                }
            }
            d.message?.let { Hint(it) }

            SectionLabel("Look")
            RavenCard {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        BotRepository.PALETTE.forEach { col ->
                            Box(Modifier.size(34.dp).clip(CircleShape).background(Color(col))
                                .then(if (col == b.avatarColor) Modifier.border(2.5.dp, c.text, CircleShape) else Modifier)
                                .clickable { tick(); vm.update { it.copy(avatarColor = col) } })
                        }
                    }
                    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        // "Letter" shows the first letter of the name instead of an icon.
                        val current = b.avatarIcon ?: if (b.id == BotRepository.RAVEN_ID) "raven" else null
                        IconChoice(null, current == null) { vm.update { it.copy(avatarIcon = null) } }
                        RavenIcons.AVATARS.forEach { (name, _) -> IconChoice(name, current == name) { tick(); vm.update { it.copy(avatarIcon = name) } } }
                    }
                }
            }

            SectionLabel("About")
            RavenCard {
                FieldRow("Name", b.name, "Raven") { v -> vm.update { it.copy(name = v.take(60)) } }
                RowDivider(inset = 14.dp)
                FieldRow("Personality", b.personality, "Calm, direct, a little dry") { v -> vm.update { it.copy(personality = v.take(200)) } }
                RowDivider(inset = 14.dp)
                FieldRow("Instructions", b.systemPrompt, "What the bot should know and how it should answer", singleLine = false) { v -> vm.update { it.copy(systemPrompt = v) } }
            }

            Spacer(Modifier.height(24.dp))
            RavenCard {
                ListRow("Model", icon = RavenIcons.Cpu, iconColor = TileColors.Indigo, chevron = true,
                    value = b.modelId?.let { ref -> options.firstOrNull { it.ref == ref }?.label ?: "Not available" } ?: "App default",
                    onClick = { pickModel = true })
                RowDivider()
                ListRow("Voice", icon = RavenIcons.Wave, iconColor = TileColors.Pink, chevron = true,
                    value = b.voiceId?.let { voiceLabel(it) } ?: "Default", onClick = { vm.loadVoices(); pickVoice = true })
            }

            SectionLabel("Tools ${b.name.ifBlank { "this bot" }} can use")
            RavenCard {
                vm.toolNames.forEachIndexed { i, n ->
                    if (i > 0) RowDivider()
                    val look = ToolLooks.of(n)
                    ListRow(look.name, subtitle = TOOL_HINTS[n], icon = look.icon, iconColor = look.color, trailing = {
                        RavenSwitch(n in b.toolIds, { on -> vm.update { it.copy(toolIds = if (on) it.toolIds + n else it.toolIds - n) } })
                    })
                }
            }
            val mcpServers by vm.mcp.servers.collectAsStateWithLifecycle()
            if (mcpServers.isNotEmpty()) {
                SectionLabel("MCP servers")
                RavenCard {
                    mcpServers.forEachIndexed { i, srv ->
                        if (i > 0) RowDivider()
                        val key = app.freeraven.orchestrator.agent.McpTool.serverKey(srv)
                        ListRow(srv.name, subtitle = if (srv.enabled) "All its tools (changes ask first)" else "Turned off in Connectors",
                            icon = RavenIcons.Box, iconColor = TileColors.Indigo, trailing = {
                                RavenSwitch(key in b.toolIds, { on -> vm.update { it.copy(toolIds = if (on) it.toolIds + key else it.toolIds - key) } })
                            })
                    }
                }
            }
            Hint("Calls, texts and system changes always ask before they run. Turning a function off in Settings → Phone access overrides this.")

            val files by vm.knowledge.collectAsStateWithLifecycle(emptyList())
            val knowledgePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::addKnowledge) }
            SectionLabel("Knowledge files")
            RavenCard {
                files.forEach { f ->
                    ListRow(f.name, subtitle = "${f.chunks} parts", icon = RavenIcons.Doc, iconColor = TileColors.Blue,
                        trailing = { Text("Remove", color = c.danger, style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.minimumInteractiveComponentSize().clickable { vm.removeKnowledge(f.source) }.padding(horizontal = 4.dp)) })
                    RowDivider()
                }
                ListRow("Add a text file", icon = RavenIcons.Plus, iconColor = TileColors.Brand, titleColor = c.accent,
                    onClick = if (!d.isNew || b.name.isNotBlank()) ({ knowledgePicker.launch(arrayOf("text/*", "application/json", "*/*")) }) else null)
            }
            Hint("Notes, manuals or lists the bot can look things up in. Search by meaning needs an embedding model (Settings → Models → Helpers).")

            Spacer(Modifier.height(8.dp))
            RavenCard {
                ListRow("Pin to top", icon = RavenIcons.Pin, iconColor = TileColors.Orange,
                    trailing = { RavenSwitch(b.pinned, { v -> vm.update { it.copy(pinned = v) } }) })
                RowDivider()
                ListRow("Archive", subtitle = "Hide from lists without deleting", icon = RavenIcons.Archive, iconColor = TileColors.Gray,
                    trailing = { RavenSwitch(b.archived, { v -> vm.update { it.copy(archived = v) } }) })
            }
            if (!d.isNew) {
                Spacer(Modifier.height(24.dp))
                RavenCard {
                    Text("Delete bot", color = c.danger, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().clickable { confirmDelete = true }.padding(15.dp))
                }
            }
            Spacer(Modifier.height(28.dp))
        }
    }

    if (pickModel) {
        ModelPickerSheet(options, current = b.modelId, allowDefault = true, onDismiss = { pickModel = false }) { ref ->
            vm.update { it.copy(modelId = ref) }
            pickModel = false
        }
    }
    if (pickVoice) {
        val voices by vm.voices.collectAsStateWithLifecycle()
        var all by remember { mutableStateOf(false) }
        val lang = java.util.Locale.getDefault().language
        RavenSheet(onDismiss = { pickVoice = false }, title = "Voice for ${b.name.ifBlank { "this bot" }}",
            body = "Offline voices on this phone, used for read aloud and voice conversations. Tap the speaker to hear one.") {
            val list = voices
            if (list == null) Hint("Loading voices…")
            else {
                val shown = if (all) list else list.filter { it.locale.startsWith("en") || it.locale.startsWith(lang) }
                RavenCard {
                    ListRow("Default", subtitle = "The phone's own choice for your language", icon = RavenIcons.Wave, iconColor = TileColors.Gray,
                        onClick = { vm.update { it.copy(voiceId = null) }; pickVoice = false },
                        trailing = {
                            IconAction(RavenIcons.Speaker, "Preview", { vm.preview(null) }, size = 20.dp)
                            if (b.voiceId == null) Icon(RavenIcons.Check, null, tint = Raven.colors.accent, modifier = Modifier.size(22.dp))
                        })
                    shown.forEach { v ->
                        RowDivider()
                        ListRow(voiceLabel(v.id), subtitle = java.util.Locale.forLanguageTag(v.locale).displayName, icon = RavenIcons.Wave,
                            iconColor = TileColors.Pink, onClick = { vm.update { it.copy(voiceId = v.id) }; pickVoice = false },
                            trailing = {
                                IconAction(RavenIcons.Speaker, "Preview", { vm.preview(v.id) }, size = 20.dp)
                                if (b.voiceId == v.id) Icon(RavenIcons.Check, null, tint = Raven.colors.accent, modifier = Modifier.size(22.dp))
                            })
                    }
                }
                if (list.isEmpty()) Hint("No offline voices found. Install one in Android Settings → Text-to-speech output.")
                else if (!all && shown.size < list.size) Text("Show all ${list.size} voices", color = Raven.colors.accent,
                    style = MaterialTheme.typography.bodyLarge, modifier = Modifier.clickable { all = true }.padding(8.dp))
            }
        }
    }
    if (confirmDelete) {
        RavenSheet(onDismiss = { confirmDelete = false }, title = "Delete ${b.name}?", body = "Its chats are kept but will no longer have this bot.") {
            RavenButton("Delete", { vm.delete(onBack) }, style = ButtonStyle.Danger)
            RavenButton("Cancel", { confirmDelete = false }, style = ButtonStyle.Secondary)
        }
    }
}

/** "en-us-x-tpf-local" → "US English · tpf"; keeps other names as they are. */
private fun voiceLabel(id: String): String {
    val parts = id.split('-')
    if (parts.size < 4) return id
    val locale = java.util.Locale.forLanguageTag("${parts[0]}-${parts[1]}")
    return "${locale.getDisplayCountry().ifBlank { locale.displayLanguage }} ${locale.displayLanguage} · ${parts[3]}".trim()
}

/** A square action under the bot's name (Chat, Share, Save), like a contact card. */
@Composable
private fun QuickAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    val c = Raven.colors
    Column(Modifier.width(88.dp).clip(RoundedCornerShape(12.dp)).background(c.surface1).clickable(enabled = enabled, onClick = onClick)
        .padding(vertical = 9.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Icon(icon, null, tint = if (enabled) c.accent else c.faint, modifier = Modifier.size(22.dp))
        Text(label, style = MaterialTheme.typography.bodySmall, color = if (enabled) c.accent else c.faint)
    }
}

/** One avatar icon to choose (null = the name's first letter). */
@Composable
private fun IconChoice(name: String?, selected: Boolean, onClick: () -> Unit) {
    val c = Raven.colors
    Box(Modifier.size(42.dp).clip(RoundedCornerShape(11.dp)).background(if (selected) c.accentDim else c.surface2)
        .then(if (selected) Modifier.border(2.dp, c.accent, RoundedCornerShape(11.dp)) else Modifier).clickable(onClick = onClick),
        contentAlignment = Alignment.Center) {
        val icon = name?.let { RavenIcons.AVATARS[it] }
        if (icon != null) Icon(icon, name, tint = c.text, modifier = Modifier.size(22.dp))
        else Text("Aa", style = MaterialTheme.typography.labelMedium, color = c.text)
    }
}

/** A labelled text field inside a grouped card (iOS form style). */
@Composable
private fun FieldRow(label: String, value: String, placeholder: String, singleLine: Boolean = true, onChange: (String) -> Unit) {
    val c = Raven.colors
    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = c.muted)
        Box(Modifier.padding(top = 3.dp)) {
            if (value.isEmpty()) Text(placeholder, style = MaterialTheme.typography.bodyLarge, color = c.faint)
            BasicTextField(value, onChange, singleLine = singleLine, minLines = if (singleLine) 1 else 4, maxLines = if (singleLine) 1 else 12,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.text), cursorBrush = SolidColor(c.accent), modifier = Modifier.fillMaxWidth())
        }
    }
}

private val TOOL_HINTS = mapOf(
    "web_search" to "Search the web",
    "web_read" to "Read web pages",
    "calculator" to "Exact arithmetic",
    "time_now" to "Current date and time",
    "memory_save" to "Remember things you tell it",
    "memory_search" to "Recall what you told it",
    "agent_delegate" to "Hand big jobs to an agent",
    "web_screenshot" to "Screenshot web pages",
    "device_status" to "Battery, storage, network",
    "alarm_set" to "Set alarms",
    "timer_start" to "Start timers",
    "flashlight_toggle" to "Flashlight on or off",
    "apps_launch" to "Open apps",
    "settings_open" to "Open a Settings page",
    "maps_navigate" to "Directions in your maps app",
    "contacts_search" to "Look up contacts, or whose number it is",
    "phone_call" to "Make calls (always asks first)",
    "sms_send" to "Send texts (always asks first)",
    "sms_read" to "Read your text messages",
    "whatsapp_send_message" to "Open WhatsApp with a message ready (asks first)",
    "telegram_share" to "Open Telegram with a message ready",
    "youtube_search" to "Search YouTube",
    "spotify_search" to "Search Spotify",
    "web_open" to "Open a web page in the browser",
    "screen_read" to "Read the app on screen (needs Screen access)",
    "screen_act" to "Tap and type on screen; asks every time",
    "calendar_read" to "Read your calendar",
    "calendar_create_event" to "Add calendar events",
    "location_get" to "Your current location",
    "camera_capture" to "Take a photo with your camera app",
    "files_search" to "Find files in folders you shared",
    "notifications_read" to "Read your notifications",
    "media_control" to "Play, pause and skip music",
    "gallery_search" to "Search your photos",
    "wifi_set" to "Wi-Fi on or off",
    "bluetooth_set" to "Bluetooth on or off",
    "mobile_data_set" to "Mobile data on or off",
    "settings_write" to "Brightness, dark mode, screen timeout",
    "apps_manage" to "Close, uninstall or disable apps (always asks)",
    "input_inject" to "Tap and type on the screen (always asks)",
    "shell_run" to "Shell commands (advanced, always asks)",
)
