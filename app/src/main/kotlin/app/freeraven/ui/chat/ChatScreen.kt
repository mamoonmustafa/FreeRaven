package app.freeraven.ui.chat

import app.freeraven.core.data.log.AppLog
import kotlinx.coroutines.flow.first
import android.app.Application
import app.freeraven.orchestrator.ChatPhoto
import app.freeraven.gallery.TextReader
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.widget.Toast
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import app.freeraven.core.ui.components.Avatar
import app.freeraven.core.ui.components.IconAction
import app.freeraven.core.ui.components.IconTile
import app.freeraven.core.ui.components.ToolLooks
import app.freeraven.core.ui.components.rememberTick
import app.freeraven.core.ui.theme.TileColors
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.freeraven.core.data.db.BotEntity
import app.freeraven.core.data.db.ConversationDao
import app.freeraven.core.data.db.MessageDao
import app.freeraven.core.data.db.MessageEntity
import app.freeraven.core.data.db.MessageRole
import app.freeraven.core.data.db.MessageStatus
import app.freeraven.core.ui.RavenIcons
import app.freeraven.core.ui.components.ButtonStyle
import app.freeraven.core.ui.components.ChipTone
import app.freeraven.core.ui.components.MarkdownText
import app.freeraven.core.ui.components.RavenButton
import app.freeraven.core.ui.components.RavenSheet
import app.freeraven.core.ui.components.StatusChip
import app.freeraven.core.ui.theme.Raven
import app.freeraven.orchestrator.ChatService
import app.freeraven.orchestrator.LiveReply
import app.freeraven.orchestrator.TextAttachment
import app.freeraven.orchestrator.extras
import app.freeraven.ui.main.ScreenHeader
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

data class ChatUi(
    val title: String = "",
    val bot: BotEntity? = null,
    val members: List<BotEntity> = emptyList(),
    val isGroup: Boolean = false,
    val messages: List<MessageEntity> = emptyList(),
    val live: LiveReply? = null,
    val modelRef: String? = null,
    val pinnedRef: String? = null,
    val options: List<ModelOption> = emptyList(),
) {
    val generating: Boolean get() = live != null
    val modelLabel: String get() = options.firstOrNull { it.ref == modelRef }?.label ?: "No model"
}

