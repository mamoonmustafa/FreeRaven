package app.freeraven.orchestrator

import app.freeraven.core.data.db.ActorType
import app.freeraven.core.data.db.AuditDao
import app.freeraven.core.data.db.AuditEntryEntity
import app.freeraven.core.data.db.AuditResult
import app.freeraven.core.data.db.MessageDao
import app.freeraven.core.data.db.TaskDao
import app.freeraven.orchestrator.agent.AgentService
import app.freeraven.orchestrator.agent.ApprovalBroker
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Emergency stop: one call halts every chat reply, agent task
 * and pending approval, marks them stopped in the database and logs it.
 * Actions already handed to Android cannot be undone; the task logs show which
 * steps completed.
 */
@Singleton
class RunSupervisor @Inject constructor(
    private val chat: ChatService,
    private val agents: AgentService,
    private val approvals: ApprovalBroker,
    private val messages: MessageDao,
    private val tasks: TaskDao,
    private val audit: AuditDao,
    private val images: app.freeraven.imagegen.ImageGenerator,
) {
    /** True while anything is running: drives the red Stop bar. */
    val anythingRunning: Flow<Boolean> = combine(chat.live, agents.live, approvals.pending, images.state) { c, a, p, i ->
        c.isNotEmpty() || a.isNotEmpty() || p.isNotEmpty() || i !is app.freeraven.imagegen.ImageGenState.Idle
    }

    suspend fun emergencyStop() {
        chat.stopAll()
        agents.stopAll()
        images.stopAll()
        approvals.denyAll()
        messages.stopAllStreaming()
        tasks.stopAllActive(System.currentTimeMillis())
        audit.insert(AuditEntryEntity(timestamp = System.currentTimeMillis(), actorType = ActorType.USER, actorId = null,
            action = "emergency_stop", argumentsJson = null, result = AuditResult.OK))
    }
}
