package app.freeraven.ui.onboarding

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import app.freeraven.core.data.StarterChoice
import app.freeraven.core.ui.RavenIcons
import app.freeraven.core.ui.components.ChipTone
import app.freeraven.core.ui.components.Hint
import app.freeraven.core.ui.components.ListRow
import app.freeraven.core.ui.components.RavenButton
import app.freeraven.core.ui.components.RavenCard
import app.freeraven.core.ui.components.RowDivider
import app.freeraven.core.ui.components.SectionLabel
import app.freeraven.core.ui.components.StatusChip
import app.freeraven.core.ui.theme.Raven
import app.freeraven.device.DeviceInfo
import app.freeraven.device.SuggestedPack
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.activity.compose.BackHandler

private enum class Step { Welcome, Device, Permissions, Starter }

/** Welcome → device check → notification + mic permission → starter choice. */
@Composable
fun OnboardingFlow(onFinished: (StarterChoice) -> Unit) {
    var step by rememberSaveable { mutableIntStateOf(0) }
    val current = Step.entries[step]
    BackHandler(enabled = step > 0) { step-- }
    val next: () -> Unit = { step++ }
    Column(
        Modifier
            .fillMaxSize()
            .background(Raven.colors.background)
            .safeDrawingPadding()
            .padding(horizontal = 24.dp, vertical = 22.dp),
    ) {
        if (current != Step.Welcome) {
            ProgressDots(step)
            Spacer(Modifier.height(16.dp))
        }
        when (current) {
            Step.Welcome -> Welcome(next)
            Step.Device -> DeviceCheck(next)
            Step.Permissions -> Permissions(next)
            Step.Starter -> Starter(onFinished)
        }
    }
}

@Composable
private fun ProgressDots(step: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (i in 1..3) {
            Box(
                Modifier
                    .weight(1f)
                    .height(4.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(if (i <= step) Raven.colors.accent else Raven.colors.surface3),
            )
        }
    }
}

@Composable
private fun Title(text: String, body: String) {
    Text(text, style = MaterialTheme.typography.headlineMedium)
    Spacer(Modifier.height(8.dp))
    Text(body, style = MaterialTheme.typography.bodyMedium, color = Raven.colors.muted)
    Spacer(Modifier.height(14.dp))
}

@Composable
private fun ColumnScope.Footer(content: @Composable () -> Unit) {
    Spacer(Modifier.weight(1f).height(14.dp))
    content()
}

