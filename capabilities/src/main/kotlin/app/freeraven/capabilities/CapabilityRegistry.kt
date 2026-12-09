package app.freeraven.capabilities

import android.content.Context
import android.content.pm.PackageManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import app.freeraven.core.data.db.CapabilityDao
import app.freeraven.core.data.db.CapabilityEntity
import app.freeraven.core.data.db.CapabilityRisk
import app.freeraven.core.data.db.CapabilityState
import app.freeraven.orchestrator.agent.Access
import app.freeraven.orchestrator.agent.AgentTool
import app.freeraven.orchestrator.agent.CapabilitySpec
import app.freeraven.orchestrator.agent.PhoneTool
import app.freeraven.orchestrator.agent.ToolRisk
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

/** What the phone currently allows. An interface so the gate can be tested without Android. */
interface AccessState {
    fun missingPermissions(permissions: List<String>): List<String>
    /** Remembers that Android's dialog was shown, to tell "never asked" from "don't ask again". */
    fun markAsked(permissions: List<String>)
    fun wasAsked(permission: String): Boolean
    fun notificationAccess(): Boolean
    fun hasFolder(): Boolean
    fun shizukuReady(): Boolean
}

@Singleton
class AndroidAccessState @Inject constructor(
    @ApplicationContext private val context: Context,
    private val shizuku: app.freeraven.shell.ShizukuManager,
) : AccessState {
    private val prefs = context.getSharedPreferences("capabilities", Context.MODE_PRIVATE)

    override fun missingPermissions(permissions: List<String>) =
        permissions.filter { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }

    override fun markAsked(permissions: List<String>) {
        prefs.edit().putStringSet("asked", prefs.getStringSet("asked", emptySet()).orEmpty() + permissions).apply()
    }

    override fun wasAsked(permission: String) = permission in prefs.getStringSet("asked", emptySet()).orEmpty()

    override fun notificationAccess() =
        context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)

    override fun hasFolder() = context.contentResolver.persistedUriPermissions.any { it.isReadPermission }

    override fun shizukuReady(): Boolean { shizuku.refresh(); return shizuku.usable }
}

enum class CapabilityStatus {
    READY,
    /** Android asks for the permission the first time a bot uses it. */
    ASKS_FIRST_USE,
    NEEDS_ACCESS,
    NEEDS_FOLDER,
    NEEDS_SHIZUKU,
    /** Shizuku is not running, so it opens the right Settings screen instead. */
    SETTINGS_ONLY,
    OFF,
}

data class CapabilityItem(
    val name: String,
    val description: String,
    val spec: CapabilitySpec,
    val risk: ToolRisk,
    val enabled: Boolean,
    val status: CapabilityStatus,
    val missingPermissions: List<String>,
    /** Android was asked before; if it no longer shows the dialog, App info is the way. */
    val askedBefore: Boolean,
)

