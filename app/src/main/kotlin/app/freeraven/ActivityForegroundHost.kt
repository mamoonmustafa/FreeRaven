package app.freeraven

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import app.freeraven.orchestrator.agent.ForegroundHost
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Lets tools use the visible screen: permission dialogs, opening other apps, the camera.
 * Must be created in onCreate (Android needs the result launchers registered before start).
 * One dialog at a time. Answers live in ForegroundBridge, so they survive rotation and theme changes.
 */
class ActivityForegroundHost(
    private val activity: ComponentActivity,
    private val bridge: app.freeraven.orchestrator.agent.ForegroundBridge,
) : ForegroundHost {
    private val oneAtATime = Mutex()

    // Results go to the bridge's pending answers, which outlive this activity instance.
    private val permissionLauncher = activity.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        bridge.permissionAnswer?.complete(it)
    }
    private val activityLauncher = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        bridge.activityAnswer?.complete(it.resultCode to it.data)
    }

    private fun started() = activity.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)

    override suspend fun start(intent: Intent): Boolean? = withContext(Dispatchers.Main) {
        // Just left the screen: "open FreeRaven", not "no app can do this".
        if (!started()) return@withContext null
        try {
            activity.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    override suspend fun requestPermissions(permissions: List<String>): Map<String, Boolean> = oneAtATime.withLock {
        val answer = CompletableDeferred<Map<String, Boolean>>()
        bridge.permissionAnswer = answer
        val launched = withContext(Dispatchers.Main) {
            if (!started()) false else runCatching { permissionLauncher.launch(permissions.toTypedArray()) }.isSuccess
        }
        if (!launched) { bridge.permissionAnswer = null; return@withLock emptyMap() }
        // A dialog nobody answers must not hold the tool forever.
        try { withTimeoutOrNull(180_000) { answer.await() } ?: emptyMap() } finally { bridge.permissionAnswer = null }
    }

    override suspend fun startForResult(intent: Intent): Pair<Int, Intent?>? = oneAtATime.withLock {
        val answer = CompletableDeferred<Pair<Int, Intent?>?>()
        bridge.activityAnswer = answer
        val launched = withContext(Dispatchers.Main) {
            if (!started()) false
            else try { activityLauncher.launch(intent); true } catch (_: ActivityNotFoundException) { false } catch (_: SecurityException) { false }
        }
        if (!launched) { bridge.activityAnswer = null; return@withLock null }
        try { answer.await() } finally { bridge.activityAnswer = null }
    }

    /** The app is closing for good (not rotating): answer anything still waiting. */
    fun cancelPending() {
        bridge.permissionAnswer?.complete(emptyMap())
        bridge.activityAnswer?.complete(null)
    }
}