@HiltViewModel
class ChatViewModel @Inject constructor(
    saved: SavedStateHandle,
    private val app: Application,
    private val chat: ChatService,
    private val messages: MessageDao,
    private val conversations: ConversationDao,
    modelOptions: ModelOptions,
    engine: app.freeraven.inference.llm.LlamaEngine,
    inbox: app.freeraven.share.ShareInbox,
    private val settings: app.freeraven.core.data.SettingsRepository,
    private val voice: app.freeraven.voice.VoiceInput,
    private val speaker: app.freeraven.voice.ReplySpeaker,
    private val voiceCall: app.freeraven.ui.voice.VoiceCallController,
    private val reader: TextReader,
) : AndroidViewModel(app) {
    /** Photos to send with the next message (saved copies, with the text read from them). */
    val photos = MutableStateFlow<List<ChatPhoto>>(emptyList())

    /** Saves a smaller copy of the photo and reads the text in it on the phone (OCR). */
    fun attachPhoto(uri: Uri) = viewModelScope.launch {
        notice.value = try {
            val photo = withContext(Dispatchers.IO) {
                val bitmap = android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(app.contentResolver, uri)) { d, info, _ ->
                    d.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                    val longest = maxOf(info.size.width, info.size.height)
                    if (longest > 1024) d.setTargetSize(info.size.width * 1024 / longest, info.size.height * 1024 / longest)
                }
                try {
                    val dir = java.io.File(app.filesDir, "chat-photos").apply { mkdirs() }
                    val file = java.io.File(dir, "photo-${System.currentTimeMillis()}.jpg")
                    file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 88, it) }
                    val text = runCatching { reader.read(bitmap) }.getOrDefault("")
                    ChatPhoto(file.absolutePath, text)
                } finally {
                    bitmap.recycle()
                }
            }
            photos.value = photos.value + photo
            AppLog.i("Chat", "Photo attached · ${photo.text.length} characters of text read")
            null
        } catch (e: Exception) {
            AppLog.w("Chat", "Photo could not be attached: ${e.message}")
            "That photo could not be opened."
        }
    }
    val id: String = checkNotNull(saved["id"])
    /** This chat's Thinking switch (off by default). */
    val thinking = settings.thinkingChats.map { id in it }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    fun setThinking(on: Boolean) = viewModelScope.launch { settings.setThinking(id, on) }

    // ---- Voice: push-to-talk and reading replies aloud (Phase 5).
    val voiceState = voice.state
    val readAloud = settings.readAloudChats.map { id in it }.stateIn(viewModelScope, SharingStarted.Eagerly, false)
    fun setReadAloud(on: Boolean) = viewModelScope.launch {
        settings.setReadAloud(id, on)
        if (!on) speaker.stop()
    }
    private var listenJob: kotlinx.coroutines.Job? = null

    /** Tap: start listening; tap again while listening: finish and send what was said. */
    fun mic() {
        if (listenJob?.isActive == true) { voice.finish(); return }
        speaker.stop() // talking over Raven stops it
        notice.value = null
        listenJob = viewModelScope.launch {
            try {
                val text = voice.listenOnce()
                if (text == null) notice.value = "Didn't catch that. Tap the mic and speak." else send(text)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                notice.value = e.message ?: "The microphone could not be used."
                AppLog.w("Voice", "Push-to-talk failed: ${notice.value}", e)
            }
        }
    }

    fun cancelListening() { listenJob?.cancel() }

    private fun startReadingAloud() = viewModelScope.launch {
        var lastLive: String? = null
        chat.live.map { it[id] }.collect { live ->
            if (!readAloud.value || voiceCall.activeConversation == id) { lastLive = live?.messageId; return@collect }
            val voiceId = bot.value?.voiceId
            if (live != null) {
                lastLive = live.messageId
                speaker.update(live.messageId, live.text, done = false, voiceId = voiceId)
            } else lastLive?.let { finished ->
                lastLive = null
                // The reply is complete: speak the rest from the saved message.
                val m = ui.first { u -> u.messages.any { it.id == finished && it.status != MessageStatus.STREAMING } }
                    .messages.first { it.id == finished }
                if (m.status == MessageStatus.DONE) speaker.update(finished, m.content, done = true, voiceId = voiceId)
            }
        }
    }

    override fun onCleared() {
        speaker.stop()
        listenJob?.cancel()
        super.onCleared()
    }
    /** Text shared from another app, put in the message box once. */
    private val shared = inbox.takeDraft(id)
    val sharedText: String = shared?.text.orEmpty()
    /** True while the on-device model is loading into memory. */
    val modelLoading = engine.state.map { it is app.freeraven.inference.llm.EngineState.Loading }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    private val bot = MutableStateFlow<BotEntity?>(null)
    private val members = MutableStateFlow<List<BotEntity>>(emptyList())
    private val resolved = MutableStateFlow<String?>(null)
    val attachments = MutableStateFlow(shared?.files.orEmpty())
    val notice = MutableStateFlow<String?>(null)

    val ui: StateFlow<ChatUi> = combine(
        conversations.observe(id), messages.observe(id), chat.live.map { it[id] }, modelOptions.options,
        combine(bot, resolved, members) { b, r, m -> Triple(b, r, m) },
    ) { conv, msgs, live, opts, brm ->
        ChatUi(conv?.title.orEmpty(), brm.first, brm.third, conv?.isGroup == true && brm.third.size > 1,
            msgs, live, brm.second, conv?.modelId, opts)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ChatUi())

    init {
        viewModelScope.launch {
            val all = conversations.participants(id)
            members.value = all
            bot.value = all.firstOrNull()
        }
        viewModelScope.launch { modelOptions.options.collect { resolved.value = chat.resolveModel(id) } }
        startReadingAloud()
    }

    fun send(text: String) = viewModelScope.launch {
        chat.send(id, text, attachments.value, photos.value)
        attachments.value = emptyList()
        photos.value = emptyList()
    }

    fun stop() = chat.stop(id)

    /** "+ → Create image": the picture comes straight from Jeveration, not through the chat model. */
    fun draw(prompt: String) = viewModelScope.launch { chat.drawPicture(id, prompt) }
    fun deleteMessage(messageId: String) = viewModelScope.launch { messages.delete(messageId) }
    /** Reads one reply aloud (message menu), stopping anything already being spoken. */
    fun speak(text: String) { speaker.stop(); speaker.say(text, bot.value?.voiceId) }
    fun regenerate() = viewModelScope.launch { chat.regenerate(id) }

    fun pickModel(ref: String?) = viewModelScope.launch {
        chat.setConversationModel(id, ref)
        resolved.value = chat.resolveModel(id)
    }

    /** Reads a text file to send with the next message. Images need the vision runtime (Phase 6). */
    fun attach(uri: Uri) {
        // Photos and screenshots: saved and read separately.
        if (app.contentResolver.getType(uri).orEmpty().startsWith("image/")) { attachPhoto(uri); return }
        attachText(uri)
    }

    private fun attachText(uri: Uri) = viewModelScope.launch {
        notice.value = try {
            val (name, text) = withContext(Dispatchers.IO) {
                val r = app.contentResolver
                val type = r.getType(uri).orEmpty()
                var name = "file"
                r.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) name = c.getString(0) ?: name }
                val bytes = r.openInputStream(uri)!!.use { it.readBytes() }
                require(bytes.take(4096).none { it == 0.toByte() }) { "$name is not a text file or a photo. PDFs come in a later phase." }
                val text = bytes.toString(Charsets.UTF_8)
                name to if (text.length > ChatService.MAX_ATTACHMENT_CHARS) text.take(ChatService.MAX_ATTACHMENT_CHARS) + "\n[…truncated]" else text
            }
            attachments.value = attachments.value + TextAttachment(name, text)
            null
        } catch (e: Exception) {
            e.message ?: "Could not read the file"
        }
    }
}

