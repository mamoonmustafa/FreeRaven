package app.freeraven.ui.enginetest

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.freeraven.core.data.log.AppLog
import app.freeraven.core.ui.components.ButtonStyle
import app.freeraven.core.ui.components.Hint
import app.freeraven.core.ui.components.RavenButton
import app.freeraven.core.ui.components.RavenCard
import app.freeraven.core.ui.components.SectionLabel
import app.freeraven.inference.speech.AndroidAudioCapture
import app.freeraven.inference.speech.AndroidTts
import app.freeraven.inference.speech.SileroVad
import app.freeraven.inference.speech.WhisperSpeechToText
import app.freeraven.voice.VoiceInput
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import javax.inject.Inject

/** Engine test → Speech: checks microphone, voice detection, whisper and the voice, without the chat. */
@HiltViewModel
class SpeechTestViewModel @Inject constructor(
    private val voice: VoiceInput,
    private val stt: WhisperSpeechToText,
    private val vad: SileroVad,
    private val capture: AndroidAudioCapture,
    private val tts: AndroidTts,
) : ViewModel() {
    val busy = MutableStateFlow<String?>(null)
    val result = MutableStateFlow("")

    fun info() = run("Reading…") {
        val model = voice.whisperModel()
        val sys = runCatching { stt.systemInfo() }.getOrElse { "speech engine did not load: ${it.message}" }
        val voices = runCatching { tts.voices() }.getOrElse { emptyList() }
        "Speech model: ${model?.name ?: "none installed"}\nEngine: $sys\nOffline voices: ${voices.size}" +
            voices.take(5).joinToString("") { "\n  • ${it.name} (${it.locale})" }
    }

    /** Records 5 s, then shows voice-detection levels and the transcript with timings. */
    fun record() = run("Loading models…") {
        val tLoad = System.currentTimeMillis()
        voice.ensureModels()
        val loadMs = System.currentTimeMillis() - tLoad
        busy.value = "Recording 5 seconds: say something…"
        vad.reset()
        val frames = withContext(Dispatchers.Default) { capture.frames().take(5 * 16_000 / 512).toList() }
        val probs = frames.map { vad.speechProbability(it) }
        val pcm = FloatArray(frames.sumOf { it.size }).also { out -> var o = 0; frames.forEach { f -> f.copyInto(out, o); o += f.size } }
        busy.value = "Transcribing…"
        val t0 = System.currentTimeMillis()
        val text = stt.transcribe(pcm).text
        val sttMs = System.currentTimeMillis() - t0
        val voiced = probs.count { it >= 0.5f }
        AppLog.i("SpeechTest", "Recorded ${pcm.size / 16} ms, speech in $voiced/${probs.size} frames, transcribed in $sttMs ms")
        "Models ready in $loadMs ms\nVoice detection: speech in $voiced of ${probs.size} frames (peak %.2f)\nTranscribed 5 s in $sttMs ms:\n“${text.trim()}”"
            .format(Locale.US, probs.maxOrNull() ?: 0f)
    }

    fun speak() = run("Speaking…") {
        val t0 = System.currentTimeMillis()
        tts.speak("Hello, I am Raven. If you can hear me, reading replies aloud works.")
        "Spoke the test sentence in ${System.currentTimeMillis() - t0} ms."
    }

    private fun run(label: String, block: suspend () -> String) = viewModelScope.launch {
        busy.value = label
        result.value = try {
            block()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            AppLog.e("SpeechTest", "Speech test failed: ${AppLog.reason(e)}", e)
            "Failed: ${AppLog.reason(e)}"
        } finally {
            busy.value = null
        }
    }
}

@Composable
fun SpeechTestCard(vm: SpeechTestViewModel = hiltViewModel()) {
    val busy by vm.busy.collectAsStateWithLifecycle()
    val result by vm.result.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) vm.record() }
    SectionLabel("Speech")
    RavenCard {
        Column(Modifier.padding(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RavenButton("Info", vm::info, style = ButtonStyle.Secondary, compact = true, enabled = busy == null)
                RavenButton("Record 5 s", {
                    if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) vm.record()
                    else mic.launch(Manifest.permission.RECORD_AUDIO)
                }, compact = true, enabled = busy == null)
                RavenButton("Speak", vm::speak, style = ButtonStyle.Secondary, compact = true, enabled = busy == null)
            }
            busy?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp)) }
            if (result.isNotBlank()) SelectionContainer {
                Text(result, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
            }
        }
    }
    Hint("Checks the microphone, voice detection, Whisper and the phone's offline voice, separately from chat.")
}
