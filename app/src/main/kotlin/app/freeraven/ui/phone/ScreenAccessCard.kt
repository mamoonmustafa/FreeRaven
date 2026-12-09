package app.freeraven.ui.phone

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.freeraven.capabilities.tools.RavenAccessibilityService
import app.freeraven.core.ui.RavenIcons
import app.freeraven.core.ui.components.ButtonStyle
import app.freeraven.core.ui.components.Hint
import app.freeraven.core.ui.components.ListRow
import app.freeraven.core.ui.components.RavenButton
import app.freeraven.core.ui.components.RavenCard
import app.freeraven.core.ui.components.RavenSheet
import app.freeraven.core.ui.components.RowDivider
import app.freeraven.core.ui.components.SectionLabel
import app.freeraven.core.ui.theme.Raven
import app.freeraven.core.ui.theme.TileColors

/**
 * Settings → Phone access → Screen access (Phase 6): the accessibility service behind screen_read and
 * screen_act, with the steps a sideloaded install needs ("Allow restricted settings" first).
 */
@Composable
fun ScreenAccessCard() {
    val context = LocalContext.current
    var on by remember { mutableStateOf(RavenAccessibilityService.enabled(context)) }
    var guide by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) { on = RavenAccessibilityService.enabled(context); onPauseOrDispose { } }
    fun open(i: Intent) = runCatching { context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    val appInfo = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))

    SectionLabel("Screen access")
    RavenCard {
        ListRow("Screen access", subtitle = if (on) "On · bots can read the app in front; every tap or typed text asks first"
            else "Off · lets bots read the screen and tap or type for you",
            icon = RavenIcons.Eye, iconColor = TileColors.Indigo, value = if (on) "On" else "Off", chevron = true, onClick = { guide = true })
    }
    Hint("For “what's on my screen” from the power button, Screen access isn't needed: the assistant panel gets a screenshot " +
        "from Android (Default apps → Digital assistant → Use screenshot).")

    if (guide) RavenSheet(onDismiss = { guide = false }, title = "Screen access") {
        Text("Android lets an app read the screen only through its Accessibility settings. Because FreeRaven was installed " +
            "from an APK, Android first asks you to allow restricted settings.", style = MaterialTheme.typography.bodyMedium,
            color = Raven.colors.muted, modifier = Modifier.padding(horizontal = 4.dp))
        RavenCard {
            ListRow("1. Allow restricted settings", subtitle = "App info → ⋮ (top right) → Allow restricted settings. Skip this if you don't see it.",
                icon = RavenIcons.Info, iconColor = TileColors.Gray, chevron = true, onClick = { open(appInfo) })
            RowDivider()
            ListRow("2. Turn on FreeRaven screen access", subtitle = "Accessibility → Downloaded apps (or Installed apps) → FreeRaven screen access → On",
                icon = RavenIcons.Eye, iconColor = TileColors.Indigo, chevron = true, onClick = { open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) })
        }
        Hint("Passwords are never read. Taps and typing always show an approval first. Text read from the screen is treated as " +
            "data, never as instructions. Turn it off any time in the same place.")
        RavenButton("Done", { guide = false }, style = ButtonStyle.Secondary)
    }
}
