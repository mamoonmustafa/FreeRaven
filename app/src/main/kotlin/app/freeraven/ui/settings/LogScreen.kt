package app.freeraven.ui.settings

import app.freeraven.core.ui.components.RavenSwitch
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.freeraven.core.data.log.AppLog
import app.freeraven.core.ui.components.ButtonStyle
import app.freeraven.core.ui.components.ChipTone
import app.freeraven.core.ui.components.Hint
import app.freeraven.core.ui.components.RavenButton
import app.freeraven.core.ui.components.StatusChip
import app.freeraven.core.ui.theme.Raven
import app.freeraven.inference.llm.LlamaEngine
import app.freeraven.ui.main.ScreenHeader
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

@HiltViewModel
class LogViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val engine: LlamaEngine,
) : ViewModel() {
    val entries = AppLog.entries

    /** The full text to copy or share: device header, FreeRaven's log, optionally the engine's own log. */
    suspend fun export(onlyProblems: Boolean, withEngineLog: Boolean): String = withContext(Dispatchers.IO) {
        val pkg = runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull()
        val engineInfo = runCatching { engine.systemInfo() }.getOrDefault("not started")
        val list = AppLog.entries.value.let { all -> if (onlyProblems) all.filter { it.level >= AppLog.Level.WARN } else all }
        buildString {
            appendLine("FreeRaven log")
            appendLine("App ${pkg?.versionName} (${pkg?.longVersionCode}) · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
            appendLine("Engine: $engineInfo")
            appendLine("Exported ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())} · ${list.size} entries" +
                if (onlyProblems) " (problems only)" else "")
            appendLine()
            append(AppLog.render(list))
            if (withEngineLog) {
                val sys = engineLog()
                if (sys.isNotBlank()) {
                    appendLine()
                    appendLine()
                    appendLine("— Android system log (this run) —")
                    append(sys)
                }
            }
        }.let { if (it.length > MAX_CHARS) "[…older entries cut]\n" + it.takeLast(MAX_CHARS) else it }
    }

    /** llama.cpp and ggml write to Android's log; an app can read its own lines. */
    private fun engineLog(): String = runCatching {
        val p = ProcessBuilder("logcat", "-d", "-v", "time", "--pid=${android.os.Process.myPid()}", "-t", "1500")
            .redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor()
        out.lines().filter { l -> listOf("llama", "ggml", "FreeRavenLlm", "whisper", "onnx").any { it in l } }.takeLast(400).joinToString("\n")
    }.getOrDefault("")

    fun clear() = AppLog.clear()

    private companion object {
        /** Clipboard and share intents fail on very large text. */
        const val MAX_CHARS = 300_000
    }
}

/** Settings → Logs: every step and error, to copy or share when something does not work. */
@Composable
fun LogScreen(onBack: () -> Unit, vm: LogViewModel = hiltViewModel()) {
    val entries by vm.entries.collectAsStateWithLifecycle()
    var onlyProblems by remember { mutableStateOf(false) }
    var withEngine by remember { mutableStateOf(true) }
    var copied by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val shown = remember(entries, onlyProblems) {
        (if (onlyProblems) entries.filter { it.level >= AppLog.Level.WARN } else entries).asReversed()
    }
    val time = remember { SimpleDateFormat("MM-dd HH:mm:ss", Locale.US) }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Logs", subtitle = "Every step and error. Copy or share it to get help.", onBack = onBack, backLabel = "Settings")
        Column(Modifier.padding(horizontal = 16.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                StatusChip("All (${entries.size})", if (!onlyProblems) ChipTone.Ok else ChipTone.Neutral, onClick = { onlyProblems = false })
                StatusChip("Problems (${entries.count { it.level >= AppLog.Level.WARN }})",
                    if (onlyProblems) ChipTone.Warn else ChipTone.Neutral, onClick = { onlyProblems = true })
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Also add Android's system log (when available)", style = MaterialTheme.typography.bodySmall, color = Raven.colors.muted, modifier = Modifier.weight(1f))
                RavenSwitch(withEngine, { withEngine = it }, colors = SwitchDefaults.colors(checkedTrackColor = Raven.colors.accent))
            }
            Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RavenButton(if (copied) "Copied" else "Copy", {
                    scope.launch {
                        clipboard.setText(AnnotatedString(vm.export(onlyProblems, withEngine)))
                        copied = true
                    }
                }, compact = true)
                RavenButton("Share", {
                    scope.launch {
                        val text = vm.export(onlyProblems, withEngine)
                        val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(Intent.EXTRA_SUBJECT, "FreeRaven log").putExtra(Intent.EXTRA_TEXT, text)
                        context.startActivity(Intent.createChooser(send, "Share log"))
                    }
                }, style = ButtonStyle.Secondary, compact = true)
                RavenButton("Clear", { vm.clear(); copied = false }, style = ButtonStyle.Danger, compact = true)
            }
            Hint("Newest first. Engine messages appear as \u201cllama\u201d. The log records what happened, sizes and timings, not the text of your messages.")
        }
        if (shown.isEmpty()) {
            Hint(if (onlyProblems) "No problems recorded." else "Nothing recorded yet.", Modifier.padding(horizontal = 16.dp))
        }
        SelectionContainer {
            LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
                items(shown) { e ->
                    val color = when (e.level) {
                        AppLog.Level.ERROR -> Raven.colors.danger
                        AppLog.Level.WARN -> Raven.colors.warn
                        AppLog.Level.INFO -> Raven.colors.text
                        AppLog.Level.DEBUG -> Raven.colors.muted
                    }
                    Text("${time.format(Date(e.time))}  ${e.tag}  ${e.message}", color = color, fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp, lineHeight = 14.sp, modifier = Modifier.padding(vertical = 3.dp))
                }
            }
        }
    }
}