/** One conversation. */
@Composable
fun ChatScreen(onBack: () -> Unit, onModels: () -> Unit, onCall: () -> Unit = {}, vm: ChatViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val files by vm.attachments.collectAsStateWithLifecycle()
    val notice by vm.notice.collectAsStateWithLifecycle()
    val modelLoading by vm.modelLoading.collectAsStateWithLifecycle()
    val thinkingOn by vm.thinking.collectAsStateWithLifecycle()
    val readAloud by vm.readAloud.collectAsStateWithLifecycle()
    val voiceState by vm.voiceState.collectAsStateWithLifecycle()
    val context = androidx.compose.ui.platform.LocalContext.current
    val micPermission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) vm.mic() else vm.notice.value = "FreeRaven needs the microphone permission for voice input."
    }
    var input by rememberSaveable { mutableStateOf(vm.sharedText) }
    var picking by remember { mutableStateOf(false) }
    var selecting by remember { mutableStateOf<String?>(null) }
    val list = rememberLazyListState()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::attach) }
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let(vm::attachPhoto) }
    var cameraFile by remember { mutableStateOf<java.io.File?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        cameraFile?.let { f -> if (ok && f.length() > 0) vm.attachPhoto(Uri.fromFile(f)) else f.delete() }
    }
    var attachMenu by remember { mutableStateOf(false) }
    var drawSheet by remember { mutableStateOf(false) }
    val pendingPhotos by vm.photos.collectAsStateWithLifecycle()
    val c = Raven.colors
    val tick = rememberTick()
    fun toast(t: String) = Toast.makeText(context, t, Toast.LENGTH_SHORT).show()

    val shown = ui.messages
    LaunchedEffect(shown.size, ui.live?.text?.length) { if (shown.isNotEmpty()) list.animateScrollToItem(shown.size - 1) }
    val local = ui.modelRef?.startsWith("local:") == true

    val actions = MessageActions(
        copy = { t -> context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Message", t)); tick() },
        share = { t -> runCatching { context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, t), null)) } },
        speak = { t -> vm.speak(t) },
        select = { t -> selecting = t },
        edit = { t -> input = t },
        delete = { id -> vm.deleteMessage(id); tick() },
        regenerate = { vm.regenerate() },
    )

    Column(Modifier.fillMaxSize().imePadding()) {
        // Header: back, bot icon and name with the model underneath (tap to switch), Thinking and Read aloud.
        Column(Modifier.fillMaxWidth().background(c.bar)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onBack).heightIn(min = 44.dp).padding(end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(RavenIcons.Back, "Back", tint = c.accent, modifier = Modifier.size(26.dp))
                    Text("Chats", color = c.accent, style = MaterialTheme.typography.bodyLarge)
                }
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    val b = ui.bot
                    if (ui.isGroup) Avatar("G", TileColors.Brand, icon = RavenIcons.People, size = 30.dp)
                    else Avatar(b?.name ?: "?", b?.let { androidx.compose.ui.graphics.Color(it.avatarColor) } ?: c.surface3,
                        icon = RavenIcons.avatar(b?.avatarIcon, b?.id), size = 30.dp)
                    Text(if (ui.isGroup) ui.title else (b?.name ?: ui.title), style = MaterialTheme.typography.labelMedium, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                    Row(Modifier.clip(RoundedCornerShape(8.dp)).clickable { picking = true }.padding(horizontal = 6.dp, vertical = 1.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(if (modelLoading && local) "Loading ${ui.modelLabel}…" else ui.modelLabel, style = MaterialTheme.typography.bodySmall,
                            color = if (ui.modelRef == null) c.warn else c.muted, maxLines = 1)
                        Icon(RavenIcons.Down, "Change model", tint = c.muted, modifier = Modifier.size(13.dp))
                    }
                }
                // Thinking: slower, often better answers (on-device models only).
                if (local) IconAction(RavenIcons.Bulb, if (thinkingOn) "Thinking on" else "Thinking off",
                    { vm.setThinking(!thinkingOn); tick(); toast(if (thinkingOn) "Thinking off" else "Thinking on for this chat") },
                    tint = if (thinkingOn) c.accent else c.muted)
                else Spacer(Modifier.width(44.dp))
                // Hands-free voice conversation (call screen).
                IconAction(RavenIcons.Call, "Talk hands-free", onCall, tint = c.accent)
                IconAction(RavenIcons.Speaker, if (readAloud) "Read aloud on" else "Read aloud off",
                    { vm.setReadAloud(!readAloud); tick(); toast(if (readAloud) "Read aloud off" else "Replies will be read aloud") },
                    tint = if (readAloud) c.accent else c.muted)
            }
            Box(Modifier.fillMaxWidth().height(0.5.dp).background(c.line))
        }
        if (ui.options.isEmpty()) Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp)) { NoModelBanner(onModels) }
        if (ui.isGroup && shownCount(ui) == 0) {
            Text("Write @${ui.members.getOrNull(1)?.name ?: "Name"} to choose who answers. Otherwise the best fit replies, and bots can ask each other (twice per message at most).",
                style = MaterialTheme.typography.bodySmall, color = c.muted, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
        }
        if (ui.isGroup && app.freeraven.orchestrator.GroupChat.mixedLocalModels(ui.members)) {
            Text("These bots are set to different on-device models. In a group they share one model, so the phone never swaps models mid-chat.",
                style = MaterialTheme.typography.bodySmall, color = c.warn, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
        }

        LazyColumn(Modifier.weight(1f).padding(horizontal = 12.dp), state = list, verticalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = PaddingValues(top = 10.dp, bottom = 10.dp)) {
            if (shown.isEmpty()) item {
                Column(Modifier.fillMaxWidth().padding(top = 60.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    val b = ui.bot
                    Avatar(b?.name ?: "?", b?.let { androidx.compose.ui.graphics.Color(it.avatarColor) } ?: c.surface3,
                        icon = RavenIcons.avatar(b?.avatarIcon, b?.id), size = 76.dp)
                    Spacer(Modifier.height(12.dp))
                    Text(b?.name ?: ui.title, style = MaterialTheme.typography.headlineSmall)
                    Text(if (local) "Runs on this phone · ${ui.modelLabel}" else ui.modelLabel, style = MaterialTheme.typography.bodyMedium, color = c.muted)
                }
            }
            itemsIndexed(shown, key = { _, m -> m.id }) { i, m ->
                // A small date line whenever the day changes (and before the first message).
                if (i == 0 || !sameDay(shown[i - 1].createdAt, m.createdAt)) DayLine(m.createdAt)
                val live = ui.live?.takeIf { it.messageId == m.id }
                val who = if (ui.isGroup && m.role == MessageRole.BOT) ui.members.firstOrNull { it.id == m.botId }?.name else null
                if (who != null) Text(who, style = MaterialTheme.typography.labelMedium, color = c.muted, modifier = Modifier.padding(start = 8.dp, top = 4.dp))
                MessageItem(m, live, isLast = m.id == shown.lastOrNull()?.id, generating = ui.generating, actions = actions)
            }
        }

        app.freeraven.ui.approvals.ApprovalList(Modifier.padding(horizontal = 12.dp))
        if (pendingPhotos.isNotEmpty()) Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            pendingPhotos.forEach { p ->
                Box {
                    PhotoThumb(p.path, 64)
                    Box(Modifier.align(Alignment.TopEnd).padding(2.dp).size(22.dp).clip(CircleShape).background(c.text.copy(alpha = 0.7f))
                        .clickable { vm.photos.value = vm.photos.value - p }, contentAlignment = Alignment.Center) {
                        Icon(RavenIcons.Close, "Remove photo", tint = c.background, modifier = Modifier.size(13.dp))
                    }
                }
            }
        }
        if (files.isNotEmpty() || notice != null || voiceState !is app.freeraven.voice.VoiceInput.State.Idle) {
            Column(Modifier.padding(horizontal = 16.dp)) {
                files.forEach { f ->
                    Row(Modifier.padding(top = 6.dp).clip(CircleShape).background(c.surface1).clickable { vm.attachments.value = vm.attachments.value - f }
                        .padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(RavenIcons.Attach, null, tint = c.muted, modifier = Modifier.size(16.dp))
                        Text(f.name, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                        Icon(RavenIcons.Close, "Remove", tint = c.muted, modifier = Modifier.size(14.dp))
                    }
                }
                notice?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = c.warn, modifier = Modifier.padding(top = 4.dp)) }
                VoiceStatus(voiceState)
            }
        }
        // Composer: +, a rounded field, and one button that is the mic, Send (once you type) or Stop.
        Row(Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 10.dp),
            verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box {
                Box(Modifier.size(38.dp).clip(CircleShape).background(c.surface2).clickable { attachMenu = true },
                    contentAlignment = Alignment.Center) { Icon(RavenIcons.Plus, "Attach a photo or file", tint = c.muted, modifier = Modifier.size(20.dp)) }
                DropdownMenu(attachMenu, onDismissRequest = { attachMenu = false }, containerColor = c.menu) {
                    DropdownMenuItem(text = { Text("Photo or screenshot") }, trailingIcon = { Icon(RavenIcons.Image, null, modifier = Modifier.size(20.dp)) },
                        onClick = { attachMenu = false; photoPicker.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) })
                    DropdownMenuItem(text = { Text("Take a photo") }, trailingIcon = { Icon(RavenIcons.Camera, null, modifier = Modifier.size(20.dp)) },
                        onClick = {
                            attachMenu = false
                            val dir = java.io.File(context.filesDir, "captures").apply { mkdirs() }
                            val f = java.io.File(dir, "chat-${System.currentTimeMillis()}.jpg")
                            cameraFile = f
                            runCatching { camera.launch(androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.files", f)) }
                                .onFailure { vm.notice.value = "No camera app could be opened." }
                        })
                    DropdownMenuItem(text = { Text("Text file") }, trailingIcon = { Icon(RavenIcons.Doc, null, modifier = Modifier.size(20.dp)) },
                        onClick = { attachMenu = false; picker.launch(arrayOf("text/*", "application/json", "image/*", "*/*")) })
                    DropdownMenuItem(text = { Text("Create image") }, trailingIcon = { Icon(RavenIcons.Spark, null, modifier = Modifier.size(20.dp)) },
                        onClick = { attachMenu = false; drawSheet = true })
                }
                if (drawSheet) DrawSheet(initial = input, onDismiss = { drawSheet = false }) { p -> drawSheet = false; tick(); vm.draw(p) }
            }
            Row(Modifier.weight(1f).heightIn(min = 38.dp).clip(RoundedCornerShape(19.dp)).border(1.dp, c.line, RoundedCornerShape(19.dp))
                .padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f).padding(vertical = 8.dp)) {
                    if (input.isEmpty()) Text("Message ${ui.bot?.name ?: ""}", color = c.muted, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
                    BasicTextField(input, { input = it }, maxLines = 6, textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.text),
                        cursorBrush = SolidColor(c.accent), modifier = Modifier.fillMaxWidth())
                }
                when {
                    ui.generating -> Box(Modifier.size(32.dp).clip(CircleShape).background(c.text).clickable { vm.stop() }, contentAlignment = Alignment.Center) {
                        Icon(RavenIcons.Stop, "Stop", tint = c.background, modifier = Modifier.size(14.dp))
                    }
                    input.isNotBlank() || files.isNotEmpty() || pendingPhotos.isNotEmpty() -> Box(Modifier.size(32.dp).clip(CircleShape).background(c.accent)
                        .clickable { tick(); vm.send(input); input = "" }, contentAlignment = Alignment.Center) {
                        Icon(RavenIcons.Send, "Send", tint = c.onAccent, modifier = Modifier.size(18.dp))
                    }
                    else -> {
                        val listening = voiceState !is app.freeraven.voice.VoiceInput.State.Idle
                        Box(Modifier.size(36.dp).clip(CircleShape).clickable {
                            val granted = androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) ==
                                android.content.pm.PackageManager.PERMISSION_GRANTED
                            tick()
                            if (granted || listening) vm.mic() else micPermission.launch(android.Manifest.permission.RECORD_AUDIO)
                        }, contentAlignment = Alignment.Center) {
                            Icon(RavenIcons.Mic, if (listening) "Finish speaking" else "Speak", tint = if (listening) c.danger else c.muted,
                                modifier = Modifier.size(22.dp))
                        }
                    }
                }
            }
        }
    }

    if (picking) {
        ModelPickerSheet(ui.options, current = ui.pinnedRef, allowDefault = true, onDismiss = { picking = false },
            onManage = { picking = false; onModels() }) { ref -> vm.pickModel(ref); picking = false }
    }
    selecting?.let { t ->
        RavenSheet(onDismiss = { selecting = null }, title = "Select text") {
            Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.surface1).padding(14.dp)) {
                SelectionContainer { Text(t, style = MaterialTheme.typography.bodyLarge) }
            }
        }
    }
}

