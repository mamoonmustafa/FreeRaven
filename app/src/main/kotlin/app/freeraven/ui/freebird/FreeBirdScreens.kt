package app.freeraven.ui.freebird

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.freeraven.core.ui.components.ButtonStyle
import app.freeraven.core.ui.components.Hint
import app.freeraven.core.ui.components.ListRow
import app.freeraven.core.ui.components.RavenButton
import app.freeraven.core.ui.components.RavenCard
import app.freeraven.core.ui.components.RowDivider
import app.freeraven.core.ui.components.SectionLabel
import app.freeraven.core.ui.theme.Raven
import app.freeraven.freebird.ApprovalDecision
import app.freeraven.freebird.ChatState
import app.freeraven.freebird.FbBot
import app.freeraven.freebird.FbCheckpoint
import app.freeraven.freebird.FbMessage
import app.freeraven.freebird.FbEvent
import app.freeraven.freebird.FreeBirdException
import app.freeraven.freebird.FreeBirdRepository
import app.freeraven.freebird.apply
import app.freeraven.ui.main.ScreenHeader
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class HomeUi(
    val bots: List<FbBot> = emptyList(),
    val loading: Boolean = false,
    val pairing: Boolean = false,
    val message: String? = null,
)

@HiltViewModel
class FreeBirdHomeViewModel @Inject constructor(private val repo: FreeBirdRepository) : ViewModel() {
    val connection = repo.connection
    private val _ui = MutableStateFlow(HomeUi())
    val ui: StateFlow<HomeUi> = _ui

    init { if (repo.connection.value != null) refresh() }

    fun pair(address: String, code: String) {
        _ui.update { it.copy(pairing = true, message = null) }
        viewModelScope.launch {
            try {
                repo.pair(address, code)
                _ui.update { it.copy(pairing = false) }
                refresh()
            } catch (e: FreeBirdException) {
                _ui.update { it.copy(pairing = false, message = e.message) }
            }
        }
    }

    fun refresh() {
        val client = repo.client() ?: return
        _ui.update { it.copy(loading = true, message = null) }
        viewModelScope.launch {
            try {
                val bots = client.bots().filter { !it.hidden }
                _ui.update { it.copy(bots = bots, loading = false) }
            } catch (e: FreeBirdException.Unauthorized) {
                repo.unpair()
                _ui.update { HomeUi(message = e.message) }
            } catch (e: FreeBirdException) {
                _ui.update { it.copy(loading = false, message = e.message) }
            }
        }
    }

    fun unpair() { repo.unpair(); _ui.value = HomeUi() }
}

@Composable
fun FreeBirdScreen(onBack: () -> Unit, onOpenBot: (threadId: String, name: String) -> Unit, vm: FreeBirdHomeViewModel = hiltViewModel()) {
    val conn by vm.connection.collectAsStateWithLifecycle()
    val ui by vm.ui.collectAsStateWithLifecycle()
    var address by rememberSaveable { mutableStateOf("") }
    var code by rememberSaveable { mutableStateOf("") }
    val fieldColors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Raven.colors.accent, unfocusedBorderColor = Raven.colors.line)

    Column(Modifier.fillMaxSize().imePadding()) {
        ScreenHeader("FreeBird", subtitle = conn?.baseUrl ?: "Not paired", onBack = onBack, backLabel = "Settings")
        LazyColumn(Modifier.padding(horizontal = 16.dp)) {
            if (conn == null) {
                item {
                    Hint("Control FreeBird on your PC from this phone. On the PC, start FreeBird with MROG_REMOTE=1 and MROG_HOST set to its network address, then create a pairing code.")
                    OutlinedTextField(address, { address = it }, Modifier.fillMaxWidth(), label = { Text("PC address") },
                        placeholder = { Text("192.168.1.26:8790") }, singleLine = true, colors = fieldColors,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                    OutlinedTextField(code, { code = it.filter(Char::isDigit).take(6) }, Modifier.fillMaxWidth().padding(top = 8.dp),
                        label = { Text("6-digit code") }, singleLine = true, colors = fieldColors,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword))
                    RavenButton(if (ui.pairing) "Pairing…" else "Pair", { vm.pair(address, code) }, Modifier.padding(top = 10.dp),
                        enabled = !ui.pairing && address.isNotBlank() && code.length == 6)
                    ui.message?.let { Text(it, color = Raven.colors.danger, modifier = Modifier.padding(vertical = 8.dp)) }
                    Hint("The code works once and expires after 5 minutes. Use your PC's Tailscale name to reach it away from home.")
                }
            } else {
                item { SectionLabel("Bots on your PC") }
                item {
                    RavenCard {
                        if (ui.bots.isEmpty() && !ui.loading) Hint("No bots yet. Create one in FreeBird on the PC.")
                        ui.bots.forEachIndexed { i, bot ->
                            if (i > 0) RowDivider()
                            ListRow(bot.name, subtitle = bot.label, onClick = { onOpenBot(bot.threadId, bot.name) })
                        }
                    }
                    ui.message?.let { Text(it, color = Raven.colors.danger, modifier = Modifier.padding(vertical = 8.dp)) }
                    RavenButton(if (ui.loading) "Loading…" else "Refresh", vm::refresh, Modifier.padding(top = 8.dp), ButtonStyle.Secondary, enabled = !ui.loading)
                    RavenButton("Unpair this phone", vm::unpair, Modifier.padding(top = 8.dp, bottom = 24.dp), ButtonStyle.Danger)
                    Hint("Unpairing forgets the token on this phone. To cut access for good, also remove the device in FreeBird on the PC.")
                }
            }
        }
    }
}

