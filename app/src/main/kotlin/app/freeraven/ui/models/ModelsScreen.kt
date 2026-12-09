package app.freeraven.ui.models

import app.freeraven.core.ui.components.RavenSwitch
import android.app.Application
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import app.freeraven.core.ui.RavenIcons
import app.freeraven.core.ui.components.IconTile
import app.freeraven.core.ui.components.SegmentedControl
import app.freeraven.core.ui.theme.TileColors
import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.freeraven.core.data.SettingsRepository
import app.freeraven.core.data.db.ModelCategory
import app.freeraven.core.data.db.ModelStatus
import app.freeraven.core.model.ModelItem
import app.freeraven.core.model.ModelRepository
import app.freeraven.core.model.catalog.CatalogModel
import app.freeraven.core.model.chat.ModelRef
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
import app.freeraven.device.DeviceInfo
import app.freeraven.ui.main.ScreenHeader
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class ModelsUi(
    val items: List<ModelItem> = emptyList(),
    val ramTierGb: Int = 16,
    val wifiOnly: Boolean = true,
    val accepted: Set<String> = emptySet(),
    val defaultRef: String? = null,
    val freeBytes: Long = 0,
    val importProgress: Float? = null,
    val message: String? = null,
) {
    val usedBytes: Long get() = items.filter { it.installed }.sumOf { it.sizeBytes }
}

@HiltViewModel
class ModelsViewModel @Inject constructor(
    app: Application,
    private val repo: ModelRepository,
    private val settings: SettingsRepository,
    private val local: app.freeraven.inference.llm.LocalChatBackend,
    private val tuning: app.freeraven.inference.llm.ThreadTuning,
) : AndroidViewModel(app) {
    /** Speed test progress ("testing 6 threads…"), or null when idle. */
    val benchProgress = MutableStateFlow<String?>(null)
    val benchTick = MutableStateFlow(0)
    private val chatModels = repo.installedChatModels.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** "9.4 tokens/s with 6 threads" after a speed test of this model. */
    fun speedOf(id: String): String? { benchTick.value; return chatModels.value.firstOrNull { it.id == id }?.ggufPath?.let(tuning::summary) }

    fun speedTest(id: String) {
        if (benchProgress.value != null) return
        viewModelScope.launch {
            benchProgress.value = "Starting…"
            try {
                local.benchmark(id) { benchProgress.value = it }
            } catch (e: Exception) {
                transient.value = null to (e.message ?: "The speed test failed")
            } finally {
                benchProgress.value = null
                benchTick.value++
            }
        }
    }
    val ramTier = DeviceInfo.read(app).ramTierGb
    private val transient = MutableStateFlow<Pair<Float?, String?>>(null to null)

    val state: StateFlow<ModelsUi> = combine(
        repo.items, settings.acceptedLicenses, settings.wifiOnlyDownloads, settings.defaultModel, transient,
    ) { items, accepted, wifi, def, t ->
        ModelsUi(items, ramTier, wifi, accepted, def, repo.freeBytes(), t.first, t.second)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ModelsUi(ramTierGb = ramTier))

    /** Licences that must be accepted before these models can be downloaded. */
    fun licencesNeeded(models: List<CatalogModel>): List<CatalogModel> =
        models.filter { it.licenseNeedsAcceptance && it.license !in state.value.accepted }.distinctBy { it.license }

    fun download(models: List<CatalogModel>, acceptLicences: Boolean) = viewModelScope.launch {
        if (acceptLicences) licencesNeeded(models).forEach { settings.acceptLicense(it.license) }
        models.forEach { repo.download(it.id) }
    }

    fun suggestedToDownload(): List<CatalogModel> {
        val installed = state.value.items.filter { it.status != ModelStatus.NOT_INSTALLED && it.status != ModelStatus.FAILED }.map { it.id }.toSet()
        return repo.suggestedFor(ramTier).filter { it.id !in installed }
    }

    fun cancel(id: String) = viewModelScope.launch { repo.cancel(id) }
    fun delete(id: String) = viewModelScope.launch {
        repo.delete(id)
        if (settings.defaultModel.first() == ModelRef.local(id)) settings.setDefaultModel(null)
    }
    fun setDefault(id: String) = viewModelScope.launch { settings.setDefaultModel(ModelRef.local(id)) }

    fun setWifiOnly(v: Boolean) = viewModelScope.launch {
        settings.setWifiOnlyDownloads(v)
        repo.restartWorker()
    }

    fun import(uri: Uri) = viewModelScope.launch {
        transient.value = 0f to null
        val msg = try {
            val m = repo.importGguf(uri) { p -> transient.value = p to null }
            "Imported ${m.name}"
        } catch (e: Exception) {
            e.message ?: "Import failed"
        }
        transient.value = null to msg
    }

    fun clearMessage() { transient.value = transient.value.first to null }
}