/** What a message's menu can do. */
private class MessageActions(
    val copy: (String) -> Unit, val share: (String) -> Unit, val speak: (String) -> Unit, val select: (String) -> Unit,
    val edit: (String) -> Unit, val delete: (String) -> Unit, val regenerate: () -> Unit,
)

private fun sameDay(a: Long, b: Long): Boolean {
    val z = java.time.ZoneId.systemDefault()
    return java.time.Instant.ofEpochMilli(a).atZone(z).toLocalDate() == java.time.Instant.ofEpochMilli(b).atZone(z).toLocalDate()
}

/** "Today 09:41", "Yesterday 18:02", "Mon 12 Nov 09:00". */
@Composable
private fun DayLine(millis: Long) {
    val z = java.time.ZoneId.systemDefault()
    val t = java.time.Instant.ofEpochMilli(millis).atZone(z)
    val today = java.time.LocalDate.now(z)
    val time = t.format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
    val day = when (t.toLocalDate()) {
        today -> "Today"
        today.minusDays(1) -> "Yesterday"
        else -> t.format(java.time.format.DateTimeFormatter.ofPattern("EEE d MMM", java.util.Locale.getDefault()))
    }
    Text("$day $time", style = MaterialTheme.typography.bodySmall, color = Raven.colors.muted, textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp))
}

