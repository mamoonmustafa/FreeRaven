package app.freeraven.ui.settings

import app.freeraven.core.ui.components.RavenSwitch
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import javax.inject.Inject

@HiltViewModel
class ContextSettingsViewModel @Inject constructor(private val settings: SettingsRepository) : ViewModel() {
    val ctx = settings.contextTokens.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 8192)
    val summarise = settings.summarise.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)
    val maxTools = settings.maxTools.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 6)
    val unloadAfter = settings.unloadAfterMinutes.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)
    fun setUnloadAfter(v: Int) = viewModelScope.launch { settings.setUnloadAfterMinutes(v) }
    fun setCtx(v: Int) = viewModelScope.launch { settings.setContextTokens(v) }
    fun setSummarise(v: Boolean) = viewModelScope.launch { settings.setSummarise(v) }
    fun setMaxTools(v: Int) = viewModelScope.launch { settings.setMaxTools(v) }
}

/** Settings → Context and tools. */
@Composable
fun ContextSettingsScreen(onBack: () -> Unit, vm: ContextSettingsViewModel = hiltViewModel()) {
    val ctx by vm.ctx.collectAsStateWithLifecycle()
    val summarise by vm.summarise.collectAsStateWithLifecycle()
    val maxTools by vm.maxTools.collectAsStateWithLifecycle()
    val unloadAfter by vm.unloadAfter.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ScreenHeader("Context and tools", subtitle = "Keeps small on-device models reliable", onBack = onBack, backLabel = "Settings")
        Column(Modifier.padding(horizontal = 16.dp)) {
            SectionLabel("On-device context window")
            RavenCard {
                listOf(4096 to "4k: fastest, least memory", 8192 to "8k: recommended", 16384 to "16k: long chats, uses about 2.4 GB more memory, slower first reply")
                    .forEachIndexed { i, (v, label) ->
                        if (i > 0) RowDivider()
                        ListRow("${v / 1024}k tokens", subtitle = label, onClick = { vm.setCtx(v) },
                            trailing = { if (ctx == v) StatusChip("On", ChipTone.Ok) })
                    }
            }
            Hint("Changing it reloads the model on the next message. Cloud models use their own, much larger windows.")
            SectionLabel("Model memory")
            RavenCard {
                ListRow("When the app opens", subtitle = "Your default on-device model loads in the background")
                RowDivider()
                ListRow("When the app is closed", subtitle = "Backing out or swiping it away frees the model's memory (after a running task finishes)")
                RowDivider()
                ListRow("When minimized, free memory after", subtitle = "Off keeps the model ready; Android can still reclaim it if the phone runs low",
                    trailing = {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            for ((v, label) in listOf(0 to "Off", 10 to "10m", 30 to "30m", 60 to "1h")) {
                                StatusChip(label, if (unloadAfter == v) ChipTone.Ok else ChipTone.Neutral, onClick = { vm.setUnloadAfter(v) })
                            }
                        }
                    })
            }
            SectionLabel("Conversation")
            RavenCard {
                ListRow("Summarise older messages", subtitle = "When a chat outgrows the window, older turns are folded into a short summary",
                    trailing = { RavenSwitch(summarise, vm::setSummarise, colors = SwitchDefaults.colors(checkedTrackColor = Raven.colors.accent)) })
                RowDivider()
                ListRow("Recent messages kept in full", subtitle = "The newest 8 turns are always sent word for word")
            }
            SectionLabel("Tools")
            RavenCard {
                ListRow("Most tools per request", subtitle = "Only the tools that match the request are shown to the model",
                    trailing = {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            for (n in listOf(4, 6, 8)) StatusChip("$n", if (maxTools == n) ChipTone.Ok else ChipTone.Neutral, onClick = { vm.setMaxTools(n) })
                        }
                    })
            }
            Hint("Fewer tools per request means small models pick the right one more often.")
        }
    }
}
