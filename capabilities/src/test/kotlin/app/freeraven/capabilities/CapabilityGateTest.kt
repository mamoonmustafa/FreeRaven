package app.freeraven.capabilities

import android.content.Intent
import app.freeraven.core.data.db.CapabilityDao
import app.freeraven.core.data.db.CapabilityEntity
import app.freeraven.core.data.db.CapabilityMethod
import app.freeraven.core.data.db.CapabilityState
import app.freeraven.orchestrator.agent.Access
import app.freeraven.orchestrator.agent.AgentTool
import app.freeraven.orchestrator.agent.CapabilitySpec
import app.freeraven.orchestrator.agent.ForegroundBridge
import app.freeraven.orchestrator.agent.ForegroundHost
import app.freeraven.orchestrator.agent.PhoneTool
import app.freeraven.orchestrator.agent.Readiness
import app.freeraven.orchestrator.agent.ToolContext
import app.freeraven.orchestrator.agent.ToolResult
import app.freeraven.orchestrator.agent.ToolRisk
import app.freeraven.orchestrator.agent.ToolSpec
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CapabilityGateTest {
    private class FakeTool(name: String, access: Access, perms: List<String> = emptyList()) : PhoneTool {
        override val spec = ToolSpec(name, "test", JsonObject(emptyMap()))
        override val risk = ToolRisk.REVERSIBLE
        override val capability = CapabilitySpec(name, "Test", CapabilityMethod.INTENT, access, perms, how = "test")
        override suspend fun run(args: JsonObject, ctx: ToolContext) = ToolResult("ran")
    }

    private class FakeAccess : AccessState {
        val granted = mutableSetOf<String>()
        var notifications = false
        override fun missingPermissions(permissions: List<String>) = permissions.filter { it !in granted }
        val asked = mutableSetOf<String>()
        override fun markAsked(permissions: List<String>) { asked += permissions }
        override fun wasAsked(permission: String) = permission in asked
        override fun notificationAccess() = notifications
        override fun hasFolder() = false
        override fun shizukuReady() = false
    }

    private class FakeDao : CapabilityDao {
        val rows = MutableStateFlow<Map<String, CapabilityEntity>>(emptyMap())
        override fun observeAll(): Flow<List<CapabilityEntity>> = MutableStateFlow(rows.value.values.toList())
        override suspend fun get(id: String) = rows.value[id]
        override suspend fun upsertAll(capabilities: List<CapabilityEntity>) { rows.value = rows.value + capabilities.associateBy { it.id } }
        override suspend fun setState(id: String, state: CapabilityState) {}
    }

    /** Pretends to be the visible screen; [answer] decides what the user taps in the dialog. */
    private class FakeHost(val access: FakeAccess, val answer: Boolean) : ForegroundHost {
        var asked = emptyList<String>()
        override suspend fun start(intent: Intent) = true
        override suspend fun startForResult(intent: Intent): Pair<Int, Intent?>? = null
        override suspend fun requestPermissions(permissions: List<String>): Map<String, Boolean> {
            asked = permissions
            if (answer) access.granted += permissions
            return permissions.associateWith { answer }
        }
    }

    private val ctx = ToolContext(taskId = null, botId = "raven", agentId = null)
    private val contacts = FakeTool("contacts_search", Access.RUNTIME, listOf("android.permission.READ_CONTACTS"))
    private val alarm = FakeTool("alarm_set", Access.NONE)
    private val notes = FakeTool("notifications_read", Access.NOTIFICATIONS)
    private val shell = FakeTool("shell_run", Access.SHIZUKU)

    /** The runner's order: check, (guardrails and approval), then acquire. */
    private suspend fun CapabilityGate.prepare(tool: AgentTool): Readiness =
        (check(tool, ctx) as? Readiness.Unavailable) ?: acquire(tool, ctx)

    private fun setup(): Triple<CapabilityGate, FakeAccess, ForegroundBridge> {
        val access = FakeAccess()
        val dao = FakeDao()
        val registry = CapabilityRegistry(setOf<AgentTool>(contacts, alarm, notes, shell), dao, access)
        val bridge = ForegroundBridge()
        return Triple(CapabilityGate(registry, access, bridge), access, bridge)
    }

    @Test fun builtInToolsAreAlwaysReady() = runTest {
        val (gate, access, bridge) = setup()
        bridge.attach(FakeHost(access, answer = true))
        val plain = object : AgentTool {
            override val spec = ToolSpec("calculator", "", JsonObject(emptyMap()))
            override val risk = ToolRisk.READ
            override suspend fun run(args: JsonObject, ctx: ToolContext) = ToolResult("")
        }
        assertEquals(Readiness.Ready, gate.prepare(plain))
        assertEquals(Readiness.Ready, gate.prepare(alarm))
    }

    @Test fun missingPermissionIsAskedForOnScreen() = runTest {
        val (gate, access, bridge) = setup()
        val host = FakeHost(access, answer = true)
        bridge.attach(host)
        assertEquals(Readiness.Ready, gate.prepare(contacts))
        assertEquals(listOf("android.permission.READ_CONTACTS"), host.asked)
        // Granted now: no second dialog.
        host.asked = emptyList()
        assertEquals(Readiness.Ready, gate.prepare(contacts))
        assertEquals(emptyList<String>(), host.asked)
    }

    @Test fun refusedPermissionFailsClosed() = runTest {
        val (gate, access, bridge) = setup()
        bridge.attach(FakeHost(access, answer = false))
        val r = gate.prepare(contacts)
        assertTrue(r is Readiness.Unavailable && "read contacts" in r.reason)
    }

    @Test fun dialogAnswerIsNotTrusted() = runTest {
        val (gate, access, bridge) = setup()
        // The dialog claims success but Android still reports the permission missing.
        bridge.attach(object : ForegroundHost {
            override suspend fun start(intent: Intent) = true
            override suspend fun startForResult(intent: Intent): Pair<Int, Intent?>? = null
            override suspend fun requestPermissions(permissions: List<String>) = permissions.associateWith { true }
        })
        assertTrue(gate.prepare(contacts) is Readiness.Unavailable)
        assertTrue(access.granted.isEmpty())
    }

    @Test fun appNotOnScreenFailsTheSideEffectFreeCheck() = runTest {
        val (gate) = setup()
        // Missing permission, or a tool that opens another app: both need the screen.
        assertEquals(Readiness.Unavailable(ForegroundBridge.NOT_VISIBLE), gate.check(contacts, ctx))
        assertEquals(Readiness.Unavailable(ForegroundBridge.NOT_VISIBLE), gate.check(alarm, ctx))
    }

    @Test fun backgroundTaskWaitsForTheUserToOpenTheApp() = runTest {
        val (gate, access, bridge) = setup()
        // An agent in the background wants to set an alarm: it waits (and a notification asks) instead of failing.
        val check = async { gate.check(alarm, ctx) }
        runCurrent()
        assertEquals(listOf("alarm_set"), bridge.waitingForScreen.value)
        bridge.attach(FakeHost(access, answer = true)) // the user taps the notification
        assertEquals(Readiness.Ready, check.await())
        assertTrue(bridge.waitingForScreen.value.isEmpty())
    }

    @Test fun checkNeverShowsADialog() = runTest {
        val (gate, access, bridge) = setup()
        val host = FakeHost(access, answer = true)
        bridge.attach(host)
        assertEquals(Readiness.Ready, gate.check(contacts, ctx))
        assertEquals(emptyList<String>(), host.asked)
    }

    @Test fun specialAccessAndShizukuAreReported() = runTest {
        val (gate, access, bridge) = setup()
        bridge.attach(FakeHost(access, answer = true))
        assertTrue(gate.prepare(notes) is Readiness.Unavailable)
        access.notifications = true
        assertEquals(Readiness.Ready, gate.prepare(notes))
        assertTrue(gate.prepare(shell) is Readiness.Unavailable)
    }

    @Test fun turnedOffInPhoneTabWins() = runTest {
        val access = FakeAccess()
        val dao = FakeDao()
        val registry = CapabilityRegistry(setOf<AgentTool>(alarm, shell), dao, access)
        val bridge = ForegroundBridge().also { it.attach(FakeHost(access, answer = true)) }
        val gate = CapabilityGate(registry, access, bridge)
        registry.setEnabled("alarm_set", false)
        val r = gate.prepare(alarm)
        assertTrue(r is Readiness.Unavailable && "turned off" in r.reason)
        assertFalse(gate.offered(alarm))
        registry.setEnabled("alarm_set", true)
        assertEquals(Readiness.Ready, gate.prepare(alarm))
        // shell_run is off until the user turns it on.
        assertEquals(CapabilityStatus.OFF, registry.items.first().first { it.name == "shell_run" }.status)
    }
}