/** Every phone function, its state and whether the user turned it off (Settings → Phone access). */
@Singleton
class CapabilityRegistry @Inject constructor(
    tools: Set<@JvmSuppressWildcards AgentTool>,
    private val dao: CapabilityDao,
    private val access: AccessState,
) {
    val phoneTools: List<PhoneTool> = tools.filterIsInstance<PhoneTool>()
        .sortedWith(compareBy({ it.capability.group }, { it.capability.title }))

    private val recheck = MutableStateFlow(0)

    /** Re-reads permissions; call when the user comes back from a system screen. */
    fun refresh() = recheck.update { it + 1 }

    val items: Flow<List<CapabilityItem>> = combine(dao.observeAll(), recheck) { rows, _ ->
        val byId = rows.associateBy { it.id }
        phoneTools.map { item(it, byId[it.spec.name]?.enabled ?: defaultEnabled(it)) }
    }

    suspend fun isEnabled(tool: PhoneTool): Boolean = dao.get(tool.spec.name)?.enabled ?: defaultEnabled(tool)

    suspend fun setEnabled(name: String, enabled: Boolean) {
        val tool = phoneTools.firstOrNull { it.spec.name == name } ?: return
        val status = status(tool, enabled)
        dao.upsertAll(listOf(CapabilityEntity(
            id = name,
            method = tool.capability.method,
            risk = when (tool.risk) {
                ToolRisk.READ -> CapabilityRisk.READ
                ToolRisk.REVERSIBLE -> CapabilityRisk.REVERSIBLE
                ToolRisk.SENSITIVE -> CapabilityRisk.SENSITIVE
            },
            state = when (status) {
                CapabilityStatus.READY, CapabilityStatus.OFF, CapabilityStatus.SETTINGS_ONLY -> CapabilityState.AVAILABLE
                CapabilityStatus.ASKS_FIRST_USE -> CapabilityState.NEEDS_PERMISSION
                CapabilityStatus.NEEDS_ACCESS, CapabilityStatus.NEEDS_FOLDER -> CapabilityState.SPECIAL_ACCESS
                CapabilityStatus.NEEDS_SHIZUKU -> CapabilityState.SHIZUKU_REQUIRED
            },
            androidPermissions = tool.capability.permissions,
            enabled = enabled,
        )))
    }

    fun item(tool: PhoneTool, enabled: Boolean) = CapabilityItem(
        name = tool.spec.name,
        description = tool.spec.description,
        spec = tool.capability,
        risk = tool.risk,
        enabled = enabled,
        status = status(tool, enabled),
        missingPermissions = access.missingPermissions(tool.capability.permissions + tool.capability.optionalPermissions),
        askedBefore = tool.capability.permissions.any { access.wasAsked(it) },
    )

    fun markAsked(permissions: List<String>) = access.markAsked(permissions)

    fun status(tool: PhoneTool, enabled: Boolean): CapabilityStatus = when {
        !enabled -> CapabilityStatus.OFF
        else -> when (tool.capability.access) {
            // Screen tools need the accessibility service the user turns on.
            Access.NONE -> if (tool.capability.method == app.freeraven.core.data.db.CapabilityMethod.ACCESSIBILITY &&
                app.freeraven.capabilities.tools.RavenAccessibilityService.instance == null) CapabilityStatus.NEEDS_ACCESS else CapabilityStatus.READY
            Access.RUNTIME -> if (access.missingPermissions(tool.capability.permissions).isEmpty()) CapabilityStatus.READY else CapabilityStatus.ASKS_FIRST_USE
            Access.NOTIFICATIONS -> if (access.notificationAccess()) CapabilityStatus.READY else CapabilityStatus.NEEDS_ACCESS
            Access.FOLDER -> if (access.hasFolder()) CapabilityStatus.READY else CapabilityStatus.NEEDS_FOLDER
            Access.SHIZUKU -> when {
                access.shizukuReady() -> CapabilityStatus.READY
                tool.capability.shizukuFallback -> CapabilityStatus.SETTINGS_ONLY
                else -> CapabilityStatus.NEEDS_SHIZUKU
            }
        }
    }

    companion object {
        /** Tools that are off until the user turns them on, whatever a bot's tool list says. */
        val OFF_BY_DEFAULT = setOf("shell_run")

        /** "Hard restricted" permissions: for apps installed from an APK, Android may refuse them without a dialog. */
        val RESTRICTED = setOf(android.Manifest.permission.READ_SMS, android.Manifest.permission.SEND_SMS,
            android.Manifest.permission.RECEIVE_SMS, android.Manifest.permission.READ_CALL_LOG)
        fun defaultEnabled(tool: PhoneTool) = tool.spec.name !in OFF_BY_DEFAULT

        /** "android.permission.READ_CONTACTS" → "read contacts". */
        fun permissionLabel(permission: String) = permission.substringAfterLast('.').replace('_', ' ').lowercase()
    }
}
