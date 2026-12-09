package app.freeraven.assist

import android.Manifest
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import app.freeraven.MainActivity
import app.freeraven.core.data.SettingsRepository
import app.freeraven.core.data.log.AppLog
import app.freeraven.core.ui.RavenIcons
import app.freeraven.core.ui.components.Avatar
import app.freeraven.core.ui.components.ButtonStyle
import app.freeraven.core.ui.components.RavenButton
import app.freeraven.core.ui.theme.FreeRavenTheme
import app.freeraven.core.ui.theme.Raven
import app.freeraven.orchestrator.BotRepository
import app.freeraven.orchestrator.ChatService
import app.freeraven.ui.main.Routes
import app.freeraven.ui.voice.VoiceCallController
import app.freeraven.voice.VoiceInput
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** A screen the main app should open next (e.g. "Open in app" from the assistant panel). */
@Singleton
class OpenRouter @Inject constructor() {
    val pending = MutableStateFlow<String?>(null)
}

/** Whether FreeRaven is the phone's digital assistant (Settings → Default apps). */
fun isDefaultAssistant(context: Context): Boolean =
    runCatching { context.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_ASSISTANT) }.getOrDefault(false)

/**
 * The assistant panel (Phase 5, milestone 3): opened by holding the power button (or the assist
 * gesture) once FreeRaven is the default digital assistant. It floats over the current app and starts
 * a hands-free conversation with Raven; "Open in app" continues in the full chat.
 */
@AndroidEntryPoint
class AssistActivity : ComponentActivity() {
    @Inject lateinit var call: VoiceCallController
    @Inject lateinit var chat: ChatService
    @Inject lateinit var bots: BotRepository
    @Inject lateinit var settings: SettingsRepository
    @Inject lateinit var router: OpenRouter
    @Inject lateinit var voice: VoiceInput
    @Inject lateinit var conversations: app.freeraven.core.data.db.ConversationDao

    private val conversation = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLog.i("Assist", "Assistant panel opened")
        lifecycleScope.launch { conversation.value = assistantConversation() }
        setContent {
            val appearance by settings.appearance.collectAsState(initial = "system")
            FreeRavenTheme(appearance) {
                AssistPanel(
                    call = call, voice = voice, conversation = conversation,
                    onOpenApp = { conv ->
                        router.pending.value = Routes.chat(conv)
                        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                        finish()
                    },
                    onClose = { call.end(); finish() },
                )
            }
        }
    }

    /** Reuses the assistant's chat from the last 15 minutes, so follow-ups keep their context; otherwise a new chat with Raven. */
    private suspend fun assistantConversation(): String? {
        val prefs = getSharedPreferences("assistant", MODE_PRIVATE)
        val last = prefs.getString("conversation", null)
        val at = prefs.getLong("at", 0)
        val recent = last != null && System.currentTimeMillis() - at < 15 * 60_000 && conversations.get(last!!) != null
        val id = if (recent) last!! else {
            bots.ensureDefaults()
            val botId = bots.get(BotRepository.RAVEN_ID)?.id ?: bots.bots.first().firstOrNull()?.id ?: return null
            chat.newConversation(botId)
        }
        prefs.edit().putString("conversation", id).putLong("at", System.currentTimeMillis()).apply()
        return id
    }
}

@Composable
private fun AssistPanel(
    call: VoiceCallController,
    voice: VoiceInput,
    conversation: MutableStateFlow<String?>,
    onOpenApp: (String) -> Unit,
    onClose: () -> Unit,
) {
    val c = Raven.colors
    val s by call.state.collectAsState()
    val conv by conversation.collectAsState()
    val mic by voice.state.collectAsState()
    var needMic by remember { mutableStateOf(false) }
    var started by remember { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        needMic = !granted
        if (granted) conv?.let { call.start(it); started = true }
    }
    LaunchedEffect(conv) {
        val id = conv ?: return@LaunchedEffect
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            call.start(id); started = true
        } else askMic.launch(Manifest.permission.RECORD_AUDIO)
    }
    // The conversation ended (goodbye, silence or End): close the panel.
    LaunchedEffect(started, s.phase) { if (started && s.phase == VoiceCallController.Phase.Idle) onClose() }

    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f))
        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClose)) {
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
            .clip(RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp)).background(c.surface1)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
            .navigationBarsPadding().padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Avatar(s.botName.ifBlank { "R" }, s.botColor?.let { Color(it) } ?: c.accent, icon = RavenIcons.avatar(s.botIcon, s.botId ?: "raven"), size = 40.dp)
                Column(Modifier.weight(1f)) {
                    Text(s.botName.ifBlank { "Raven" }, style = MaterialTheme.typography.titleMedium)
                    Text(when {
                        needMic -> "FreeRaven needs the microphone"
                        s.phase == VoiceCallController.Phase.Listening -> "Listening…"
                        s.phase == VoiceCallController.Phase.Thinking -> "Thinking…"
                        s.phase == VoiceCallController.Phase.Speaking -> "Speaking · tap the orb to interrupt"
                        s.phase == VoiceCallController.Phase.Approval -> "Say yes or no"
                        else -> "Starting…"
                    }, style = MaterialTheme.typography.bodySmall, color = c.accent)
                }
                MiniOrb(s.phase, (mic as? VoiceInput.State.Listening)?.level ?: 0f) { call.tap() }
            }
            if (s.heard.isNotBlank()) Text("“${s.heard}”", style = MaterialTheme.typography.bodyMedium, color = c.muted,
                maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 12.dp))
            if (s.reply.isNotBlank()) Text(s.reply.takeLast(400), style = MaterialTheme.typography.bodyLarge, maxLines = 6,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
            s.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = c.warn, modifier = Modifier.padding(top = 6.dp)) }
            app.freeraven.ui.approvals.ApprovalList(Modifier.fillMaxWidth())
            Spacer(Modifier.height(12.dp))
            RavenButton("What's on my screen?", { call.askAboutScreen() }, Modifier.fillMaxWidth(), ButtonStyle.Secondary, icon = RavenIcons.Eye,
                enabled = started && s.phase != VoiceCallController.Phase.Approval)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RavenButton("Open in app", { conv?.let(onOpenApp) }, Modifier.weight(1f), ButtonStyle.Secondary, icon = RavenIcons.Chat)
                RavenButton("End", onClose, Modifier.weight(1f), ButtonStyle.Danger, icon = RavenIcons.Close)
            }
        }
    }
}

