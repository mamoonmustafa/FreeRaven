package app.freeraven.ui.main

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.freeraven.core.data.log.AppLog
import app.freeraven.core.ui.RavenIcons
import app.freeraven.core.ui.components.ButtonStyle
import app.freeraven.core.ui.components.IconAction
import app.freeraven.core.ui.components.ListRow
import app.freeraven.core.ui.components.RavenButton
import app.freeraven.core.ui.components.RavenSheet
import app.freeraven.core.ui.theme.Raven
import app.freeraven.core.ui.theme.TileColors
import app.freeraven.orchestrator.ModelLifecycle
import app.freeraven.orchestrator.RunSupervisor
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

@HiltViewModel
class ExitViewModel @Inject constructor(
    private val lifecycle: ModelLifecycle,
    private val supervisor: RunSupervisor,
    private val speaker: app.freeraven.voice.ReplySpeaker,
    private val voiceCall: app.freeraven.ui.voice.VoiceCallController,
) : ViewModel() {
    val running = supervisor.anythingRunning.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    /**
     * Red exit button: stop every reply, task, approval and voice call, free the model from RAM,
     * then close the app and end its process so all of its memory goes back to the phone.
     */
    suspend fun exit(activity: Activity) {
        AppLog.i("App", "Exit button: freeing memory and closing")
        runCatching { voiceCall.end() }
        runCatching { speaker.stop() }
        withTimeoutOrNull(5_000) { lifecycle.exitNow(supervisor) }
        activity.finishAndRemoveTask()
        delay(300) // let the window close before the process ends
        android.os.Process.killProcess(android.os.Process.myPid())
    }
}

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

/** The confirmation sheet; [content] draws the button that opens it. */
@Composable
private fun ExitConfirm(vm: ExitViewModel, content: @Composable (open: () -> Unit) -> Unit) {
    var asking by remember { mutableStateOf(false) }
    var closing by remember { mutableStateOf(false) }
    val running by vm.running.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    content { asking = true }
    if (asking) {
        RavenSheet(onDismiss = { if (!closing) asking = false }, title = "Exit FreeRaven?",
            body = (if (running) "A reply or task is running and will be stopped. " else "") +
                "The AI model is removed from memory and the app closes. It loads again next time you open FreeRaven.") {
            RavenButton(if (closing) "Freeing memory…" else "Exit and free memory", {
                if (!closing) {
                    closing = true
                    scope.launch { context.activity()?.let { vm.exit(it) } }
                }
            }, style = ButtonStyle.Danger, icon = RavenIcons.Power, enabled = !closing)
            RavenButton("Cancel", { asking = false }, style = ButtonStyle.Secondary, enabled = !closing)
        }
    }
}

/** Red power button for a screen's top bar. */
@Composable
fun ExitIconButton(vm: ExitViewModel = hiltViewModel()) {
    ExitConfirm(vm) { open -> IconAction(RavenIcons.Power, "Exit FreeRaven and free memory", open, tint = Raven.colors.danger) }
}

/** Red row for Settings. */
@Composable
fun ExitRow(vm: ExitViewModel = hiltViewModel()) {
    ExitConfirm(vm) { open ->
        ListRow("Exit FreeRaven", subtitle = "Stops everything, frees the model's memory and closes the app",
            icon = RavenIcons.Power, iconColor = TileColors.Red, titleColor = Raven.colors.danger, onClick = open)
    }
}

