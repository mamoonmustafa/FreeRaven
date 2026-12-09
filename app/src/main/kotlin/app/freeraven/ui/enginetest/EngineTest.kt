package app.freeraven.ui.enginetest

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.AndroidViewModel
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
import app.freeraven.inference.llm.LlamaConfig
import app.freeraven.inference.llm.LlamaEngine
import app.freeraven.ui.main.ScreenHeader
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

data class EngineTestState(
    val systemInfo: String = "",
    val files: List<File> = emptyList(),
    val copyProgress: Float? = null,
    val loading: Boolean = false,
    val loadedName: String? = null,
    val contextSize: Int = 0,
    val loadSeconds: Double = 0.0,
    val generating: Boolean = false,
    val reply: String = "",
    val stats: String = "",
    val error: String? = null,
)

/**
 * Developer screen that exercises the whole native path on the phone: load a
 * GGUF, stream a reply, stop it. Model downloads replace the file picker in Phase 1.
 */
@HiltViewModel
class EngineTestViewModel @Inject constructor(
    private val app: Application,
    private val engine: LlamaEngine,
) : AndroidViewModel(app) {
    private val _state = MutableStateFlow(EngineTestState())
    val state: StateFlow<EngineTestState> = _state
    private var genJob: Job? = null
    private val dir = File(app.filesDir, "models").apply { mkdirs() }

    init {
        refreshFiles()
        _state.update { it.copy(loadedName = engine.loadedPath?.let(::File)?.name) }
        viewModelScope.launch {
            val info = runCatching { engine.systemInfo() }.getOrElse { "Native library failed to load: ${it.message}" }
            _state.update { it.copy(systemInfo = info) }
        }
    }

    private fun refreshFiles() {
        _state.update { s -> s.copy(files = dir.listFiles { f -> f.extension.equals("gguf", true) }?.sortedBy { it.name }.orEmpty()) }
    }

    /** Copies a picked file into app storage (llama.cpp needs a real file path to mmap). */
    fun import(uri: Uri) = viewModelScope.launch {
        _state.update { it.copy(copyProgress = 0f, error = null) }
        try {
            withContext(Dispatchers.IO) {
                val resolver = app.contentResolver
                var name = "model.gguf"
                var size = -1L
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        name = c.getString(0) ?: name
                        size = c.getLong(1)
                    }
                }
                require(name.endsWith(".gguf", ignoreCase = true)) { "Not a .gguf file: $name" }
                val target = File(dir, name.replace(Regex("[^A-Za-z0-9._\\-]"), "_"))
                val tmp = File(dir, target.name + ".part")
                resolver.openInputStream(uri)!!.use { input ->
                    tmp.outputStream().use { out ->
                        val buf = ByteArray(1 shl 20)
                        var copied = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            copied += n
                            if (size > 0) _state.update { it.copy(copyProgress = copied.toFloat() / size) }
                        }
                    }
                }
                check(tmp.renameTo(target)) { "Could not save ${target.name}" }
            }
        } catch (e: Exception) {
            _state.update { it.copy(error = e.message) }
        } finally {
            _state.update { it.copy(copyProgress = null) }
            refreshFiles()
        }
    }

    fun delete(file: File) {
        if (engine.loadedPath == file.absolutePath) return
        file.delete()
        refreshFiles()
    }

    fun load(file: File) = viewModelScope.launch {
        _state.update { it.copy(loading = true, error = null, reply = "", stats = "") }
        val t0 = System.nanoTime()
        try {
            val ctx = engine.load(file.absolutePath, LlamaConfig())
            engine.setSystemPrompt("You are Raven, a helpful assistant on the user's phone. Be brief.")
            _state.update {
                it.copy(loadedName = file.name, contextSize = ctx, loadSeconds = (System.nanoTime() - t0) / 1e9)
            }
        } catch (e: Exception) {
            _state.update { it.copy(error = e.message, loadedName = null) }
        } finally {
            _state.update { it.copy(loading = false) }
        }
    }

    fun send(prompt: String) {
        if (genJob?.isActive == true || prompt.isBlank()) return
        genJob = viewModelScope.launch {
            _state.update { it.copy(generating = true, reply = "", stats = "", error = null) }
            var chunks = 0
            var firstAt = 0L
            val t0 = System.nanoTime()
            var stopped = false
            try {
                engine.generate(prompt.trim()).collect { text ->
                    if (chunks == 0) firstAt = System.nanoTime()
                    chunks++
                    _state.update { it.copy(reply = it.reply + text) }
                }
            } catch (e: CancellationException) {
                stopped = true
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(error = e.message) }
            } finally {
                val end = System.nanoTime()
                val ttft = if (firstAt > 0) (firstAt - t0) / 1e9 else 0.0
                val genSec = if (firstAt > 0) (end - firstAt) / 1e9 else 0.0
                val rate = if (genSec > 0 && chunks > 1) (chunks - 1) / genSec else 0.0
                _state.update {
                    it.copy(
                        generating = false,
                        stats = "%s · first text %.2f s · ≈ %.1f chunks/s (≈ tokens/s) · %d chunks"
                            .format(if (stopped) "Stopped" else "Done", ttft, rate, chunks),
                    )
                }
            }
        }
    }

    fun stop() {
        genJob?.cancel()
    }

    fun unload() = viewModelScope.launch {
        stop()
        engine.unload()
        _state.update { it.copy(loadedName = null, contextSize = 0) }
    }
}