@Composable
private fun ColumnScope.Welcome(onNext: () -> Unit) {
    Spacer(Modifier.height(34.dp))
    Box(
        Modifier
            .size(74.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(Raven.colors.accentDim)
            .border(1.dp, Raven.colors.accentDim, RoundedCornerShape(24.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(RavenIcons.Raven, contentDescription = null, tint = Raven.colors.accent, modifier = Modifier.size(40.dp))
    }
    Spacer(Modifier.height(14.dp))
    Title(
        "Your phone,\nrun by your own AI.",
        "FreeRaven gives you bots to talk to and agents that do the work, on this device. " +
            "Nothing is downloaded until you choose it.",
    )
    Footer { RavenButton("Get started", onNext) }
}

@Composable
private fun ColumnScope.DeviceCheck(onNext: () -> Unit) {
    val context = LocalContext.current
    val info = remember { DeviceInfo.read(context) }
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
        Title("Checking your phone", "FreeRaven tunes itself to the hardware it finds.")
        RavenCard {
            ListRow(
                title = "${info.manufacturer} ${info.model}",
                subtitle = "Android ${info.androidVersion}",
                trailing = { StatusChip(if (info.isOnePlus12) "OnePlus 12" else "Detected", ChipTone.Ok) },
            )
            RowDivider()
            ListRow(
                title = info.socName,
                subtitle = if (info.isOnePlus12) "Adreno 750 GPU · Hexagon NPU" else info.socModel,
                trailing = { StatusChip(if (info.isOnePlus12) "Optimised" else "Supported", ChipTone.Ok) },
            )
            RowDivider()
            ListRow(
                title = "Memory",
                subtitle = "${Formatter.formatShortFileSize(context, info.totalRamBytes)} reported by Android",
                trailing = { StatusChip("${info.ramTierGb} GB", ChipTone.Ok) },
            )
            RowDivider()
            ListRow(
                title = "Free storage",
                subtitle = "Models are stored in app storage",
                trailing = { StatusChip(Formatter.formatShortFileSize(context, info.freeStorageBytes), ChipTone.Neutral) },
            )
        }
        val catalog = hiltViewModel<OnboardingViewModel>().catalog
        Hint(SuggestedPack.describe(info.ramTierGb, remember { catalog.suggestedPack(info.ramTierGb).sumOf { it.sizeBytes } }))
    }
    RavenButton("Continue", onNext)
}

@Composable
private fun ColumnScope.Permissions(onNext: () -> Unit) {
    val context = LocalContext.current
    // POST_NOTIFICATIONS only exists as a runtime permission on Android 13+.
    val perms = remember {
        buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
            add(Manifest.permission.RECORD_AUDIO)
        }
    }
    fun granted(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED
    var results by remember { mutableStateOf(perms.associateWith { granted(it) }) }
    var asked by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        results = perms.associateWith { p -> granted(p) }
        asked = true
    }
    val notifGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || results[Manifest.permission.POST_NOTIFICATIONS] == true
    val micGranted = results[Manifest.permission.RECORD_AUDIO] == true

    Column(Modifier.weight(1f)) {
        Title("Two permissions to start", "Everything else is asked later, only when a bot needs it.")
        RavenCard {
            ListRow("Notifications", subtitle = "Download progress, task results, approvals",
                trailing = { PermChip(notifGranted, asked) })
            RowDivider()
            ListRow("Microphone", subtitle = "Voice conversations",
                trailing = { PermChip(micGranted, asked) })
        }
        Hint("Contacts, calendar, location and the rest live in Settings → Phone access. Each one is granted separately.")
        if (asked && !(notifGranted && micGranted)) {
            Hint("You can continue without these and allow them later in Android settings.")
        }
    }
    if (notifGranted && micGranted) {
        RavenButton("Continue", onNext)
    } else if (!asked) {
        RavenButton("Allow", { launcher.launch(perms.toTypedArray()) })
    } else {
        RavenButton("Continue", onNext)
    }
}

@Composable
private fun PermChip(granted: Boolean, asked: Boolean) = when {
    granted -> StatusChip("Allowed", ChipTone.Ok)
    asked -> StatusChip("Not allowed", ChipTone.Warn)
    else -> StatusChip("Not yet", ChipTone.Neutral)
}

@Composable
private fun ColumnScope.Starter(onFinished: (StarterChoice) -> Unit) {
    Title("Choose how it thinks",
        "You need at least one chat model. You can add more or change this any time in Settings.")
    RavenCard {
        ListRow("Download on-device models", subtitle = "Private and offline. Pick each model yourself.",
            onClick = { onFinished(StarterChoice.LOCAL_MODELS) },
            trailing = { StatusChip("Recommended", ChipTone.Ok) })
        RowDivider()
        ListRow("Use a cloud model", subtitle = "Add your own API key. No download.",
            onClick = { onFinished(StarterChoice.CLOUD) },
            trailing = { Icon(RavenIcons.Right, null, tint = Raven.colors.muted) })
        RowDivider()
        ListRow("Skip for now", subtitle = "Look around first",
            onClick = { onFinished(StarterChoice.SKIP) },
            trailing = { Icon(RavenIcons.Right, null, tint = Raven.colors.muted) })
    }
    SectionLabel("Next")
    Hint("On-device models are downloaded one by one in Settings → Models. Nothing downloads until you tap it.")
    Spacer(Modifier.fillMaxWidth().weight(1f))
}

@dagger.hilt.android.lifecycle.HiltViewModel
class OnboardingViewModel @javax.inject.Inject constructor(
    val catalog: app.freeraven.core.model.catalog.ModelCatalog,
) : androidx.lifecycle.ViewModel()