/** Push-to-talk status above the message box. */
@Composable
private fun VoiceStatus(state: app.freeraven.voice.VoiceInput.State) {
    val c = Raven.colors
    when (state) {
        app.freeraven.voice.VoiceInput.State.Idle -> Unit
        app.freeraven.voice.VoiceInput.State.Loading -> Text("Loading the speech model…", style = MaterialTheme.typography.bodySmall, color = c.muted)
        app.freeraven.voice.VoiceInput.State.Transcribing -> Text("Transcribing…", style = MaterialTheme.typography.bodySmall, color = c.muted)
        is app.freeraven.voice.VoiceInput.State.Listening -> Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
            Text(if (state.hearing) "Listening… (tap the mic to finish)" else "Listening… speak now",
                style = MaterialTheme.typography.bodySmall, color = c.accent)
            Box(Modifier.padding(start = 8.dp).size(width = 60.dp, height = 6.dp).background(c.surface3, RoundedCornerShape(3.dp))) {
                Box(Modifier.fillMaxSize().fillMaxWidth(state.level.coerceIn(0.05f, 1f)).background(c.accent, RoundedCornerShape(3.dp)))
            }
        }
    }
}

/** Text that shimmers while the model works ("Thinking…"). */
@Composable
private fun ShimmerText(text: String) {
    val c = Raven.colors
    val x by rememberInfiniteTransition(label = "shimmer").animateFloat(-300f, 600f,
        infiniteRepeatable(tween(1600, easing = LinearEasing), RepeatMode.Restart), label = "x")
    Text(text, style = MaterialTheme.typography.bodyMedium.copy(brush = Brush.linearGradient(listOf(c.muted, c.text, c.muted),
        start = Offset(x, 0f), end = Offset(x + 220f, 0f))))
}

