package app.freeraven.ui.agents

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.freeraven.core.ui.RavenIcons
import app.freeraven.core.ui.components.ButtonStyle
import app.freeraven.core.ui.components.Hint
import app.freeraven.core.ui.components.ListRow
import app.freeraven.core.ui.components.RavenButton
import app.freeraven.core.ui.components.RavenCard
import app.freeraven.core.ui.components.RavenSheet
import app.freeraven.core.ui.components.RavenSwitch
import app.freeraven.core.ui.components.RowDivider
import app.freeraven.core.ui.components.SectionLabel
import app.freeraven.core.ui.components.rememberTick
import app.freeraven.core.ui.theme.Raven
import app.freeraven.core.ui.theme.TileColors
import app.freeraven.orchestrator.agent.AgentService
import app.freeraven.routines.Routine
import app.freeraven.routines.RoutineSchedule
import app.freeraven.routines.RoutineScheduler
import app.freeraven.routines.RoutineStore
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject

@HiltViewModel
class RoutinesViewModel @Inject constructor(
    private val store: RoutineStore,
    private val scheduler: RoutineScheduler,
    agents: AgentService,
) : ViewModel() {
    val routines = store.routines
    val agents = agents.allAgents.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun save(r: Routine) { store.save(r); scheduler.schedule(r) }
    fun delete(r: Routine) { scheduler.cancel(r.id); store.delete(r.id) }
    fun setEnabled(r: Routine, on: Boolean) = save(r.copy(enabled = on))
    fun runNow(r: Routine) { store.save(r); scheduler.runNow(r) }
}

/** Agents tab → Routines: agent jobs that run by themselves at set times. */
@Composable
fun RoutinesSection(onTask: (String) -> Unit, vm: RoutinesViewModel = hiltViewModel()) {
    val routines by vm.routines.collectAsStateWithLifecycle()
    var editing by remember { mutableStateOf<Routine?>(null) }
    val fmt = DateTimeFormatter.ofPattern("EEE HH:mm", Locale.ENGLISH)
    SectionLabel("Routines")
    RavenCard {
        routines.forEach { r ->
            ListRow(r.name, subtitle = RoutineSchedule.describe(r) + (r.lastRun?.let { " · last ran " + Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).format(fmt) } ?: "") +
                (if (r.chargingOnly) " · while charging" else ""),
                icon = RavenIcons.Alarm, iconColor = TileColors.Orange, onClick = { editing = r },
                onLongClick = { r.lastTaskId?.let(onTask) },
                trailing = { RavenSwitch(r.enabled, { on -> vm.setEnabled(r, on) }) })
            RowDivider()
        }
        if (routines.none { it.name == "Morning briefing" }) {
            ListRow("Add a morning briefing", subtitle = "Every day at 08:00: calendar, messages and what needs action",
                icon = RavenIcons.Sunrise, iconColor = TileColors.Purple, onClick = { editing = RoutineSchedule.morningBriefing() })
            RowDivider()
        }
        ListRow("New routine", icon = RavenIcons.Plus, iconColor = TileColors.Brand, titleColor = Raven.colors.accent,
            onClick = { editing = Routine(name = "", agentId = "assistant", prompt = "", hour = 9, minute = 0) })
    }
    Hint("A routine runs an agent at the time you set, even when FreeRaven is closed, and sends you the result as a notification. " +
        "Anything that needs your approval or the screen waits for you. Long-press a routine to open its last report.")
    editing?.let { r -> RoutineEditor(r, vm, isNew = routines.none { it.id == r.id }, onDone = { editing = null }) }
}

@Composable
private fun RoutineEditor(start: Routine, vm: RoutinesViewModel, isNew: Boolean, onDone: () -> Unit) {
    var r by remember { mutableStateOf(start) }
    val agents by vm.agents.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val c = Raven.colors
    val tick = rememberTick()
    RavenSheet(onDismiss = onDone, title = if (isNew) "New routine" else r.name.ifBlank { "Routine" }) {
        RavenCard {
            Field("Name", r.name, "Morning briefing") { r = r.copy(name = it.take(60)) }
            RowDivider(inset = 14.dp)
            Field("What to do", r.prompt, "Brief me on today's calendar and messages", singleLine = false) { r = r.copy(prompt = it) }
        }
        SectionLabel("Agent")
        RavenCard {
            agents.forEachIndexed { i, a ->
                if (i > 0) RowDivider()
                ListRow(a.name, subtitle = a.description, icon = RavenIcons.Agents, iconColor = TileColors.Brand, onClick = { r = r.copy(agentId = a.id) },
                    trailing = { if (r.agentId == a.id) androidx.compose.material3.Icon(RavenIcons.Check, null, tint = c.accent, modifier = Modifier.size(22.dp)) })
            }
        }
        SectionLabel("When")
        RavenCard {
            ListRow("Time", icon = RavenIcons.Clock, iconColor = TileColors.Orange, chevron = true,
                value = String.format(Locale.US, "%02d:%02d", r.hour, r.minute),
                onClick = {
                    android.app.TimePickerDialog(context, { _, h, m -> r = r.copy(hour = h, minute = m) }, r.hour, r.minute, true).show()
                })
            RowDivider()
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                listOf("M", "T", "W", "T", "F", "S", "S").forEachIndexed { i, label ->
                    val day = i + 1
                    val on = day in r.days
                    Box(Modifier.size(38.dp).clip(CircleShape).background(if (on) c.accent else c.surface2)
                        .then(if (on) Modifier else Modifier.border(1.dp, c.line, CircleShape))
                        .clickable { tick(); r = r.copy(days = if (on) r.days - day else r.days + day) }, contentAlignment = Alignment.Center) {
                        Text(label, color = if (on) c.onAccent else c.text, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
            RowDivider()
            ListRow("Only while charging", subtitle = "Waits for the charger, then runs", icon = RavenIcons.Battery, iconColor = TileColors.Green,
                trailing = { RavenSwitch(r.chargingOnly, { r = r.copy(chargingOnly = it) }) })
        }
        Text(RoutineSchedule.describe(r), style = MaterialTheme.typography.bodySmall, color = c.muted, modifier = Modifier.padding(start = 16.dp, top = 6.dp))
        val ok = r.name.isNotBlank() && r.prompt.isNotBlank() && r.days.isNotEmpty()
        RavenButton("Save", { vm.save(r); onDone() }, enabled = ok)
        RavenButton("Run now", { vm.runNow(r); onDone() }, style = ButtonStyle.Secondary, enabled = ok, icon = RavenIcons.Play)
        if (!isNew) RavenButton("Delete routine", { vm.delete(r); onDone() }, style = ButtonStyle.Danger)
    }
}

@Composable
private fun Field(label: String, value: String, placeholder: String, singleLine: Boolean = true, onChange: (String) -> Unit) {
    val c = Raven.colors
    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = c.muted)
        Box(Modifier.padding(top = 3.dp)) {
            if (value.isEmpty()) Text(placeholder, style = MaterialTheme.typography.bodyLarge, color = c.faint)
            BasicTextField(value, onChange, singleLine = singleLine, minLines = if (singleLine) 1 else 3, maxLines = if (singleLine) 1 else 8,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = c.text), cursorBrush = SolidColor(c.accent), modifier = Modifier.fillMaxWidth())
        }
    }
}