data class CheckpointsUi(
    val open: Boolean = false,
    val loading: Boolean = false,
    val items: List<FbCheckpoint> = emptyList(),
    val confirming: String? = null,
    val message: String? = null,
)

data class ChatUi(
    val chat: ChatState = ChatState(),
    val loading: Boolean = true,
    val error: String? = null,
    val sending: Boolean = false,
    val checkpoints: CheckpointsUi = CheckpointsUi(),
)

@HiltViewModel
class FreeBirdChatViewModel @Inject constructor(private val repo: FreeBirdRepository, saved: SavedStateHandle) : ViewModel() {
    val threadId: String = checkNotNull(saved["threadId"])
    private val _ui = MutableStateFlow(ChatUi())
    val ui: StateFlow<ChatUi> = _ui
    private var live: Job? = null

    init { start() }

    private fun start() {
        val client = repo.client() ?: run { _ui.value = ChatUi(loading = false, error = "Not paired."); return }
        live?.cancel()
        live = viewModelScope.launch {
            try {
                // Subscribe first, then load, so nothing between the two is missed.
                launch {
                    client.events().collect { e ->
                        if (e is FbEvent.Resync || e is FbEvent.Hello) reload() else _ui.update { it.copy(chat = it.chat.apply(threadId, e)) }
                    }
                }
                reload()
            } catch (e: FreeBirdException) {
                _ui.update { it.copy(loading = false, error = e.message) }
            }
        }
    }

    private suspend fun reload() {
        val client = repo.client() ?: return
        try {
            val msgs = client.messages(threadId)
            _ui.update { it.copy(chat = it.chat.copy(messages = msgs, streaming = emptyMap()), loading = false, error = null) }
        } catch (e: FreeBirdException) {
            _ui.update { it.copy(loading = false, error = e.message) }
        }
    }

    fun send(text: String, onFailed: () -> Unit = {}) {
        val client = repo.client() ?: return
        if (text.isBlank()) return
        _ui.update { it.copy(sending = true, error = null) }
        viewModelScope.launch {
            try { client.send(threadId, text.trim()) } catch (e: FreeBirdException) { _ui.update { it.copy(error = e.message) }; onFailed() }
            _ui.update { it.copy(sending = false) }
        }
    }

    fun stop() { viewModelScope.launch { runCatching { repo.client()?.stop(threadId) } } }

    private fun cp(f: (CheckpointsUi) -> CheckpointsUi) = _ui.update { it.copy(checkpoints = f(it.checkpoints)) }

    /** Opens or closes the list of saved copies of this bot's folder. */
    fun toggleCheckpoints() {
        if (_ui.value.checkpoints.open) { cp { it.copy(open = false, confirming = null) }; return }
        cp { it.copy(open = true, loading = true, message = null) }
        loadCheckpoints()
    }

    private fun loadCheckpoints() {
        val client = repo.client() ?: return
        viewModelScope.launch {
            try {
                val bot = client.bots().firstOrNull { it.threadId == threadId }
                    ?: run { cp { it.copy(loading = false, message = "This chat has no bot folder to rewind.") }; return@launch }
                val items = client.checkpoints(bot.id)
                cp { it.copy(loading = false, items = items, message = if (items.isEmpty()) "Nothing saved yet. A copy is taken after each reply that changes files." else null) }
            } catch (e: FreeBirdException) {
                cp { it.copy(loading = false, message = e.message) }
            }
        }
    }

    fun askRewind(id: String?) = cp { it.copy(confirming = id) }

    fun rewind(id: String) {
        val client = repo.client() ?: return
        cp { it.copy(confirming = null, loading = true) }
        viewModelScope.launch {
            try {
                val r = client.rewind(id)
                cp { it.copy(message = "Rewound: ${r.restored} files restored, ${r.removed} removed. The state before this is saved too.") }
                loadCheckpoints()
            } catch (e: FreeBirdException) {
                cp { it.copy(loading = false, message = e.message) }
            }
        }
    }

    fun decide(approvalId: String, decision: ApprovalDecision) {
        viewModelScope.launch {
            try { repo.client()?.decide(approvalId, decision) }
            catch (e: FreeBirdException.Gone) { _ui.update { it.copy(error = "That request already expired.") } }
            catch (e: FreeBirdException) { _ui.update { it.copy(error = e.message) } }
        }
    }

    fun answer(questionId: String, answer: String) {
        viewModelScope.launch {
            try { repo.client()?.answer(questionId, answer) }
            catch (e: FreeBirdException) { _ui.update { it.copy(error = e.message) } }
        }
    }
}