/** Three bouncing dots while a reply is about to start. */
@Composable
private fun TypingDots() {
    val t = rememberInfiniteTransition(label = "dots")
    Row(Modifier.padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        repeat(3) { i ->
            val a by t.animateFloat(0.3f, 1f, infiniteRepeatable(tween(600, delayMillis = i * 150), RepeatMode.Reverse), label = "d$i")
            Box(Modifier.size(8.dp).graphicsLayer { alpha = a }.clip(CircleShape).background(Raven.colors.muted))
        }
    }
}

/** A tool the reply used: its icon and friendly name, with a spinner while it runs. */
@Composable
private fun ToolChip(tool: String, running: Boolean) {
    val c = Raven.colors
    val look = ToolLooks.of(tool.substringBefore(':'))
    Row(Modifier.clip(CircleShape).background(c.surface1).padding(start = 4.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        IconTile(look.icon, look.color, size = 24.dp)
        Text(look.name, style = MaterialTheme.typography.bodyMedium)
        if (running) androidx.compose.material3.CircularProgressIndicator(Modifier.size(14.dp), color = c.accent, strokeWidth = 2.dp, trackColor = c.surface3)
        else Icon(RavenIcons.Check, "Done", tint = c.ok, modifier = Modifier.size(15.dp))
    }
}

/** "Thought for 6 s ›": the model's thinking, folded away until tapped. */
@Composable
private fun ThoughtBlock(thought: String, ms: Long) {
    val c = Raven.colors
    var open by remember { mutableStateOf(false) }
    Column {
        Row(Modifier.clip(RoundedCornerShape(8.dp)).clickable { open = !open }.heightIn(min = 32.dp).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Icon(RavenIcons.Bulb, null, tint = c.muted, modifier = Modifier.size(15.dp))
            Text(if (ms >= 1000) "Thought for ${ms / 1000} s" else "Thought", style = MaterialTheme.typography.bodyMedium, color = c.muted)
            Icon(if (open) RavenIcons.Down else RavenIcons.Right, null, tint = c.muted, modifier = Modifier.size(14.dp))
        }
        if (open) Row(Modifier.padding(start = 10.dp, top = 2.dp, bottom = 4.dp).height(IntrinsicSize.Min)) {
            Box(Modifier.width(2.dp).fillMaxHeight().background(c.surface3))
            Text(thought, style = MaterialTheme.typography.bodySmall, color = c.muted, modifier = Modifier.padding(start = 10.dp))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun MessageItem(m: MessageEntity, live: LiveReply?, isLast: Boolean, generating: Boolean, actions: MessageActions) {
    val c = Raven.colors
    val tick = rememberTick()
    val extras = m.extras()
    var menu by remember { mutableStateOf(false) }
    if (m.role == MessageRole.USER) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
            if (extras.photos.isNotEmpty()) Row(Modifier.padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                extras.photos.forEach { PhotoThumb(it.path, if (extras.photos.size == 1) 200 else 110) }
            }
            if (m.content.isNotBlank() || extras.files.isNotEmpty()) Box {
                Column(Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(19.dp, 19.dp, 6.dp, 19.dp)).background(c.meBubble)
                    .combinedClickable(onClick = {}, onLongClick = { tick(); menu = true }).padding(horizontal = 13.dp, vertical = 8.dp)) {
                    if (m.content.isNotBlank()) Text(m.content, color = c.onMeBubble, style = MaterialTheme.typography.bodyLarge)
                    extras.files.forEach { f ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Icon(RavenIcons.Attach, null, tint = c.onMeBubble, modifier = Modifier.size(14.dp))
                            Text(f.name, style = MaterialTheme.typography.bodySmall, color = c.onMeBubble)
                        }
                    }
                }
                MessageMenu(menu, { menu = false }, listOf(
                    MenuItem("Copy", RavenIcons.Copy) { actions.copy(m.content) },
                    MenuItem("Share", RavenIcons.Share) { actions.share(m.content) },
                    MenuItem("Edit and resend", RavenIcons.Edit) { actions.edit(m.content) },
                    MenuItem("Delete", RavenIcons.Trash) { actions.delete(m.id) },
                ))
            }
        }
        return
    }
    val text = live?.text ?: m.content
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        // Tools this reply used (friendly names, never "sms_send").
        val runningTool = live?.tool?.substringBefore(':')
        extras.toolsUsed.map { it.substringBefore(':') }.distinct().filter { it != runningTool }.forEach { ToolChip(it, running = false) }
        runningTool?.let { ToolChip(it, running = true) }
        // Thinking: live, then folded away.
        val thought = extras.thought
        if (live != null && live.thinking) {
            Column {
                ShimmerText("Thinking…")
                if (live.thought.isNotBlank()) Text(live.thought.trim().takeLast(500), style = MaterialTheme.typography.bodySmall, color = c.muted,
                    maxLines = 6, overflow = TextOverflow.Clip, modifier = Modifier.padding(start = 4.dp, top = 2.dp))
            }
        } else if (live == null && thought != null) ThoughtBlock(thought, extras.thoughtMs)

        val showBubble = text.isNotBlank() || (live != null && !live.thinking && live.tool == null)
        if (showBubble) Box {
            Column(Modifier.widthIn(max = 330.dp).clip(RoundedCornerShape(19.dp, 19.dp, 19.dp, 6.dp)).background(c.surface1)
                .combinedClickable(onClick = {}, onLongClick = { if (text.isNotBlank()) { tick(); menu = true } })
                .padding(horizontal = 13.dp, vertical = 8.dp)) {
                if (text.isBlank()) TypingDots() else MarkdownText(text)
            }
            MessageMenu(menu, { menu = false }, buildList {
                add(MenuItem("Copy", RavenIcons.Copy) { actions.copy(text) })
                add(MenuItem("Select text", RavenIcons.Edit) { actions.select(text) })
                add(MenuItem("Share", RavenIcons.Share) { actions.share(text) })
                add(MenuItem("Read aloud", RavenIcons.Speaker) { actions.speak(text) })
                if (isLast && !generating) add(MenuItem("Regenerate", RavenIcons.Refresh) { actions.regenerate() })
                add(MenuItem("Delete", RavenIcons.Trash) { actions.delete(m.id) })
            })
        }
        extras.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = c.danger, modifier = Modifier.padding(start = 6.dp)) }
        if (extras.sources.isNotEmpty()) {
            val uri = androidx.compose.ui.platform.LocalUriHandler.current
            androidx.compose.foundation.layout.FlowRow(Modifier.padding(start = 2.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                extras.sources.take(6).forEachIndexed { i, src ->
                    Text("${i + 1} · ${src.title.ifBlank { src.url }.take(28)}", style = MaterialTheme.typography.bodySmall, color = c.accent, maxLines = 1,
                        modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(c.surface1).clickable { runCatching { uri.openUri(src.url) } }
                            .padding(horizontal = 9.dp, vertical = 5.dp))
                }
            }
        }
        val (gallery, files) = extras.images.partition { it.startsWith("content://") }
        if (gallery.isNotEmpty()) PhotoGrid(gallery)
        for (path in files) ScreenshotThumb(path)
        // Only problems get a note; the model's name is in the header.
        val notes = buildList {
            when (m.status) {
                MessageStatus.STOPPED -> add("Stopped")
                MessageStatus.FAILED -> add("Failed")
                else -> Unit
            }
            when (extras.finish) {
                "length" -> add("Cut off at the length limit")
                "refused" -> add("The provider declined this request")
                "context" -> add("The conversation no longer fits the model's memory")
                "steps" -> add("Stopped at the step limit")
            }
        }
        if (notes.isNotEmpty()) Text(notes.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = c.muted, modifier = Modifier.padding(start = 6.dp))
        // Quick actions under a finished reply.
        if (live == null && text.isNotBlank()) Row {
            MiniAction(RavenIcons.Copy, "Copy") { actions.copy(text) }
            MiniAction(RavenIcons.Speaker, "Read aloud") { actions.speak(text) }
            if (isLast && !generating) MiniAction(RavenIcons.Refresh, "Regenerate") { actions.regenerate() }
            MiniAction(RavenIcons.More, "More") { tick(); menu = true }
        }
    }
}

