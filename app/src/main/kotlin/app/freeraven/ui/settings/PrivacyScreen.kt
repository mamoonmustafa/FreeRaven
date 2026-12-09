package app.freeraven.ui.settings

import app.freeraven.core.ui.components.RavenSwitch
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.freeraven.core.data.SettingsRepository
import app.freeraven.core.data.db.AuditDao
import app.freeraven.core.data.db.AuditEntryEntity
import app.freeraven.core.data.db.AuditResult
import app.freeraven.core.ui.components.ChipTone
import app.freeraven.core.ui.components.Hint
import app.freeraven.core.ui.components.ListRow
import app.freeraven.core.ui.components.RavenCard
import app.freeraven.core.ui.components.RowDivider
import app.freeraven.core.ui.components.SectionLabel
import app.freeraven.core.ui.components.StatusChip
import app.freeraven.core.ui.theme.Raven
import app.freeraven.ui.main.ScreenHeader
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import javax.inject.Inject

@HiltViewModel
class PrivacyViewModel @Inject constructor(private val settings: SettingsRepository, audit: AuditDao) : ViewModel() {
    val askReversible = settings.askReversible.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)
    val log = audit.observeRecent(200).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    fun setAskReversible(v: Boolean) = viewModelScope.launch { settings.setAskReversible(v) }
}

/** Settings → Privacy and security: approvals and the audit log. */
@Composable
fun PrivacyScreen(onBack: () -> Unit, vm: PrivacyViewModel = hiltViewModel()) {
    val askReversible by vm.askReversible.collectAsStateWithLifecycle()
    val log by vm.log.collectAsStateWithLifecycle()
    LazyColumn(Modifier.fillMaxSize()) {
        item { ScreenHeader("Privacy and security", subtitle = "Approvals and everything bots and agents did", onBack = onBack, backLabel = "Settings") }
        item {
            Column(Modifier.padding(horizontal = 16.dp)) {
                SectionLabel("Approvals")
                RavenCard {
                    ListRow("Sensitive actions", subtitle = "Calls, messages, installing or removing apps: always ask first",
                        trailing = { StatusChip("Always", ChipTone.Ok) })
                    RowDivider()
                    ListRow("Reversible actions", subtitle = "Alarms, timers, opening apps or settings: ask first",
                        trailing = { RavenSwitch(askReversible, vm::setAskReversible, colors = SwitchDefaults.colors(checkedTrackColor = Raven.colors.accent)) })
                }
                Hint("Your guardrails are checked before every action, and the emergency stop is always one tap away.")
                SectionLabel("Audit log")
                if (log.isEmpty()) Hint("Nothing yet. Every tool call, approval and block is listed here.")
            }
        }
        items(log, key = { it.id }) { entry ->
            Column(Modifier.padding(horizontal = 16.dp)) { AuditRow(entry) }
        }
    }
}

@Composable
private fun AuditRow(e: AuditEntryEntity) {
    val time = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(e.timestamp))
    val who = e.actorType.name.lowercase().replaceFirstChar { it.uppercase() }
    ListRow(e.action, subtitle = listOfNotNull("$time · $who", e.argumentsJson?.takeIf { it.isNotBlank() }, e.detail).joinToString("\n"),
        trailing = {
            when (e.result) {
                AuditResult.OK -> StatusChip("Done", ChipTone.Ok)
                AuditResult.DENIED -> StatusChip("Stopped", ChipTone.Warn)
                AuditResult.FAILED -> StatusChip("Failed", ChipTone.Danger)
                AuditResult.STOPPED -> StatusChip("Stopped", ChipTone.Neutral)
            }
        })
    RowDivider()
}
