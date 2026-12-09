package app.freeraven.ui.phone

import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.freeraven.core.ui.components.ChipTone
import app.freeraven.core.ui.components.Hint
import app.freeraven.core.ui.components.ListRow
import app.freeraven.core.ui.components.RavenCard
import app.freeraven.core.ui.components.SectionLabel
import app.freeraven.core.ui.components.StatusChip
import app.freeraven.shell.ShizukuManager
import app.freeraven.shell.ShizukuState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
class ShizukuViewModel @Inject constructor(val shizuku: ShizukuManager) : ViewModel() {
    val state = shizuku.state
}

/** Settings → Phone access → Shizuku: status, the next step, and the setup guide. */
@Composable
fun ShizukuCard(vm: ShizukuViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LifecycleResumeEffect(Unit) { vm.shizuku.refresh(); onPauseOrDispose { } }
    fun web(url: String) = runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }

    SectionLabel("System switches")
    RavenCard {
        val get = { web("https://shizuku.rikka.app/download/"); Unit }
        val open = { vm.shizuku.openManager(); Unit }
        val s: Step = when (state) {
            ShizukuState.NOT_INSTALLED -> Step("Not installed. Shizuku lets FreeRaven switch Wi-Fi, Bluetooth and mobile data, change settings and " +
                "manage apps, without root. Without it, those open the right Settings screen instead.", "Get Shizuku", ChipTone.Ok, get)
            ShizukuState.NOT_RUNNING -> Step("Installed but not running. Start it in Shizuku with Wireless debugging (again after a restart, " +
                "unless Shizuku starts itself on trusted Wi-Fi).", "Open Shizuku", ChipTone.Warn, open)
            ShizukuState.TOO_OLD -> Step("Shizuku is too old. Update it (13.6 or newer on Android 16).", "Update", ChipTone.Warn, get)
            ShizukuState.NO_PERMISSION -> Step("Running. Allow FreeRaven to use it.", "Allow", ChipTone.Warn) { vm.shizuku.requestPermission(); Unit }
            ShizukuState.DENIED -> Step("You chose not to let FreeRaven use Shizuku. Allow it in Shizuku → Authorized applications.",
                "Open Shizuku", ChipTone.Warn, open)
            ShizukuState.LIMITED -> Step("Running, but OxygenOS limits it. In Developer options turn on “Disable system optimization” " +
                "(OxygenOS 16) or turn off “Permission monitoring” (older versions), then restart Shizuku.", "Limited", ChipTone.Warn, null)
            ShizukuState.READY -> Step("Ready. System switches work directly; every change still follows your approval settings.",
                "Ready", ChipTone.Ok, null)
        }
        ListRow("Shizuku", subtitle = s.text, icon = app.freeraven.core.ui.RavenIcons.Terminal, iconColor = app.freeraven.core.ui.theme.TileColors.Dark, trailing = { StatusChip(s.label, s.tone, onClick = s.action) })
    }
    if (state != ShizukuState.READY) {
        Hint("Setup: 1. Install Shizuku. 2. Settings → Developer options → turn on Wireless debugging. " +
            "3. In Shizuku tap “Start via Wireless debugging” and pair once. 4. Come back here and tap Allow.")
    }
}

private class Step(val text: String, val label: String, val tone: ChipTone, val action: (() -> Unit)?)