@Composable
fun EngineTestScreen(onBack: () -> Unit, vm: EngineTestViewModel = hiltViewModel()) {
    val s by vm.state.collectAsStateWithLifecycle()
    var prompt by rememberSaveable { mutableStateOf("Tell me three facts about ravens.") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::import) }
    val scroll = rememberScrollState()
    LaunchedEffect(s.reply.length) { if (s.generating) scroll.scrollTo(scroll.maxValue) }

    Column(Modifier.fillMaxSize().imePadding()) {
        ScreenHeader("Engine test", subtitle = "llama.cpp v1.1.0 · developer", onBack = onBack, backLabel = "Settings")
        Column(Modifier.weight(1f).verticalScroll(scroll).padding(horizontal = 16.dp)) {
            SectionLabel("Native library")
            RavenCard {
                Text(s.systemInfo.ifBlank { "Loading…" }, style = MaterialTheme.typography.bodySmall,
                    color = Raven.colors.muted, modifier = Modifier.padding(12.dp))
            }

            SectionLabel("Model files")
            RavenCard {
                if (s.files.isEmpty()) {
                    ListRow("No GGUF files yet", subtitle = "Copy one to the phone (for example Qwen3-1.7B-Q4_K_M.gguf), then import it")
                }
                s.files.forEachIndexed { i, f ->
                    if (i > 0) RowDivider()
                    val loaded = s.loadedName == f.name
                    ListRow(
                        title = f.name,
                        subtitle = "%.2f GB".format(f.length() / 1e9),
                        onClick = if (!s.loading && !s.generating && !loaded) ({ vm.load(f) }) else null,
                        trailing = {
                            when {
                                loaded -> StatusChip("Loaded", ChipTone.Ok)
                                else -> StatusChip("Delete", ChipTone.Danger, onClick = { vm.delete(f) })
                            }
                        },
                    )
                }
            }
            s.copyProgress?.let {
                LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    color = Raven.colors.accent, trackColor = Raven.colors.surface3)
                Hint("Copying into app storage… %d%%".format((it * 100).toInt()))
            }
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RavenButton("Import GGUF", { picker.launch(arrayOf("*/*")) }, Modifier.weight(1f), ButtonStyle.Secondary,
                    enabled = s.copyProgress == null)
                if (s.loadedName != null) {
                    RavenButton("Unload", { vm.unload() }, Modifier.weight(1f), ButtonStyle.Danger, enabled = !s.loading)
                }
            }
            if (s.loading) Hint("Loading model…")
            if (s.loadedName != null && !s.loading) {
                Hint("Loaded in %.1f s · context %d tokens · tap a file to switch".format(s.loadSeconds, s.contextSize))
            }

            if (s.loadedName != null) {
                SectionLabel("Reply")
                RavenCard {
                    SelectionContainer {
                        Text(s.reply.ifEmpty { if (s.generating) "…" else "Send a prompt below." },
                            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(12.dp).heightIn(min = 48.dp))
                    }
                }
                if (s.stats.isNotEmpty()) Hint(s.stats)
            }
            s.error?.let { Hint("Error: $it") }
            SpeechTestCard()
        }

        if (s.loadedName != null) {
            Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = prompt, onValueChange = { prompt = it }, modifier = Modifier.weight(1f),
                    maxLines = 4, enabled = !s.generating,
                    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Raven.colors.accent, unfocusedBorderColor = Raven.colors.line),
                )
                if (s.generating) {
                    RavenButton("Stop", vm::stop, style = ButtonStyle.Danger, compact = true)
                } else {
                    RavenButton("Send", { vm.send(prompt) }, compact = true, enabled = !s.loading)
                }
            }
        }
    }
}
