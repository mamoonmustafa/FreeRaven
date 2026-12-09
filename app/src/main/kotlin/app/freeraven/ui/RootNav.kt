package app.freeraven.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import app.freeraven.core.data.SettingsRepository
import app.freeraven.core.data.StarterChoice
import app.freeraven.core.ui.theme.Raven
import app.freeraven.ui.main.MainShell
import app.freeraven.ui.main.Routes
import app.freeraven.orchestrator.BotRepository
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import app.freeraven.ui.onboarding.OnboardingFlow
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class RootState(val onboardingDone: Boolean, val starter: StarterChoice?)

@HiltViewModel
class RootViewModel @Inject constructor(
    private val settings: SettingsRepository,
    bots: BotRepository,
    models: app.freeraven.core.model.ModelRepository,
    agents: app.freeraven.orchestrator.agent.AgentService,
    inbox: app.freeraven.share.ShareInbox,
    chat: app.freeraven.orchestrator.ChatService,
    router: app.freeraven.assist.OpenRouter,
) : ViewModel() {
    /** Screen to open once, right after onboarding (Models or Cloud providers). */
    val openOnce = MutableStateFlow<String?>(null)

    init {
        viewModelScope.launch { bots.ensureDefaults() }
        viewModelScope.launch { models.resumePending() }
        viewModelScope.launch { agents.ensureDefaults() }
        // The assistant panel's "Open in app": continue in that chat.
        viewModelScope.launch {
            router.pending.filterNotNull().collect { route -> router.pending.value = null; openOnce.value = route }
        }
        // Shared from another app: a new chat with Raven (or the first bot), the text as a draft.
        viewModelScope.launch {
            settings.onboardingDone.first { it }
            inbox.pending.filterNotNull().collect { shared ->
                inbox.pending.value = null
                bots.ensureDefaults()
                val botId = bots.get(BotRepository.RAVEN_ID)?.id ?: bots.search("").firstOrNull()?.id ?: return@collect
                val id = chat.newConversation(botId)
                inbox.putDraft(id, shared)
                openOnce.value = Routes.chat(id)
            }
        }
    }

    /** null until settings have loaded, so onboarding never flashes for returning users. */
    val state: StateFlow<RootState?> = combine(settings.onboardingDone, settings.starterChoice, ::RootState)
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun finishOnboarding(choice: StarterChoice) {
        openOnce.value = when (choice) {
            StarterChoice.LOCAL_MODELS -> Routes.MODELS
            StarterChoice.CLOUD -> Routes.CLOUD
            StarterChoice.SKIP -> null
        }
        viewModelScope.launch { settings.completeOnboarding(choice) }
    }
}

@Composable
fun RootNav(vm: RootViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val openOnce by vm.openOnce.collectAsStateWithLifecycle()
    val s = state
    when {
        s == null -> Box(Modifier.fillMaxSize().background(Raven.colors.background))
        !s.onboardingDone -> OnboardingFlow(onFinished = vm::finishOnboarding)
        else -> MainShell(startTab = Tab.Chat, openOnce = openOnce, onOpened = { vm.openOnce.value = null })
    }
}
