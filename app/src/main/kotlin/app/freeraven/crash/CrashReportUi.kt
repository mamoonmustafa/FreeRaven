package app.freeraven.crash

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.freeraven.core.ui.components.ButtonStyle
import app.freeraven.core.ui.components.Hint
import app.freeraven.core.ui.components.ListRow
import app.freeraven.core.ui.components.RavenButton
import app.freeraven.core.ui.components.RavenCard
import app.freeraven.core.ui.theme.Raven
import app.freeraven.ui.main.ScreenHeader

/** Shown at the top of Chats after the app closed unexpectedly. */
@Composable
fun CrashReportCard(vm: CrashReportViewModel = hiltViewModel()) {
    val report by vm.reports.report.collectAsStateWithLifecycle()
    val text = report ?: return
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    RavenCard(Modifier.padding(bottom = 8.dp)) {
        ListRow("FreeRaven closed unexpectedly last time (details also in Settings → Logs)",
            subtitle = text.lineSequence().firstOrNull { it.startsWith("Why:") }?.removePrefix("Why: ")
                ?: "Details were saved. Copy them and send them to get it fixed.")
        Row(Modifier.padding(start = 13.dp, bottom = 10.dp)) {
            RavenButton(if (copied) "Copied" else "Copy details", {
                clipboard.setText(AnnotatedString(text)); copied = true
            }, Modifier.padding(end = 8.dp), compact = true)
            RavenButton("Dismiss", { vm.reports.dismiss() }, style = ButtonStyle.Secondary, compact = true)
        }
    }
}

/** Settings → Developer → Last crash report. */
@Composable
fun CrashReportScreen(onBack: () -> Unit, vm: CrashReportViewModel = hiltViewModel()) {
    val text = remember { vm.reports.lastReport() }
    val clipboard = LocalClipboardManager.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ScreenHeader("Last crash report", subtitle = "Copy it and send it to get the crash fixed", onBack = onBack, backLabel = "Settings")
        Column(Modifier.padding(horizontal = 16.dp)) {
            if (text == null) {
                Hint("No crash recorded. If FreeRaven closes unexpectedly, the details appear here and on the Chats screen.")
            } else {
                RavenButton("Copy report", { clipboard.setText(AnnotatedString(text)) }, Modifier.padding(bottom = 8.dp))
                RavenCard {
                    SelectionContainer {
                        Text(text, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace,
                            color = Raven.colors.text, modifier = Modifier.padding(12.dp))
                    }
                }
            }
        }
    }
}
