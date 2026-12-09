package app.freeraven.ui.cloud

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.freeraven.core.ui.RavenIcons
import app.freeraven.core.ui.components.ButtonStyle
import app.freeraven.core.ui.components.ChipTone
import app.freeraven.core.ui.components.Hint
import app.freeraven.core.ui.components.ListRow
import app.freeraven.core.ui.components.RavenButton
import app.freeraven.core.ui.components.RavenCard
import app.freeraven.core.ui.components.RowDivider
import app.freeraven.core.ui.components.SectionLabel
import app.freeraven.core.ui.components.StatusChip
import app.freeraven.core.ui.theme.Raven
import app.freeraven.inference.cloud.CloudRepository
import app.freeraven.inference.cloud.ProviderKind
import app.freeraven.inference.cloud.ProviderState
import app.freeraven.inference.cloud.Providers
import app.freeraven.ui.main.ScreenHeader
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class CloudListViewModel @Inject constructor(repo: CloudRepository) : ViewModel() {
    val providers: StateFlow<List<ProviderState>> = repo.providers.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
}

@Composable
fun CloudProvidersScreen(onBack: () -> Unit, onOpen: (String) -> Unit, vm: CloudListViewModel = hiltViewModel()) {
    val list by vm.providers.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Cloud providers", subtitle = "${list.count { it.connected }} connected", onBack = onBack, backLabel = "Settings")
        LazyColumn(Modifier.padding(horizontal = 16.dp)) {
            item { Hint("Optional. Add your own key to use a cloud model for harder tasks. Keys are encrypted and stay on this phone.") }
            item {
                RavenCard {
                    list.forEachIndexed { i, p ->
                        if (i > 0) RowDivider()
                        ListRow(
                            p.preset.name,
                            subtitle = when {
                                p.connected && p.enabledModels.isNotEmpty() -> "${p.enabledModels.size} models: ${p.enabledModels.take(3).joinToString()}"
                                p.connected -> "Connected · pick models"
                                else -> p.preset.note ?: "Not connected"
                            },
                            onClick = { onOpen(p.preset.id) },
                            trailing = {
                                if (p.connected) StatusChip("Connected", ChipTone.Ok)
                                else Icon(RavenIcons.Right, null, tint = Raven.colors.muted)
                            },
                        )
                    }
                }
            }
        }
    }
}

data class ProviderUi(
    val state: ProviderState? = null,
    val fetched: List<String>? = null,
    val selected: Set<String> = emptySet(),
    val busy: Boolean = false,
    val message: String? = null,
    val error: Boolean = false,
)