private val CATEGORY_ORDER = listOf(
    ModelCategory.CHAT to "Chat models",
    ModelCategory.VISION to "Vision",
    ModelCategory.STT to "Speech to text",
    ModelCategory.TTS to "Voices",
    ModelCategory.EMBEDDING to "Memory",
    ModelCategory.UTILITY to "Helpers",
    ModelCategory.IMAGE to "Image generation",
)

/** Tabs of the Models screen: what each model is for. */
private val TABS = listOf(
    "Chat" to listOf(ModelCategory.CHAT),
    "Voice" to listOf(ModelCategory.STT, ModelCategory.TTS),
    "Vision" to listOf(ModelCategory.VISION),
    "Images" to listOf(ModelCategory.IMAGE),
    "Helpers" to listOf(ModelCategory.EMBEDDING, ModelCategory.UTILITY),
)

/** Settings → Models: tabs, storage bar, Get → progress ring → tick. */
@Composable
fun ModelsScreen(onBack: () -> Unit, vm: ModelsViewModel = hiltViewModel()) {
    val s by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val uri = LocalUriHandler.current
    var licenceFor by remember { mutableStateOf<List<CatalogModel>?>(null) }
    var deleteFor by remember { mutableStateOf<ModelItem?>(null) }
    var tab by remember { mutableStateOf(0) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::import) }
    fun size(b: Long) = Formatter.formatShortFileSize(context, b)
    val c = Raven.colors

    fun requestDownload(models: List<CatalogModel>) {
        if (models.isEmpty()) return
        if (vm.licencesNeeded(models).isEmpty()) vm.download(models, false) else licenceFor = models
    }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Models", onBack = onBack, backLabel = "Settings")
        LazyColumn(Modifier.padding(horizontal = 16.dp)) {
            item {
                SegmentedControl(TABS.map { it.first }, tab, { tab = it }, Modifier.padding(top = 4.dp, bottom = 16.dp))
                // Storage: what the models use, against what is free.
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.surface1).padding(14.dp)) {
                    Row(Modifier.fillMaxWidth()) {
                        Text("Storage", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        Text("${size(s.usedBytes)} of ${size(s.usedBytes + s.freeBytes)}", style = MaterialTheme.typography.bodyMedium, color = c.muted)
                    }
                    val frac = if (s.usedBytes + s.freeBytes > 0) s.usedBytes.toFloat() / (s.usedBytes + s.freeBytes) else 0f
                    Box(Modifier.padding(top = 9.dp).fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).background(c.surface2)) {
                        Box(Modifier.fillMaxWidth(frac.coerceIn(0.01f, 1f)).fillMaxHeight().background(TileColors.Indigo))
                    }
                    Text("${s.items.count { it.installed }} models installed · ${size(s.freeBytes)} free on the phone",
                        style = MaterialTheme.typography.bodySmall, color = c.muted, modifier = Modifier.padding(top = 7.dp))
                }
                Spacer(Modifier.height(16.dp))
                RavenCard {
                    ListRow("Download on Wi-Fi only", icon = RavenIcons.Wifi, iconColor = TileColors.Blue,
                        trailing = { RavenSwitch(checked = s.wifiOnly, onCheckedChange = vm::setWifiOnly) })
                }
                val pack = vm.suggestedToDownload()
                if (pack.isNotEmpty()) {
                    Spacer(Modifier.height(16.dp))
                    RavenCard {
                        ListRow("Get the suggested models", subtitle = "${pack.size} models · ${size(pack.sumOf { it.sizeBytes })} · picked for ${s.ramTierGb} GB phones",
                            icon = RavenIcons.Star, iconColor = TileColors.Orange,
                            trailing = { GetButton { requestDownload(pack) } })
                    }
                }
                s.message?.let { Hint(it) }
                s.importProgress?.let {
                    LinearProgressIndicator(progress = { it }, Modifier.fillMaxWidth().padding(top = 8.dp), color = c.accent, trackColor = c.surface3)
                    Hint("Copying into app storage… ${(it * 100).toInt()}%")
                }
            }
            val cats = TABS[tab].second
            for (cat in cats) {
                val list = s.items.filter { it.category == cat }
                if (list.isEmpty()) continue
                item {
                    SectionLabel(when {
                        cat == ModelCategory.CHAT -> "Tap an installed model to use it for new chats"
                        else -> CATEGORY_ORDER.firstOrNull { it.first == cat }?.second ?: ""
                    })
                }
                item {
                    RavenCard {
                        list.forEachIndexed { i, m ->
                            if (i > 0) RowDivider()
                            ModelRow(m, s, ::size, onDownload = { m.catalog?.let { requestDownload(listOf(it)) } },
                                onCancel = { vm.cancel(m.id) }, onDelete = { deleteFor = m }, onDefault = { vm.setDefault(m.id) },
                                speed = vm.speedOf(m.id), onSpeedTest = { vm.speedTest(m.id) })
                        }
                    }
                }
            }
            if (tab == 0) item {
                val progress by vm.benchProgress.collectAsStateWithLifecycle()
                vm.benchTick.collectAsStateWithLifecycle().value
                val defaultId = s.defaultRef?.let { ModelRef.localId(it) } ?: s.items.firstOrNull { it.installed && it.category == ModelCategory.CHAT }?.id
                if (defaultId != null) {
                    Spacer(Modifier.height(24.dp))
                    RavenCard {
                        ListRow("Speed test", subtitle = progress ?: vm.speedOf(defaultId)?.let { "Default model: $it" }
                            ?: "Finds the fastest settings for your default model on this phone (about a minute)",
                            icon = RavenIcons.Gauge, iconColor = TileColors.Dark, onClick = { vm.speedTest(defaultId) },
                            trailing = { if (progress != null) CircularProgressIndicator(Modifier.size(22.dp), color = c.accent, strokeWidth = 2.5.dp, trackColor = c.surface3) })
                    }
                    Hint("Long-press a model for its own speed test. The heat guard slows replies a little when the phone is very hot and stops them if it gets critical.")
                }
            }
            if (tab == 0) item {
                Spacer(Modifier.height(24.dp))
                RavenCard {
                    ListRow("Import a GGUF file", subtitle = "Use a chat model you already have on the phone", icon = RavenIcons.Folder,
                        iconColor = TileColors.Blue, chevron = true, onClick = { picker.launch(arrayOf("*/*")) })
                }
            }
            item {
                Hint("Downloads come from Hugging Face and every file is checked against its SHA-256 fingerprint before it is used. " +
                    "Models over 4B are marked Large: they need more memory and can be slower. Long-press an installed model to delete it.")
                Spacer(Modifier.height(16.dp))
            }
        }
    }

    licenceFor?.let { models ->
        val needed = vm.licencesNeeded(models)
        RavenSheet(onDismiss = { licenceFor = null }, title = "Accept the model licence",
            body = "These models are free to use under their own terms. FreeRaven downloads them for you; read the terms before you continue.") {
            RavenCard {
                needed.forEachIndexed { i, m ->
                    if (i > 0) RowDivider()
                    ListRow(m.license, subtitle = m.name, icon = RavenIcons.Doc, iconColor = TileColors.Gray, chevron = true, onClick = { uri.openUri(m.licenseUrl) })
                }
            }
            RavenButton("Accept and download", {
                vm.download(models, acceptLicences = true)
                licenceFor = null
            })
            RavenButton("Cancel", { licenceFor = null }, style = ButtonStyle.Secondary)
        }
    }

    deleteFor?.let { m ->
        RavenSheet(onDismiss = { deleteFor = null }, title = "Delete ${m.name}?",
            body = "Frees ${size(m.sizeBytes)}. You can download it again later.") {
            RavenButton("Delete", { vm.delete(m.id); deleteFor = null }, style = ButtonStyle.Danger)
            RavenButton("Cancel", { deleteFor = null }, style = ButtonStyle.Secondary)
        }
    }
}