@Composable
fun FreeBirdChatScreen(title: String, onBack: () -> Unit, vm: FreeBirdChatViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    var draft by rememberSaveable { mutableStateOf("") }
    val list = rememberLazyListState()
    val fieldColors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Raven.colors.accent, unfocusedBorderColor = Raven.colors.line)
    val count = ui.chat.messages.size
    LaunchedEffect(count, ui.chat.streaming) { if (count > 0) list.animateScrollToItem(count - 1) }

    Column(Modifier.fillMaxSize().imePadding()) {
        ScreenHeader(title, subtitle = when (ui.chat.activity) {
            "thinking" -> "Thinking…"; "working" -> "Working…"; "queued" -> "Waiting for model…"; "waiting_user" -> "Waiting for you"; else -> "FreeBird"
        }, onBack = onBack, backLabel = "FreeBird")
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            RavenButton(if (ui.checkpoints.open) "Hide checkpoints" else "Checkpoints", vm::toggleCheckpoints, style = ButtonStyle.Secondary, compact = true)
        }
        if (ui.checkpoints.open) CheckpointsPanel(ui.checkpoints, vm::askRewind, vm::rewind)
        LazyColumn(Modifier.weight(1f).padding(horizontal = 16.dp), state = list, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (ui.loading) item { Hint("Loading…") }
            items(ui.chat.messages, key = { it.id }) { m ->
                MessageBubble(m, ui.chat.streaming[m.id], vm::decide, vm::answer)
            }
        }
        ui.error?.let { Text(it, color = Raven.colors.danger, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) }
        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(draft, { draft = it }, Modifier.weight(1f), placeholder = { Text("Message") }, colors = fieldColors, maxLines = 4)
            if (ui.chat.busy) RavenButton("Stop", vm::stop, style = ButtonStyle.Secondary, compact = true)
            else RavenButton("Send", { val sent = draft; draft = ""; vm.send(sent) { if (draft.isEmpty()) draft = sent } }, enabled = draft.isNotBlank() && !ui.sending, compact = true)
        }
    }
}

@Composable
private fun MessageBubble(
    m: FbMessage,
    streamed: String?,
    onDecide: (String, ApprovalDecision) -> Unit,
    onAnswer: (String, String) -> Unit,
) {
    val mine = m.role == "user"
    RavenCard(Modifier.fillMaxWidth().padding(start = if (mine) 40.dp else 0.dp, end = if (mine) 0.dp else 40.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val text = if (m.status == "streaming" && !streamed.isNullOrEmpty()) m.text + streamed else m.text
            if (text.isNotBlank()) Text(text, color = Raven.colors.text)
            else if (m.status == "streaming") Text("…", color = Raven.colors.muted)
            m.parts.filter { it.type == "error" }.forEach { Text(it.message ?: "Something went wrong.", color = Raven.colors.danger) }
            m.parts.filter { it.type == "tool" }.forEach { tool ->
                val ap = tool.approval
                if (tool.status == "pending_approval" && ap != null) {
                    Text("Wants to run ${tool.name}", color = Raven.colors.text)
                    Text(ap.summary, color = Raven.colors.muted)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        RavenButton("Allow", { onDecide(ap.id, ApprovalDecision.AllowOnce) }, compact = true)
                        if (ap.canAlways) RavenButton("Always", { onDecide(ap.id, ApprovalDecision.Always) }, style = ButtonStyle.Secondary, compact = true)
                        RavenButton("Deny", { onDecide(ap.id, ApprovalDecision.Deny) }, style = ButtonStyle.Danger, compact = true)
                    }
                } else Text("${tool.name} · ${tool.status}", color = Raven.colors.muted)
            }
            m.openQuestions.forEach { q ->
                Text(q.question.orEmpty(), color = Raven.colors.text)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    q.options.orEmpty().forEach { o -> RavenButton(o, { onAnswer(q.questionId.orEmpty(), o) }, style = ButtonStyle.Secondary, compact = true) }
                }
            }
        }
    }
}

@Composable
private fun CheckpointsPanel(state: CheckpointsUi, onAsk: (String?) -> Unit, onRewind: (String) -> Unit) {
    RavenCard(Modifier.fillMaxWidth().padding(16.dp)) {
        LazyColumn(Modifier.heightIn(max = 280.dp).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.loading) item { Hint("Loading…") }
            state.message?.let { item { Text(it, color = Raven.colors.muted) } }
            items(state.items, key = { it.id }) { c ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(c.label, color = Raven.colors.text)
                    Text("${c.at.take(16).replace('T', ' ')} · ${c.fileCount} files", color = Raven.colors.muted)
                    if (state.confirming == c.id) {
                        Text("Put the folder back to this point? Files changed since will be overwritten.", color = Raven.colors.danger)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            RavenButton("Rewind", { onRewind(c.id) }, style = ButtonStyle.Danger, compact = true)
                            RavenButton("Cancel", { onAsk(null) }, style = ButtonStyle.Secondary, compact = true)
                        }
                    } else RavenButton("Rewind to here", { onAsk(c.id) }, style = ButtonStyle.Secondary, compact = true)
                }
            }
        }
    }
}
