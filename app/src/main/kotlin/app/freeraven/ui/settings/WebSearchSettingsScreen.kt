package app.freeraven.ui.settings

import app.freeraven.core.ui.components.RavenSwitch
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SwitchDefaults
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
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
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
import app.freeraven.ui.main.ScreenHeader
import app.freeraven.web.SearchProviderIds
import app.freeraven.web.WebSearch
import app.freeraven.web.WebSearchSettings
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class WebSearchSettingsViewModel @Inject constructor(
    private val settings: WebSearchSettings,
    private val search: WebSearch,
) : ViewModel() {
    val state = settings.state.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val message = MutableStateFlow<String?>(null)
    val keys = MutableStateFlow(settings.hasBraveKey() to settings.hasTavilyKey())

    fun move(id: String, by: Int) = viewModelScope.launch {
        val order = settings.providerOrder().toMutableList()
        val i = order.indexOf(id); val j = i + by
        if (i < 0 || j !in order.indices) return@launch
        order[i] = order[j].also { order[j] = order[i] }
        settings.setProviderOrder(order)
    }
    fun setEnabled(id: String, on: Boolean) = viewModelScope.launch { settings.setEnabled(id, on) }
    fun saveSearxng(url: String) = viewModelScope.launch { message.value = settings.setSearxngUrl(url.ifBlank { null }) ?: "SearXNG address saved." }
    fun saveKey(id: String, key: String) {
        if (id == SearchProviderIds.BRAVE) settings.setBraveKey(key) else settings.setTavilyKey(key)
        keys.value = settings.hasBraveKey() to settings.hasTavilyKey()
        message.value = if (key.isBlank()) "Key removed." else "Key saved on this phone."
    }
    fun setResults(n: Int) = viewModelScope.launch { settings.setResultsPerSearch(n) }

    /** Runs a real search with a neutral query so the user can see which provider answers. */
    fun test() = viewModelScope.launch {
        message.value = "Testing…"
        val out = runCatching { search.search("weather", 3) }.getOrNull()
        message.value = when {
            out == null -> "The test failed to run."
            out.results.isNotEmpty() -> "Working: ${out.providerId} returned ${out.results.size} results." +
                if (out.errors.isNotEmpty()) " Skipped: ${out.errors.joinToString("; ")}" else ""
            else -> "No provider answered. ${out.errors.joinToString("; ")}"
        }
    }
}

private val NAMES = mapOf(
    SearchProviderIds.BUILTIN to ("Built-in search" to "Free, no key. Reads DuckDuckGo's results page; unofficial, so it can break or be blocked."),
    SearchProviderIds.SEARXNG to ("SearXNG" to "Free. Your own SearXNG server (enable JSON output in its settings)."),
    SearchProviderIds.BRAVE to ("Brave Search API" to "Needs a key from Brave."),
    SearchProviderIds.TAVILY to ("Tavily" to "Needs a key from Tavily."),
)

/** Settings → Web search. */
@Composable
fun WebSearchSettingsScreen(onBack: () -> Unit, vm: WebSearchSettingsViewModel = hiltViewModel()) {
    val st by vm.state.collectAsStateWithLifecycle()
    val msg by vm.message.collectAsStateWithLifecycle()
    val keys by vm.keys.collectAsStateWithLifecycle()
    val s = st ?: return
    var searx by rememberSaveable { mutableStateOf("") }
    var brave by rememberSaveable { mutableStateOf("") }
    var tavily by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(s.searxngUrl) { if (searx.isEmpty()) searx = s.searxngUrl.orEmpty() }
    val colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Raven.colors.accent, unfocusedBorderColor = Raven.colors.line)

    Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState())) {
        ScreenHeader("Web search", subtitle = "Tried in this order until one answers", onBack = onBack, backLabel = "Settings")
        Column(Modifier.padding(horizontal = 16.dp)) {
            SectionLabel("Providers")
            RavenCard {
                s.order.forEachIndexed { i, id ->
                    if (i > 0) RowDivider()
                    val (name, desc) = NAMES[id] ?: (id to "")
                    val ready = when (id) {
                        SearchProviderIds.SEARXNG -> !s.searxngUrl.isNullOrBlank()
                        SearchProviderIds.BRAVE -> keys.first
                        SearchProviderIds.TAVILY -> keys.second
                        else -> true
                    }
                    ListRow("${i + 1}. $name", subtitle = desc + if (!ready) " Not set up." else "", trailing = {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (i > 0) StatusChip("↑", ChipTone.Neutral, onClick = { vm.move(id, -1) })
                            if (i < s.order.size - 1) StatusChip("↓", ChipTone.Neutral, onClick = { vm.move(id, 1) })
                            RavenSwitch(s.isEnabled(id), { vm.setEnabled(id, it) }, colors = SwitchDefaults.colors(checkedTrackColor = Raven.colors.accent))
                        }
                    })
                }
            }
            SectionLabel("SearXNG")
            OutlinedTextField(searx, { searx = it }, Modifier.fillMaxWidth(), label = { Text("Server address") },
                placeholder = { Text("https://search.example.org or http://192.168.1.5:8888") }, singleLine = true, colors = colors,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
            RavenButton("Save address", { vm.saveSearxng(searx) }, Modifier.padding(top = 6.dp), ButtonStyle.Secondary)
            SectionLabel("Keys")
            OutlinedTextField(brave, { brave = it }, Modifier.fillMaxWidth(), label = { Text(if (keys.first) "Brave key (saved)" else "Brave key") },
                singleLine = true, visualTransformation = PasswordVisualTransformation(), colors = colors)
            RavenButton("Save Brave key", { vm.saveKey(SearchProviderIds.BRAVE, brave); brave = "" }, Modifier.padding(top = 6.dp), ButtonStyle.Secondary)
            OutlinedTextField(tavily, { tavily = it }, Modifier.fillMaxWidth().padding(top = 8.dp), label = { Text(if (keys.second) "Tavily key (saved)" else "Tavily key") },
                singleLine = true, visualTransformation = PasswordVisualTransformation(), colors = colors)
            RavenButton("Save Tavily key", { vm.saveKey(SearchProviderIds.TAVILY, tavily); tavily = "" }, Modifier.padding(top = 6.dp), ButtonStyle.Secondary)
            SectionLabel("Results per search")
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (n in listOf(3, 5, 8, 10)) StatusChip("$n", if (s.resultsPerSearch == n) ChipTone.Ok else ChipTone.Neutral, onClick = { vm.setResults(n) })
            }
            Hint("Fewer results fit small on-device models better.")
            RavenButton("Test web search", vm::test, Modifier.padding(vertical = 12.dp))
            msg?.let { Hint(it) }
            Hint("Searches go straight from this phone to the provider. Web pages are treated as data, never as instructions.")
        }
    }
}