/** App-Store-style "Get" button. */
@Composable
private fun GetButton(label: String = "Get", onClick: () -> Unit) {
    val c = Raven.colors
    Box(Modifier.minimumInteractiveComponentSize().clip(CircleShape).background(c.surface2).clickable(onClick = onClick)
        .padding(horizontal = 16.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
        Text(label, color = c.accent, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ModelRow(
    m: ModelItem,
    s: ModelsUi,
    size: (Long) -> String,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
    onDefault: () -> Unit,
    speed: String? = null,
    onSpeedTest: () -> Unit = {},
) {
    val c = Raven.colors
    val tooBig = (m.catalog?.minRamGb ?: 0) > s.ramTierGb
    val isDefault = s.defaultRef == ModelRef.local(m.id)
    val canDefault = m.installed && m.category == ModelCategory.CHAT && m.usableNow
    var menu by remember { mutableStateOf(false) }
    val (icon, color) = when (m.category) {
        ModelCategory.CHAT -> RavenIcons.Cpu to TileColors.Indigo
        ModelCategory.STT, ModelCategory.TTS -> RavenIcons.Wave to TileColors.Pink
        ModelCategory.VISION -> RavenIcons.Eye to TileColors.Orange
        ModelCategory.IMAGE -> RavenIcons.Image to TileColors.Brand
        else -> RavenIcons.Spark to TileColors.Purple
    }
    val large = (m.catalog?.paramsB ?: 0.0) > 4.5
    Column(Modifier.combinedClickable(onClick = { if (canDefault && !isDefault) onDefault() }, onLongClick = { if (m.installed) menu = true })) {
        Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(13.dp)) {
            IconTile(icon, color)
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(m.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    if (large) Badge("Large", c.muted)
                    if (m.catalog?.suggested == true && !m.installed) Badge("Suggested", c.accent)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Meta(RavenIcons.Download, size(m.sizeBytes))
                    m.catalog?.quant?.let { Meta(RavenIcons.Gauge, it) }
                    if (m.installed) Meta(RavenIcons.Check, if (isDefault) "Default" else "Installed", tint = c.ok)
                    speed?.let { Meta(RavenIcons.Gauge, it.substringBefore(" with"), tint = c.accent) }
                }
                m.catalog?.description?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = c.muted, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                m.catalog?.usableFromPhase?.let { if (it >= 90) Text("Not used yet", style = MaterialTheme.typography.bodySmall, color = c.warn) }
            }
            when (m.status) {
                ModelStatus.INSTALLED -> if (isDefault) Icon(RavenIcons.Check, "Default", tint = c.accent, modifier = Modifier.size(22.dp))
                ModelStatus.DOWNLOADING, ModelStatus.QUEUED -> Box(Modifier.size(44.dp).clip(CircleShape).clickable(onClick = onCancel),
                    contentAlignment = Alignment.Center) {
                    // Progress ring; the square in the middle means "tap to cancel".
                    CircularProgressIndicator(progress = { m.progress }, Modifier.size(30.dp), color = c.accent, strokeWidth = 3.dp, trackColor = c.surface3)
                    Box(Modifier.size(9.dp).clip(RoundedCornerShape(2.dp)).background(c.accent))
                }
                ModelStatus.FAILED -> GetButton("Retry", onDownload)
                ModelStatus.NOT_INSTALLED -> if (tooBig) Text("Needs ${m.catalog?.minRamGb} GB", style = MaterialTheme.typography.bodySmall, color = c.danger)
                    else GetButton("Get", onDownload)
            }
        }
        m.error?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = if (m.status == ModelStatus.FAILED) c.danger else c.muted,
                modifier = Modifier.padding(start = 57.dp, end = 14.dp, bottom = 10.dp))
        }
        DropdownMenu(menu, onDismissRequest = { menu = false }, containerColor = c.menu) {
            if (canDefault && !isDefault) DropdownMenuItem(text = { Text("Use for new chats") }, onClick = { menu = false; onDefault() },
                trailingIcon = { Icon(RavenIcons.Check, null, modifier = Modifier.size(20.dp)) })
            if (canDefault) DropdownMenuItem(text = { Text("Speed test") }, onClick = { menu = false; onSpeedTest() },
                trailingIcon = { Icon(RavenIcons.Gauge, null, modifier = Modifier.size(20.dp)) })
            DropdownMenuItem(text = { Text("Delete (${size(m.sizeBytes)})", color = c.danger) }, onClick = { menu = false; onDelete() },
                trailingIcon = { Icon(RavenIcons.Trash, null, tint = c.danger, modifier = Modifier.size(20.dp)) })
        }
    }
}

@Composable
private fun Badge(text: String, color: androidx.compose.ui.graphics.Color) {
    Text(text, style = MaterialTheme.typography.labelSmall, color = color, maxLines = 1,
        modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(Raven.colors.surface2).padding(horizontal = 6.dp, vertical = 1.dp))
}

@Composable
private fun Meta(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, tint: androidx.compose.ui.graphics.Color = Raven.colors.muted) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(13.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, color = tint, maxLines = 1)
    }
}
