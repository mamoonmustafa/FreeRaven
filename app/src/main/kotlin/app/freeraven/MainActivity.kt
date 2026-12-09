package app.freeraven

import android.os.Bundle
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import android.graphics.Color
import app.freeraven.core.ui.theme.FreeRavenTheme
import app.freeraven.orchestrator.agent.ForegroundBridge
import app.freeraven.ui.RootNav
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var modelLifecycle: app.freeraven.orchestrator.ModelLifecycle
    @Inject lateinit var foreground: ForegroundBridge
    @Inject lateinit var settings: app.freeraven.core.data.SettingsRepository
    @Inject lateinit var router: app.freeraven.assist.OpenRouter
    private lateinit var host: ActivityForegroundHost

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        host = ActivityForegroundHost(this, foreground)
        // Load the default on-device model in the background so the first reply is quick.
        modelLifecycle.appOpened()
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        setContent {
            // Settings → Appearance: follow Android, or always light / always dark.
            val appearance by settings.appearance.collectAsState(initial = "system")
            val dark = when (appearance) { "light" -> false; "dark" -> true; else -> isSystemInDarkTheme() }
            LaunchedEffect(dark) {
                // Dark status-bar icons on the light theme, light ones on the dark theme.
                val style = if (dark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            FreeRavenTheme(appearance) { RootNav() }
        }
        openRoute(intent)
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        openRoute(intent)
    }

    /** A notification asked for a screen (e.g. a routine's report). */
    private fun openRoute(intent: android.content.Intent?) {
        intent?.getStringExtra(EXTRA_ROUTE)?.let { router.pending.value = it; intent.removeExtra(EXTRA_ROUTE) }
    }

    companion object {
        const val EXTRA_ROUTE = "app.freeraven.extra.ROUTE"
    }

    // Tools may show permission dialogs and open apps only while FreeRaven is on screen.
    override fun onStart() {
        super.onStart()
        foreground.attach(host)
    }

    override fun onStop() {
        foreground.detach(host)
        super.onStop()
    }

    override fun onDestroy() {
        // Rotation or a theme switch recreates the activity: pending answers carry over to the new one.
        if (isFinishing && !isChangingConfigurations) host.cancelPending()
        // Closed (backed out of, or swiped away from recents), not rotated: free the model's memory.
        if (isFinishing && !isChangingConfigurations) modelLifecycle.appClosed()
        super.onDestroy()
    }
}