@Composable
private fun MiniOrb(phase: VoiceCallController.Phase, level: Float, onTap: () -> Unit) {
    val c = Raven.colors
    val pulse by rememberInfiniteTransition(label = "mini").animateFloat(1f, 1.12f, infiniteRepeatable(tween(600), RepeatMode.Reverse), label = "p")
    val scale = when (phase) {
        VoiceCallController.Phase.Listening -> 1f + level.coerceIn(0f, 1f) * 0.3f
        VoiceCallController.Phase.Speaking, VoiceCallController.Phase.Thinking -> pulse
        else -> 1f
    }
    Box(Modifier.size(52.dp).scale(scale).clip(CircleShape)
        .background(Brush.radialGradient(listOf(Color(0xFF8FF5E4), c.accent, Color(0xFF062B26)))).clickable(onClick = onTap))
}

/** Makes FreeRaven selectable as the phone's digital assistant. All the work happens in the session. */
class FreeRavenVoiceService : VoiceInteractionService()

class FreeRavenSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = FreeRavenSession(this)
}

/**
 * Holding the power button: open the assistant panel over the current app. Android also hands the session
 * a screenshot and the screen's text (when "Use screenshot" / "Use text from screen" are on), kept in
 * [ScreenContext] for "What's on my screen?". The session has no window of its own, so it can stay until they arrive.
 */
class FreeRavenSession(context: Context) : VoiceInteractionSession(context) {
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private var gotShot = false
    private var gotText = false

    override fun onCreate() { super.onCreate(); setUiEnabled(false) }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        ScreenContext.clear()
        gotShot = showFlags and SHOW_WITH_SCREENSHOT == 0
        gotText = showFlags and SHOW_WITH_ASSIST == 0
        runCatching { startAssistantActivity(Intent(context, AssistActivity::class.java)) }
            .onFailure {
                AppLog.w("Assist", "Could not open the assistant panel: ${it.message}")
                context.startActivity(Intent(context, AssistActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        handler.removeCallbacksAndMessages(null)
        if (gotShot && gotText) hide() else handler.postDelayed({ hide() }, 4_000)
    }

    override fun onHandleAssist(state: AssistState) {
        val structure = state.assistStructure
        val pkg = structure?.activityComponent?.packageName
        val app = pkg?.let { p -> runCatching { context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(p, 0)).toString() }.getOrDefault(p) }
        ScreenContext.put(text = ScreenContext.textOf(structure), app = app)
        gotText = true
        if (gotShot) hide()
    }

    override fun onHandleScreenshot(screenshot: android.graphics.Bitmap?) {
        // Android recycles its bitmap after this call: keep a copy. Null when the app hides its screen (banking, payments).
        screenshot?.let { ScreenContext.put(screenshot = it.copy(android.graphics.Bitmap.Config.ARGB_8888, false)) }
        gotShot = true
        if (gotText) hide()
    }

    override fun onHide() { handler.removeCallbacksAndMessages(null); super.onHide() }
}

/**
 * On-device speech recognition for other apps and the system (Android requires an assistant to
 * provide one). Uses the same Whisper model as FreeRaven's microphone button; nothing leaves the phone.
 */
@AndroidEntryPoint
class FreeRavenRecognitionService : RecognitionService() {
    @Inject lateinit var voice: VoiceInput
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    override fun onStartListening(recognizerIntent: Intent?, listener: Callback) {
        job?.cancel()
        job = scope.launch {
            val text = runCatching {
                listener.readyForSpeech(Bundle())
                voice.listenOnce(waitMs = 8_000)
            }.getOrElse { e ->
                AppLog.w("Assist", "Speech recognition failed: ${e.message}")
                runCatching { listener.error(SpeechRecognizer.ERROR_CLIENT) }
                return@launch
            }
            runCatching {
                if (text.isNullOrBlank()) listener.error(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
                else listener.results(Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(text)) })
            }
        }
    }

    override fun onStopListening(listener: Callback) { voice.finish() }

    override fun onCancel(listener: Callback) { job?.cancel(); voice.finish() }

    override fun onDestroy() { scope.cancel(); super.onDestroy() }
}
