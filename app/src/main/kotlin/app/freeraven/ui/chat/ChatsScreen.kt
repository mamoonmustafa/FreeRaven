package app.freeraven.ui.chat

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.freeraven.core.data.db.BotEntity
import app.freeraven.core.data.db.ConversationDao
import app.freeraven.core.data.db.ConversationSummary
import app.freeraven.core.ui.RavenIcons
import app.freeraven.core.ui.components.Avatar
import app.freeraven.core.ui.components.EmptyState
import app.freeraven.core.ui.components.IconAction
import app.freeraven.core.ui.components.ListRow
import app.freeraven.core.ui.components.RavenButton
import app.freeraven.core.ui.components.RavenCard
import app.freeraven.core.ui.components.RavenSheet
import app.freeraven.core.ui.components.RowDivider
import app.freeraven.core.ui.components.SearchField
import app.freeraven.core.ui.components.rememberTick
import app.freeraven.core.ui.theme.Raven
import app.freeraven.core.ui.theme.TileColors
import app.freeraven.orchestrator.BotRepository
import app.freeraven.orchestrator.ChatService
import app.freeraven.ui.main.ScreenHeader
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject
import kotlin.math.roundToInt

@HiltViewModel
class ChatsViewModel @Inject constructor(
    private val conversations: ConversationDao,
    private val chat: ChatService,
    bots: BotRepository,
    modelOptions: ModelOptions,
) : ViewModel() {
    val query = MutableStateFlow("")
    val showArchived = MutableStateFlow(false)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val chats: StateFlow<List<ConversationSummary>> = combine(
        showArchived.flatMapLatest { conversations.observeSummaries(it) }, query,
    ) { list, q ->
        if (q.isBlank()) list else list.filter { it.title.contains(q, true) || it.lastMessage.orEmpty().contains(q, true) || it.botName.orEmpty().contains(q, true) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val archivedCount: StateFlow<Int> = conversations.observeSummaries(true).map { it.size }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val bots: StateFlow<List<BotEntity>> = bots.bots.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val hasModel: StateFlow<Boolean> = modelOptions.options.let { o ->
        kotlinx.coroutines.flow.flow { o.collect { emit(it.isNotEmpty()) } }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    fun newChat(botId: String, open: (String) -> Unit) = viewModelScope.launch { open(chat.newConversation(botId)) }
    fun newGroup(botIds: List<String>, open: (String) -> Unit) = viewModelScope.launch { open(chat.newGroup(botIds)) }
    fun setPinned(id: String, v: Boolean) = viewModelScope.launch { conversations.setPinned(id, v) }
    fun setArchived(id: String, v: Boolean) = viewModelScope.launch { conversations.setArchived(id, v) }
    fun delete(id: String) = viewModelScope.launch { conversations.get(id)?.let { conversations.delete(it) } }
}

/** Chats tab: search, one list with icon avatars and times, swipe and long-press actions. */
@Composable
fun ChatsScreen(onOpen: (String) -> Unit, onModels: () -> Unit, onBots: () -> Unit = {}, vm: ChatsViewModel = hiltViewModel()) {
    val chats by vm.chats.collectAsStateWithLifecycle()
    val bots by vm.bots.collectAsStateWithLifecycle()
    val hasModel by vm.hasModel.collectAsStateWithLifecycle()
    val archived by vm.showArchived.collectAsStateWithLifecycle()
    val archivedCount by vm.archivedCount.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    var pickBot by remember { mutableStateOf(false) }
    var pickGroup by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        if (archived) ScreenHeader("Archived", onBack = { vm.showArchived.value = false }, backLabel = "Chats")
        else ScreenHeader("Chats", actions = {
            app.freeraven.ui.main.ExitIconButton()
            IconAction(RavenIcons.Compose, "New chat", { pickBot = true })
        })
        LazyColumn(Modifier.padding(horizontal = 16.dp)) {
            item { SearchField(query, { vm.query.value = it }, modifier = Modifier.padding(bottom = 14.dp)) }
            item { app.freeraven.crash.CrashReportCard() }
            if (!hasModel) item { NoModelBanner(onModels) }
            if (!archived && archivedCount > 0 && query.isBlank()) item {
                RavenCard(Modifier.padding(bottom = 16.dp)) {
                    ListRow("Archived", icon = RavenIcons.Archive, iconColor = TileColors.Gray, value = "$archivedCount", chevron = true,
                        onClick = { vm.showArchived.value = true })
                }
            }
            if (chats.isEmpty()) item {
                when {
                    query.isNotBlank() -> EmptyState(RavenIcons.Search, "No results", "No chat or message matches “$query”.")
                    archived -> EmptyState(RavenIcons.Archive, "Nothing archived", "Swipe a chat left and tap Archive to keep it out of the way.")
                    else -> EmptyState(RavenIcons.Raven, "Say hi to ${bots.firstOrNull()?.name ?: "Raven"}",
                        "Ask anything, or tell it what to do on your phone: alarms, messages, photos and more.",
                        action = "Start a chat", onAction = { bots.firstOrNull()?.let { vm.newChat(it.id, onOpen) } ?: run { pickBot = true } },
                        secondary = "Choose another bot", onSecondary = onBots)
                }
            }
            if (chats.isNotEmpty()) item { Spacer(Modifier.height(2.dp)) }
            itemsIndexed(chats, key = { _, c -> c.id }) { i, c ->
                val shape = when {
                    chats.size == 1 -> RoundedCornerShape(12.dp)
                    i == 0 -> RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)
                    i == chats.lastIndex -> RoundedCornerShape(bottomStart = 12.dp, bottomEnd = 12.dp)
                    else -> RoundedCornerShape(0.dp)
                }
                Column(Modifier.clip(shape)) {
                    if (i > 0) Box(Modifier.fillMaxWidth().background(Raven.colors.surface1)) { RowDivider(inset = 80.dp) }
                    ChatRow(c, onOpen = { onOpen(c.id) },
                        onPin = { vm.setPinned(c.id, !c.pinned) },
                        onArchive = { vm.setArchived(c.id, !c.archived) },
                        onDelete = { vm.delete(c.id) })
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }

    if (pickBot) {
        RavenSheet(onDismiss = { pickBot = false }, title = "New chat") {
            RavenCard {
                bots.forEachIndexed { i, b ->
                    if (i > 0) RowDivider(inset = 72.dp)
                    ListRow(b.name, subtitle = b.personality, titleWeight = FontWeight.SemiBold,
                        leading = { Avatar(b.name, Color(b.avatarColor), icon = RavenIcons.avatar(b.avatarIcon, b.id)) },
                        onClick = { pickBot = false; vm.newChat(b.id, onOpen) })
                }
            }
            if (bots.size >= 2) RavenCard {
                ListRow("New group chat", icon = RavenIcons.People, iconColor = TileColors.Brand, chevron = true,
                    onClick = { pickBot = false; pickGroup = true })
            }
        }
    }
    if (pickGroup) {
        var chosen by remember { mutableStateOf(setOf<String>()) }
        RavenSheet(onDismiss = { pickGroup = false }, title = "New group chat",
            body = "One bot answers each message: the one you @mention, or the best fit. On this phone they all share one model.") {
            RavenCard {
                bots.forEachIndexed { i, b ->
                    if (i > 0) RowDivider(inset = 72.dp)
                    ListRow(b.name, subtitle = b.personality,
                        leading = { Avatar(b.name, Color(b.avatarColor), icon = RavenIcons.avatar(b.avatarIcon, b.id)) },
                        onClick = { chosen = if (b.id in chosen) chosen - b.id else chosen + b.id },
                        trailing = { if (b.id in chosen) Icon(RavenIcons.Check, "In group", tint = Raven.colors.accent, modifier = Modifier.size(22.dp)) })
                }
            }
            RavenButton("Create group (${chosen.size})", { pickGroup = false; vm.newGroup(bots.filter { it.id in chosen }.map { it.id }, onOpen) },
                enabled = chosen.size >= 2)
        }
    }
}

private class SwipeAction(val label: String, val icon: ImageVector, val color: Color, val onClick: () -> Unit)

/** One chat: icon avatar, title and time, two-line preview. Swipe left for Pin / Archive / Delete; long-press for a menu. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatRow(c: ConversationSummary, onOpen: () -> Unit, onPin: () -> Unit, onArchive: () -> Unit, onDelete: () -> Unit) {
    val colors = Raven.colors
    val tick = rememberTick()
    val scope = rememberCoroutineScope()
    val actions = listOf(
        SwipeAction(if (c.pinned) "Unpin" else "Pin", RavenIcons.Pin, TileColors.Orange, onPin),
        SwipeAction(if (c.archived) "Unarchive" else "Archive", RavenIcons.Archive, TileColors.Indigo, onArchive),
        SwipeAction("Delete", RavenIcons.Trash, TileColors.Red, onDelete),
    )
    val revealPx = with(LocalDensity.current) { (74.dp * actions.size).toPx() }
    val offset = remember { Animatable(0f) }
    var menu by remember { mutableStateOf(false) }
    fun settle(open: Boolean) = scope.launch { offset.animateTo(if (open) -revealPx else 0f) }

    Box(Modifier.fillMaxWidth().height(IntrinsicSize.Min).background(colors.surface1)) {
        Row(Modifier.align(Alignment.CenterEnd).fillMaxHeight()) {
            actions.forEach { a ->
                Column(Modifier.width(74.dp).fillMaxHeight().background(a.color).clickable { tick(); settle(false); a.onClick() },
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Icon(a.icon, null, tint = Color.White, modifier = Modifier.size(22.dp))
                    Text(a.label, color = Color.White, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        Row(
            Modifier
                .offset { IntOffset(offset.value.roundToInt(), 0) }
                .fillMaxWidth()
                .background(colors.surface1)
                .draggable(
                    orientation = Orientation.Horizontal,
                    state = rememberDraggableState { d -> scope.launch { offset.snapTo((offset.value + d).coerceIn(-revealPx * 1.2f, 0f)) } },
                    onDragStopped = { val open = offset.value < -revealPx / 2; if (open) tick(); settle(open) },
                )
                .combinedClickable(onClick = { if (offset.value != 0f) settle(false) else onOpen() }, onLongClick = { tick(); menu = true })
                .heightIn(min = 76.dp)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Avatar(c.botName ?: "?", c.botColor?.let { Color(it) } ?: colors.surface3, icon = RavenIcons.avatar(c.botIcon, c.botId), size = 52.dp)
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(c.title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    if (c.pinned) Icon(RavenIcons.Pin, "Pinned", tint = colors.muted, modifier = Modifier.size(14.dp))
                    Text(timeLabel(c.updatedAt), style = MaterialTheme.typography.bodySmall, color = colors.muted)
                    Icon(RavenIcons.Right, null, tint = colors.faint, modifier = Modifier.size(13.dp))
                }
                Text(c.lastMessage?.replace('\n', ' ')?.take(140) ?: (c.botName ?: "No messages yet"),
                    style = MaterialTheme.typography.bodyMedium, color = colors.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            DropdownMenu(menu, onDismissRequest = { menu = false }, containerColor = colors.menu) {
                actions.forEach { a ->
                    DropdownMenuItem(text = { Text(a.label, color = if (a.label == "Delete") colors.danger else colors.text) },
                        trailingIcon = { Icon(a.icon, null, tint = if (a.label == "Delete") colors.danger else colors.text, modifier = Modifier.size(20.dp)) },
                        onClick = { menu = false; tick(); a.onClick() })
                }
            }
        }
    }
}

/** "09:41" today, "Yesterday", a weekday this week, otherwise "12 Nov". */
internal fun timeLabel(millis: Long): String {
    val zone = ZoneId.systemDefault()
    val t = Instant.ofEpochMilli(millis).atZone(zone)
    val today = LocalDate.now(zone)
    val d = t.toLocalDate()
    return when {
        d == today -> t.format(DateTimeFormatter.ofPattern("HH:mm"))
        d == today.minusDays(1) -> "Yesterday"
        d.isAfter(today.minusDays(7)) -> t.format(DateTimeFormatter.ofPattern("EEE", Locale.getDefault()))
        d.year == today.year -> t.format(DateTimeFormatter.ofPattern("d MMM", Locale.getDefault()))
        else -> t.format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.getDefault()))
    }
}

@Composable
fun NoModelBanner(onModels: () -> Unit) {
    RavenCard(Modifier.padding(bottom = 14.dp)) {
        ListRow("No model installed yet", subtitle = "Download one, or add a cloud key, to start chatting.",
            icon = RavenIcons.Download, iconColor = TileColors.Orange, chevron = true, onClick = onModels)
    }
}