private class MenuItem(val label: String, val icon: ImageVector, val run: () -> Unit)

@Composable
private fun MiniAction(icon: ImageVector, description: String, onClick: () -> Unit) {
    Box(Modifier.size(36.dp).clip(RoundedCornerShape(9.dp)).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, description, tint = Raven.colors.muted, modifier = Modifier.size(18.dp))
    }
}

/** Long-press menu on a message; Delete is red. */
@Composable
private fun MessageMenu(open: Boolean, onDismiss: () -> Unit, items: List<MenuItem>) {
    val c = Raven.colors
    DropdownMenu(open, onDismissRequest = onDismiss, containerColor = c.menu) {
        items.forEach { item ->
            val red = item.label == "Delete"
            DropdownMenuItem(text = { Text(item.label, color = if (red) c.danger else c.text) },
                trailingIcon = { Icon(item.icon, null, tint = if (red) c.danger else c.text, modifier = Modifier.size(20.dp)) },
                onClick = { onDismiss(); item.run() })
        }
    }
}

/** A photo the user sent (a file in the app's storage), as a rounded square thumbnail. */
@Composable
private fun PhotoThumb(path: String, sizeDp: Int) {
    val bitmap by androidx.compose.runtime.produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, path) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val o = android.graphics.BitmapFactory.Options().apply { inSampleSize = 2 }
                android.graphics.BitmapFactory.decodeFile(path, o)?.asImageBitmap()
            }.getOrNull()
        }
    }
    Box(Modifier.size(sizeDp.dp).clip(RoundedCornerShape(14.dp)).background(Raven.colors.surface2)) {
        bitmap?.let { androidx.compose.foundation.Image(it, "Photo", contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
    }
}

/** A web screenshot a tool produced, shown under the reply. */
@Composable
private fun ScreenshotThumb(path: String) {
    // Decoded off the main thread at a sensible size (camera photos are 12+ megapixels).
    val bitmap by androidx.compose.runtime.produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, path) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeFile(path, bounds)
                var sample = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 1280) sample *= 2
                android.graphics.BitmapFactory.decodeFile(path, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
            }.getOrNull()
        }
    }
    val b = bitmap
    if (b == null) {
        if (!java.io.File(path).exists()) Text("Image no longer available", style = MaterialTheme.typography.bodySmall, color = Raven.colors.muted,
            modifier = Modifier.padding(start = 6.dp, top = 4.dp))
        return
    }
    // Tap: save to the gallery or share (made pictures and web screenshots live in app storage).
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var menu by remember { mutableStateOf(false) }
    Box {
        androidx.compose.foundation.Image(b, contentDescription = "Image",
            modifier = Modifier.widthIn(max = 260.dp).clip(RoundedCornerShape(14.dp)).background(Raven.colors.surface1).clickable { menu = true })
        DropdownMenu(menu, onDismissRequest = { menu = false }, containerColor = Raven.colors.menu) {
            DropdownMenuItem(text = { Text("Save to gallery") }, trailingIcon = { Icon(RavenIcons.Download, null, modifier = Modifier.size(20.dp)) }, onClick = {
                menu = false
                scope.launch {
                    val ok = app.freeraven.ui.images.ImageActions.saveToGallery(context, java.io.File(path))
                    Toast.makeText(context, if (ok) "Saved to Pictures/FreeRaven" else "Could not save", Toast.LENGTH_SHORT).show()
                }
            })
            DropdownMenuItem(text = { Text("Share") }, trailingIcon = { Icon(RavenIcons.Share, null, modifier = Modifier.size(20.dp)) }, onClick = {
                menu = false
                if (!app.freeraven.ui.images.ImageActions.share(context, java.io.File(path))) Toast.makeText(context, "Could not share", Toast.LENGTH_SHORT).show()
            })
        }
    }
}

