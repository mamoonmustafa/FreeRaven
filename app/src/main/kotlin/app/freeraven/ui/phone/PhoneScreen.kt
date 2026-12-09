package app.freeraven.ui.phone

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import app.freeraven.core.ui.RavenIcons
import app.freeraven.core.ui.components.RavenSwitch
import app.freeraven.core.ui.components.ToolLooks
import app.freeraven.core.ui.theme.TileColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.freeraven.capabilities.CapabilityItem
import app.freeraven.capabilities.CapabilityRegistry
import app.freeraven.capabilities.CapabilityStatus
import app.freeraven.core.ui.components.ChipTone
import app.freeraven.core.ui.components.Hint
import app.freeraven.core.ui.components.ListRow
import app.freeraven.core.ui.components.RavenCard
import app.freeraven.core.ui.components.RowDivider
import app.freeraven.core.ui.components.SectionLabel
import app.freeraven.core.ui.components.StatusChip
import app.freeraven.core.ui.theme.Raven
import app.freeraven.orchestrator.agent.ToolRisk
import app.freeraven.ui.main.ScreenHeader
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class PhoneViewModel @Inject constructor(
    private val registry: CapabilityRegistry,
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
) : ViewModel() {
    val items = registry.items.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    /** Folders shared through the system picker (files_search looks only here). */
    val folders = kotlinx.coroutines.flow.MutableStateFlow(readFolders())
    fun setEnabled(name: String, on: Boolean) = viewModelScope.launch { registry.setEnabled(name, on) }
    fun refresh() { registry.refresh(); folders.value = readFolders() }
    fun removeFolder(uri: Uri) {
        runCatching { context.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
        refresh()
    }
    private fun readFolders(): List<Uri> = context.contentResolver.persistedUriPermissions.filter { it.isReadPermission }.map { it.uri }
    fun markAsked(permissions: List<String>) = registry.markAsked(permissions)
}

private tailrec fun android.content.Context.findActivity(): android.app.Activity? = when (this) {
    is android.app.Activity -> this
    is android.content.ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** Settings → Phone access: every phone function, as an icon list with switches. */
@Composable
fun PhoneScreen(onBack: () -> Unit, vm: PhoneViewModel = hiltViewModel()) {
    val items by vm.items.collectAsStateWithLifecycle()
    val folders by vm.folders.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // Coming back from Android's settings or a permission dialog: read the state again.
    LifecycleResumeEffect(Unit) { vm.refresh(); onPauseOrDispose { } }

    val askPermissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { vm.refresh() }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            context.contentResolver.takePersistableUriPermission(uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        vm.refresh()
    }
    fun open(intent: Intent) = runCatching { context.startActivity(intent) }
    val appInfo = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
    fun fix(item: CapabilityItem) {
        when (item.status) {
            CapabilityStatus.ASKS_FIRST_USE -> {
                val activity = context.findActivity()
                // Asked before and Android gives no rationale: it will not show the dialog again.
                val blocked = item.askedBefore && activity != null &&
                    item.missingPermissions.none { activity.shouldShowRequestPermissionRationale(it) }
                if (blocked) open(appInfo)
                else {
                    vm.markAsked(item.missingPermissions)
                    askPermissions.launch(item.missingPermissions.toTypedArray())
                }
            }
            CapabilityStatus.NEEDS_ACCESS -> if (item.spec.method == app.freeraven.core.data.db.CapabilityMethod.ACCESSIBILITY)
                open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) else open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(
                Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                android.content.ComponentName(context, "app.freeraven.capabilities.tools.RavenNotificationListener").flattenToString()))
                .onFailure { open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
            CapabilityStatus.NEEDS_FOLDER -> pickFolder.launch(null)
            else -> {}
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ScreenHeader("Phone access", onBack = onBack, backLabel = "Settings")
        Column(Modifier.padding(horizontal = 16.dp)) {
            Hint("Turn a function off and no bot or agent can use it, whatever its tool list says.")
            if (items.isEmpty()) Hint("No phone functions yet.")
            for ((group, rows) in items.groupBy { it.spec.group }) {
                SectionLabel(group)
                RavenCard {
                    rows.forEachIndexed { i, item ->
                        if (i > 0) RowDivider()
                        CapabilityRow(item, onToggle = { vm.setEnabled(item.name, it) }, onFix = { fix(item) })
                    }
                }
            }
            PhotoSearchCard()
            ScreenAccessCard()
            ShizukuCard()
            SectionLabel("Shared folders")
            RavenCard {
                folders.forEach { uri ->
                    ListRow(android.provider.DocumentsContract.getTreeDocumentId(uri).substringAfter(':').ifBlank { "Whole storage" },
                        subtitle = "Files can be found here", icon = RavenIcons.Folder, iconColor = TileColors.Blue,
                        trailing = { LinkAction("Remove") { vm.removeFolder(uri) } })
                    RowDivider()
                }
                ListRow("Add a folder", icon = RavenIcons.Plus, iconColor = TileColors.Brand, titleColor = Raven.colors.accent,
                    onClick = { pickFolder.launch(null) })
            }
            Spacer(Modifier.height(24.dp))
            RavenCard {
                ListRow("App info", subtitle = "If Android stopped asking for a permission", icon = RavenIcons.Info, iconColor = TileColors.Gray,
                    chevron = true, onClick = { open(appInfo) })
            }
            Hint("Permission dialogs and opening other apps only happen while FreeRaven is on screen. If Android says a setting is " +
                "restricted (it does this for sideloaded apps), open App info, tap ⋮ and choose “Allow restricted settings”.")
            Spacer(Modifier.height(16.dp))
        }
    }
}

/** A tinted text button on the right of a row ("Turn on", "Allow"). */
@Composable
internal fun LinkAction(text: String, onClick: () -> Unit) {
    Text(text, color = Raven.colors.accent, style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.minimumInteractiveComponentSize().clickable(onClick = onClick).padding(horizontal = 4.dp))
}

/** One function: icon, name, a second line only when something is missing or works differently, then its switch. */
@Composable
private fun CapabilityRow(item: CapabilityItem, onToggle: (Boolean) -> Unit, onFix: () -> Unit) {
    val look = ToolLooks.of(item.name)
    val c = Raven.colors
    val (line, warn) = when (item.status) {
        // Android refused a restricted permission (SMS) without a dialog: say how to unblock it.
        CapabilityStatus.ASKS_FIRST_USE -> if (item.askedBefore && item.missingPermissions.any { it in app.freeraven.capabilities.CapabilityRegistry.RESTRICTED })
            "Blocked by Android: tap Allow, then ⋮ → Allow restricted settings, then Permissions → SMS" to true
            else "Android asks the first time it is used" to false
        CapabilityStatus.NEEDS_ACCESS -> (if (item.spec.method == app.freeraven.core.data.db.CapabilityMethod.ACCESSIBILITY)
            "Needs Screen access (below)" else "Needs notification access") to true
        CapabilityStatus.NEEDS_FOLDER -> "Needs a shared folder" to true
        CapabilityStatus.NEEDS_SHIZUKU -> "Needs Shizuku (below)" to true
        CapabilityStatus.SETTINGS_ONLY -> "Opens Settings until Shizuku is set up" to false
        CapabilityStatus.OFF -> null to false
        CapabilityStatus.READY -> (if (item.risk == ToolRisk.SENSITIVE) "Always asks before it runs" else null) to false
    }
    ListRow(item.spec.title, subtitle = line, subtitleColor = if (warn) c.warn else null, icon = look.icon, iconColor = look.color,
        trailing = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                when (item.status) {
                    CapabilityStatus.ASKS_FIRST_USE -> LinkAction("Allow", onFix)
                    CapabilityStatus.NEEDS_ACCESS -> LinkAction("Turn on", onFix)
                    CapabilityStatus.NEEDS_FOLDER -> LinkAction("Pick", onFix)
                    else -> {}
                }
                RavenSwitch(item.enabled, onToggle)
            }
        })
}
