package app.freeraven.ui.approvals

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.freeraven.core.ui.RavenIcons
import app.freeraven.core.ui.components.ApprovalCard
import app.freeraven.core.ui.components.ToolLooks
import app.freeraven.core.ui.theme.Raven
import app.freeraven.orchestrator.RunSupervisor
import app.freeraven.orchestrator.agent.ApprovalBroker
import app.freeraven.orchestrator.agent.ApprovalRequest
import app.freeraven.orchestrator.agent.ToolRisk
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ApprovalsViewModel @Inject constructor(
    private val broker: ApprovalBroker,
    private val supervisor: RunSupervisor,
) : ViewModel() {
    val pending = broker.pending
    val running = supervisor.anythingRunning.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    fun answer(id: String, ok: Boolean) = broker.answer(id, ok)
    fun emergencyStop() = viewModelScope.launch { supervisor.emergencyStop() }
}

/** Approval cards for every action waiting for the user. */
@Composable
fun ApprovalList(modifier: Modifier = Modifier, vm: ApprovalsViewModel = hiltViewModel()) {
    val pending by vm.pending.collectAsStateWithLifecycle()
    if (pending.isEmpty()) return
    Column(modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (p in pending) {
            val look = approvalLook(p.request)
            ApprovalCard(
                toolName = p.request.toolName,
                title = look.title,
                details = look.details,
                approveLabel = look.button,
                danger = look.danger,
                note = look.note,
                onApprove = { vm.answer(p.id, true) },
                onDeny = { vm.answer(p.id, false) },
            )
        }
    }
}

/** What an approval card says for a request: question, details, button, and why it asks. */
data class ApprovalLook(val title: String, val details: List<Pair<String, String>>, val button: String, val danger: Boolean, val note: String?)

fun approvalLook(r: ApprovalRequest): ApprovalLook {
    val name = ToolLooks.of(r.toolName).name
    val described = r.described
    val (title, button) = when (r.toolName) {
        "sms_send" -> "Send a text?" to "Send"
        "phone_call" -> "Make a call?" to "Call"
        "apps_manage" -> (described?.let { "$it?" } ?: "Change an app?") to when {
            described == null -> "Do it"
            described.startsWith("Force stop") -> "Force stop"
            described.startsWith("Re-enable") -> "Enable"
            else -> described.substringBefore(' ')
        }
        "calendar_create_event" -> "Add this event?" to "Add"
        "alarm_set" -> "Set this alarm?" to "Set"
        "timer_start" -> "Start this timer?" to "Start"
        "input_inject" -> "Tap or type on screen?" to "Allow"
        "shell_run" -> "Run this command?" to "Run"
        else -> (if (r.sharesWithCloud) "Share ${name.lowercase()} with the cloud model?" else "Allow $name?") to "Allow"
    }
    val danger = r.toolName == "apps_manage" && described?.let { it.startsWith("Uninstall") || it.startsWith("Disable") } == true ||
        r.toolName == "shell_run"
    val details = r.details.map { (k, v) -> label(k) to v } + (r.guardrail?.let { listOf("Guardrail" to "“$it”") } ?: emptyList())
    val note = when {
        r.guardrail != null -> "Your guardrail asks you to check this"
        r.sharesWithCloud -> "The result leaves your phone and goes to ${r.ctx.modelRef?.removePrefix("cloud:")}"
        r.risk == ToolRisk.SENSITIVE -> "$name always asks first"
        else -> "Asks first because of your setting in Privacy and security"
    }
    return ApprovalLook(title, details, button, danger, note)
}

/** "number" → "Number", "duration_ms" → "Duration ms". */
private fun label(key: String) = when (key) {
    "text" -> "Message"; "number" -> "To"; "app" -> "App"; "command" -> "Command"
    else -> key.replace('_', ' ').replaceFirstChar { it.uppercase() }
}

/** The red bar shown while anything runs. One tap stops everything. */
@Composable
fun EmergencyStopBar(vm: ApprovalsViewModel = hiltViewModel()) {
    val running by vm.running.collectAsStateWithLifecycle()
    if (!running) return
    val c = Raven.colors
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
            .clip(CircleShape).background(c.dangerDim)
            .clickable { vm.emergencyStop() }
            .heightIn(min = 44.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(RavenIcons.Stop, null, tint = c.danger, modifier = Modifier.size(16.dp))
        Text("Stop everything", color = c.danger, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.weight(1f))
        Text("Tasks running", color = c.danger, style = MaterialTheme.typography.bodySmall)
    }
}