@HiltViewModel
class ProviderViewModel @Inject constructor(
    saved: SavedStateHandle,
    private val repo: CloudRepository,
) : ViewModel() {
    val id: String = checkNotNull(saved["id"])
    val preset = Providers.byId(id)!!
    private val local = MutableStateFlow(ProviderUi())

    val ui: StateFlow<ProviderUi> = repo.providers.map { list -> list.first { it.preset.id == id } }
        .let { states ->
            kotlinx.coroutines.flow.combine(states, local) { st, l ->
                l.copy(state = st, selected = if (l.fetched == null) st.enabledModels.toSet() else l.selected)
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ProviderUi())

    /** Saves the key/URL, then fetches the model list, which also tests the key. */
    fun saveAndTest(key: String, url: String) = viewModelScope.launch {
        local.update { it.copy(busy = true, message = null, error = false) }
        if (id == "custom") {
            repo.setCustomBaseUrl(url)?.let { err ->
                local.update { it.copy(busy = false, message = err, error = true) }
                return@launch
            }
        }
        if (key.isNotBlank()) repo.saveKey(id, key)
        refresh()
    }

    fun refresh() = viewModelScope.launch {
        local.update { it.copy(busy = true, message = null, error = false) }
        try {
            val models = repo.fetchModels(id)
            val current = repo.providers.first().first { it.preset.id == id }.enabledModels.toSet()
            val preselect = current.ifEmpty {
                if (preset.kind == ProviderKind.ANTHROPIC && Providers.ANTHROPIC_DEFAULT_MODEL in models) setOf(Providers.ANTHROPIC_DEFAULT_MODEL) else emptySet()
            }
            // Saved right away: a working connection must leave at least the default model usable in chat.
            if (current.isEmpty() && preselect.isNotEmpty()) repo.setEnabledModels(id, preselect)
            local.update {
                it.copy(busy = false, fetched = models, selected = preselect,
                    message = when {
                        models.isEmpty() -> "Connected, but the provider listed no models. Type a model name below."
                        preselect.isEmpty() -> "Connected. ${models.size} models available. Tick the ones you want in chat."
                        else -> "Connected. ${models.size} models available; ${preselect.size} ready in chat."
                    })
            }
        } catch (e: Exception) {
            local.update { it.copy(busy = false, message = e.message ?: "Could not connect", error = true) }
        }
    }

    /** Every tick is saved at once, so the chat model picker always matches what is shown. */
    fun toggle(model: String) {
        local.update { l ->
            val saved = ui.value.state?.enabledModels.orEmpty()
            val base = if (l.fetched == null) saved.toSet() else l.selected
            // Keep the rows on screen: before a fetch, the list shown is the saved one.
            l.copy(fetched = l.fetched ?: saved, selected = if (model in base) base - model else base + model)
        }
        persist()
    }

    fun addManual(model: String) {
        val m = model.trim()
        if (m.isEmpty()) return
        local.update { l ->
            val saved = ui.value.state?.enabledModels.orEmpty()
            val base = if (l.fetched == null) saved.toSet() else l.selected
            l.copy(fetched = ((l.fetched ?: saved) + m).distinct(), selected = base + m)
        }
        persist()
    }

    private fun persist() { val chosen = local.value.selected; viewModelScope.launch { repo.setEnabledModels(id, chosen) } }

    fun disconnect() = viewModelScope.launch {
        repo.disconnect(id)
        local.value = ProviderUi(message = "Disconnected. The key was deleted from this phone.")
    }
}

@Composable
fun ProviderScreen(onBack: () -> Unit, vm: ProviderViewModel = hiltViewModel()) {
    val ui by vm.ui.collectAsStateWithLifecycle()
    val st = ui.state
    var key by rememberSaveable { mutableStateOf("") }
    var url by rememberSaveable { mutableStateOf("") }
    var manual by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(st?.baseUrl) { if (url.isEmpty() && vm.id == "custom") url = st?.baseUrl.orEmpty() }
    val fieldColors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Raven.colors.accent, unfocusedBorderColor = Raven.colors.line)

    Column(Modifier.fillMaxSize().imePadding()) {
        ScreenHeader(vm.preset.name, subtitle = if (st?.connected == true) "Connected" else "Not connected", onBack = onBack, backLabel = "Cloud")
        LazyColumn(Modifier.padding(horizontal = 16.dp)) {
            item {
                vm.preset.note?.let { Hint(it) }
                if (vm.id == "custom") {
                    OutlinedTextField(url, { url = it }, Modifier.fillMaxWidth(), label = { Text("Endpoint URL") },
                        placeholder = { Text("http://192.168.1.20:11434/v1") }, singleLine = true, colors = fieldColors,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                    Hint("Plain http:// works only for addresses on your own network.")
                }
                OutlinedTextField(key, { key = it }, Modifier.fillMaxWidth().padding(top = 8.dp),
                    label = { Text(if (vm.preset.keyRequired) "API key" else "API key (optional)") },
                    placeholder = { Text(if (vm.repoHasKey()) "Saved. Paste a new key to replace it." else "Paste your key") },
                    singleLine = true, visualTransformation = PasswordVisualTransformation(), colors = fieldColors)
                RavenButton(if (ui.busy) "Connecting…" else "Save and test", { vm.saveAndTest(key, url); key = "" },
                    Modifier.padding(top = 10.dp), enabled = !ui.busy && (key.isNotBlank() || vm.id == "custom" || st?.connected == true))
                ui.message?.let { Text(it, color = if (ui.error) Raven.colors.danger else Raven.colors.muted, modifier = Modifier.padding(vertical = 8.dp)) }
                if (st?.connected == true && ui.fetched == null) {
                    RavenButton("Load model list", { vm.refresh() }, Modifier.padding(top = 4.dp), ButtonStyle.Secondary, enabled = !ui.busy)
                }
            }
            val shown = (ui.fetched ?: st?.enabledModels.orEmpty()).distinct()
            if (shown.isNotEmpty()) {
                item { SectionLabel("Models to show in pickers") }
                items(shown) { m ->
                    RavenCard(Modifier.padding(bottom = 4.dp)) {
                        ListRow(m, onClick = { vm.toggle(m) }, trailing = {
                            Checkbox(m in ui.selected, { vm.toggle(m) }, colors = CheckboxDefaults.colors(checkedColor = Raven.colors.accent))
                        })
                    }
                }
            }
            if (st?.connected == true) item {
                OutlinedTextField(manual, { manual = it }, Modifier.fillMaxWidth().padding(top = 8.dp),
                    label = { Text("Add a model by name") }, singleLine = true, colors = fieldColors)
                RavenButton("Add", { vm.addManual(manual); manual = "" }, Modifier.padding(top = 6.dp), ButtonStyle.Secondary, enabled = manual.isNotBlank())
                Hint("Ticked models are saved at once and appear in the chat model picker.")
                RavenButton("Disconnect and delete key", vm::disconnect, Modifier.padding(top = 8.dp, bottom = 24.dp), ButtonStyle.Danger)
            }
        }
    }
}

private fun ProviderViewModel.repoHasKey(): Boolean = ui.value.state?.connected == true
