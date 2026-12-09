package app.freeraven.orchestrator.agent

import android.content.Intent
import kotlinx.coroutines.flow.first
import app.freeraven.core.data.db.ActorType
import app.freeraven.core.data.db.AuditDao
import app.freeraven.core.data.db.AuditEntryEntity
import app.freeraven.core.data.db.AuditResult
import app.freeraven.core.data.db.CapabilityMethod
import javax.inject.Inject
import javax.inject.Singleton

/** What a phone capability needs before it can run. */
enum class Access {
    /** Nothing beyond normal app permissions declared in the manifest. */
    NONE,
    /** Android runtime permissions ([CapabilitySpec.permissions]), asked at first use. */
    RUNTIME,
    /** Notification access (Settings → Notification access). */
    NOTIFICATIONS,
    /** Shizuku running and authorised (falls back to opening settings when not). */
    SHIZUKU,
    /** A folder the user picked in Settings → Phone access (Storage Access Framework). */
    FOLDER,
}

data class CapabilitySpec(
    val title: String,
    val group: String,
    val method: CapabilityMethod,
    val access: Access = Access.NONE,
    val permissions: List<String> = emptyList(),
    /** Asked for together with [permissions] but not required (e.g. precise location). */
    val optionalPermissions: List<String> = emptyList(),
    /** One line on how it works, shown in Settings → Phone access. */
    val how: String,
    /** Opens another app or screen, which Android allows only while FreeRaven is visible. */
    val needsScreen: Boolean = method == CapabilityMethod.INTENT,
    /** Without Shizuku, opens the right Settings screen for the user instead. */
    val shizukuFallback: Boolean = false,
)

/** A phone function exposed as a tool. Its risk is fixed in code, never chosen by the model. */
interface PhoneTool : AgentTool {
    val capability: CapabilitySpec

    /** Null when the tool can run; otherwise why not (e.g. photo search is off). */
    suspend fun notReady(): String? = null
}

/**
 * Lets background work use the screen the user has open: Android only allows
 * permission dialogs and starting other apps from a visible activity.
 * MainActivity attaches itself while it is on screen.
 */
interface ForegroundHost {
    /** Starts another app or screen: true if it opened, false if no app handles it, null if FreeRaven is not on screen. */
    suspend fun start(intent: Intent): Boolean?
    /** Shows Android's permission dialog; returns which permissions are now granted. */
    suspend fun requestPermissions(permissions: List<String>): Map<String, Boolean>
    /** Starts an activity and waits for its result (e.g. the camera). */
    suspend fun startForResult(intent: Intent): Pair<Int, Intent?>?
}

@Singleton
class ForegroundBridge @Inject constructor() {
    @Volatile private var host: ForegroundHost? = null
    private val _visible = kotlinx.coroutines.flow.MutableStateFlow(false)
    /** FreeRaven is on screen. */
    val visible: kotlinx.coroutines.flow.StateFlow<Boolean> = _visible

    fun attach(h: ForegroundHost) { host = h; _visible.value = true }
    fun detach(h: ForegroundHost) { if (host === h) { host = null; _visible.value = false } }

    val isVisible: Boolean get() = host != null

    private val _waiting = kotlinx.coroutines.flow.MutableStateFlow<List<String>>(emptyList())
    /** Actions waiting for FreeRaven to come on screen (e.g. "Set alarm"); a notification asks the user to open it. */
    val waitingForScreen: kotlinx.coroutines.flow.StateFlow<List<String>> = _waiting

    /**
     * Waits up to [timeoutMs] for FreeRaven to be on screen, so a task running in the background can
     * still open the clock app or a permission dialog once the user taps the notification.
     */
    suspend fun awaitVisible(what: String, timeoutMs: Long = SCREEN_WAIT_MS): Boolean {
        if (isVisible) return true
        _waiting.value = _waiting.value + what
        return try {
            kotlinx.coroutines.withTimeoutOrNull(timeoutMs) { _visible.first { it } } != null && isVisible
        } finally {
            _waiting.value = _waiting.value - what
        }
    }

    /**
     * Answers waited for across activity recreation (rotation, dark-mode switch): the new
     * activity's result launcher completes these, so a photo or a permission answer is not lost.
     */
    @Volatile var permissionAnswer: kotlinx.coroutines.CompletableDeferred<Map<String, Boolean>>? = null
    @Volatile var activityAnswer: kotlinx.coroutines.CompletableDeferred<Pair<Int, Intent?>?>? = null

    /** Returns null if the app is not on screen. */
    suspend fun start(intent: Intent): Boolean? = host?.start(intent)
    suspend fun requestPermissions(permissions: List<String>): Map<String, Boolean>? = host?.requestPermissions(permissions)
    suspend fun startForResult(intent: Intent): Pair<Int, Intent?>? = host?.startForResult(intent)

    companion object {
        const val NOT_VISIBLE = "FreeRaven has to be open on screen to do this. Ask the user to open the app and try again."
        /** How long a background task waits for the user to open FreeRaven (same as an approval). */
        const val SCREEN_WAIT_MS = 120_000L
    }
}

/** Writes one audit entry per tool call (Settings → Privacy). */
@Singleton
class AuditLog @Inject constructor(private val dao: AuditDao) : AuditSink {
    private val writes = java.util.concurrent.atomic.AtomicInteger()

    override suspend fun record(tool: String, summary: String, outcome: AuditOutcome, detail: String?, ctx: ToolContext) {
        // Keep 30 days, at most 5000 entries; checked on the first write and every 200th after.
        if (writes.getAndIncrement() % 200 == 0) {
            runCatching { dao.prune(System.currentTimeMillis() - 30L * 24 * 3600 * 1000, 5000) }
        }
        dao.insert(AuditEntryEntity(
            timestamp = System.currentTimeMillis(),
            actorType = if (ctx.agentId != null) ActorType.AGENT else ActorType.BOT,
            actorId = ctx.agentId ?: ctx.botId,
            action = tool,
            argumentsJson = summary.take(2000),
            result = when (outcome) {
                AuditOutcome.OK -> AuditResult.OK
                AuditOutcome.FAILED, AuditOutcome.UNAVAILABLE -> AuditResult.FAILED
                AuditOutcome.BLOCKED, AuditOutcome.DENIED -> AuditResult.DENIED
            },
            detail = listOfNotNull(outcome.name.lowercase(), detail).joinToString(": ").take(500),
        ))
    }
}