/** "+ → Create image": what to draw. The picture comes from Jeveration on the phone. */
@Composable
private fun DrawSheet(initial: String, onDismiss: () -> Unit, onDraw: (String) -> Unit) {
    val c = Raven.colors
    var prompt by remember { mutableStateOf(initial) }
    app.freeraven.core.ui.components.RavenSheet(onDismiss, "Create image",
        "Describe the picture in English: subject, setting, style, light. Made on the phone with Jeveration (512 × 512).") {
        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).border(1.dp, c.line, RoundedCornerShape(12.dp)).padding(12.dp)) {
            if (prompt.isEmpty()) Text("A lighthouse on a rocky cliff under a stormy sky", color = c.faint, style = MaterialTheme.typography.bodyLarge)
            BasicTextField(prompt, { prompt = it }, minLines = 3, maxLines = 6, textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.text),
                cursorBrush = SolidColor(c.accent), modifier = Modifier.fillMaxWidth())
        }
        Spacer(Modifier.height(12.dp))
        app.freeraven.core.ui.components.RavenButton("Draw", { onDraw(prompt) }, enabled = prompt.isNotBlank(), icon = RavenIcons.Image)
    }
}

/** Gallery search results: a grid of thumbnails; tapping one opens it in the gallery app. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun PhotoGrid(uris: List<String>) {
    val context = androidx.compose.ui.platform.LocalContext.current
    androidx.compose.foundation.layout.FlowRow(Modifier.clip(RoundedCornerShape(16.dp)),
        horizontalArrangement = Arrangement.spacedBy(3.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        for (u in uris) {
            val thumb by androidx.compose.runtime.produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, u) {
                value = withContext(Dispatchers.IO) {
                    runCatching { context.contentResolver.loadThumbnail(android.net.Uri.parse(u), android.util.Size(240, 240), null).asImageBitmap() }.getOrNull()
                }
            }
            Box(Modifier.size(88.dp).background(Raven.colors.surface2)
                .clickable {
                    runCatching {
                        context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(u))
                            .addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION))
                    }
                }) {
                thumb?.let {
                    androidx.compose.foundation.Image(it, contentDescription = "Photo", contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                        modifier = Modifier.fillMaxSize())
                }
            }
        }
    }
}

private fun shownCount(ui: ChatUi) = ui.messages.size
