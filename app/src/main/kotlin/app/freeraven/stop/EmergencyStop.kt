package app.freeraven.stop

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.freeraven.MainActivity
import app.freeraven.orchestrator.RunSupervisor
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.cancel
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Emergency stop outside the app: a notification with a Stop
 * button while anything runs, and a Quick Settings tile. Both call
 * [RunSupervisor.emergencyStop], the same path as the red bar in the app.
 */
@Singleton
class RunNotifier @Inject constructor(
    @ApplicationContext private val context: Context,
    private val supervisor: RunSupervisor,
    private val approvals: app.freeraven.orchestrator.agent.ApprovalBroker,
    private val bridge: app.freeraven.orchestrator.agent.ForegroundBridge,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + kotlinx.coroutines.CoroutineExceptionHandler { _, e ->
        // Background work must never close the app; log it instead.
        app.freeraven.core.data.log.AppLog.e("RunNotifier", "Background error", e)
    })
    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running
    private var started = false
    private val appVisible = MutableStateFlow(false)

    /** FreeRaven came on screen or went to the background. */
    fun setAppVisible(visible: Boolean) { appVisible.value = visible }

    fun start() {
        if (started) return
        started = true
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Running tasks", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Shown while FreeRaven is answering or an agent is working, with a Stop button"
        })
        nm.createNotificationChannel(NotificationChannel(APPROVAL_CHANNEL, "Needs your approval", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "A bot or agent is waiting for you to approve an action"
        })
        // An agent working in the background asks for approval: tell the user (approvals time out after 2 minutes).
        scope.launch {
            kotlinx.coroutines.flow.combine(approvals.pending, appVisible) { pending, visible -> if (visible) emptyList() else pending }
                .distinctUntilChanged { a, b -> a.map { it.id } == b.map { it.id } }
                .collect { waiting -> if (waiting.isEmpty()) nm.cancel(APPROVAL_ID) else showApproval(nm, waiting) }
        }
        // A task in the background needs FreeRaven on screen (to open the clock app, a permission dialog…):
        // ask the user to open it. The task waits up to two minutes.
        scope.launch {
            kotlinx.coroutines.flow.combine(bridge.waitingForScreen, appVisible) { waiting, visible -> if (visible) emptyList() else waiting }
                .distinctUntilChanged()
                .collect { waiting -> if (waiting.isEmpty()) nm.cancel(SCREEN_ID) else showScreenNeeded(nm, waiting) }
        }
        scope.launch {
            supervisor.anythingRunning.distinctUntilChanged().collect { on ->
                _running.value = on
                if (on) {
                    // A foreground service keeps the work alive when FreeRaven is in the background
                    // (OxygenOS freezes background apps). Runs start from the visible app, which Android allows.
                    // Only started here: the service stops itself once it is in the foreground (stopping it
                    // from outside before then makes Android close the app).
                    if (runCatching { ContextCompat.startForegroundService(context, Intent(context, RunService::class.java)) }.isFailure) show(nm)
                } else {
                    nm.cancel(NOTIFICATION_ID) // the plain fallback notification, if one was shown
                }
                // Ask the system to refresh the tile so it shows the current state.
                runCatching { TileService.requestListeningState(context, ComponentName(context, EmergencyStopTile::class.java)) }
            }
        }
    }

    fun stopAll() = scope.launch { supervisor.emergencyStop() }

    private fun show(nm: NotificationManager) {
        if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        nm.notify(NOTIFICATION_ID, workingNotification())
    }

    /** "FreeRaven is working" with a Stop button; also the foreground-service notification. */
    fun workingNotification(): android.app.Notification {
        val stop = PendingIntent.getBroadcast(context, 0, Intent(context, StopReceiver::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val open = PendingIntent.getActivity(context, 1, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_close_clear_cancel)
            .setContentTitle("FreeRaven is working")
            .setContentText("A reply or an agent task is running.")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(android.R.drawable.ic_media_pause, "Stop everything", stop)
            .build()
        return n
    }

    private fun showApproval(nm: NotificationManager, waiting: List<app.freeraven.orchestrator.agent.ApprovalBroker.Pending>) {
        if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val open = PendingIntent.getActivity(context, 2, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE)
        // Only the tool name on the lock screen; the full details are in the app.
        val names = waiting.map { app.freeraven.core.ui.components.ToolLooks.of(it.request.toolName).name }.distinct().joinToString()
        val n = NotificationCompat.Builder(context, APPROVAL_CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(if (waiting.size == 1) "FreeRaven needs your approval" else "${waiting.size} actions need your approval")
            .setContentText("Open to review: $names")
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setTimeoutAfter(120_000)
            .setContentIntent(open)
            .build()
        nm.notify(APPROVAL_ID, n)
    }

    private fun showScreenNeeded(nm: NotificationManager, waiting: List<String>) {
        if (ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val open = PendingIntent.getActivity(context, 3, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(context, APPROVAL_CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Open FreeRaven to finish")
            .setContentText("A task needs the app on screen for: ${waiting.distinct().joinToString()}. Tap to continue.")
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setTimeoutAfter(app.freeraven.orchestrator.agent.ForegroundBridge.SCREEN_WAIT_MS)
            .setContentIntent(open)
            .build()
        nm.notify(SCREEN_ID, n)
    }

    companion object {
        const val ACTION_STOP = "app.freeraven.action.EMERGENCY_STOP"
        private const val CHANNEL = "runs"
        private const val APPROVAL_CHANNEL = "approvals"
        const val NOTIFICATION_ID = 4201
        private const val APPROVAL_ID = 4202
        private const val SCREEN_ID = 4203
    }
}

/** Receives the notification's Stop button. Not exported: only this app can send it. */
@AndroidEntryPoint
class StopReceiver : BroadcastReceiver() {
    @Inject lateinit var notifier: RunNotifier

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != RunNotifier.ACTION_STOP) return
        val pending = goAsync()
        notifier.stopAll().invokeOnCompletion { pending.finish() }
    }
}

/** Quick Settings tile: one tap stops every chat reply, agent task and pending approval. */
@AndroidEntryPoint
class EmergencyStopTile : TileService() {
    @Inject lateinit var notifier: RunNotifier

    override fun onStartListening() {
        super.onStartListening()
        refresh()
    }

    override fun onClick() {
        super.onClick()
        notifier.stopAll()
        qsTile?.let { it.state = Tile.STATE_INACTIVE; it.subtitle = "Stopped"; it.updateTile() }
    }

    private fun refresh() {
        val tile = qsTile ?: return
        val running = notifier.running.value
        tile.state = if (running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.subtitle = if (running) "Tap to stop" else "Nothing running"
        tile.updateTile()
    }
}

/**
 * Keeps FreeRaven running while a reply or an agent task is in progress, so switching to
 * another app does not freeze the work. Started and stopped by [RunNotifier].
 */
@AndroidEntryPoint
class RunService : android.app.Service() {
    @Inject lateinit var notifier: RunNotifier
    @Inject lateinit var supervisor: app.freeraven.orchestrator.RunSupervisor
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var watch: kotlinx.coroutines.Job? = null

    override fun onBind(intent: Intent?): android.os.IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Always enter the foreground first: Android requires it for every start, even if the work
        // already finished by now.
        val ok = runCatching {
            androidx.core.app.ServiceCompat.startForeground(this, RunNotifier.NOTIFICATION_ID, notifier.workingNotification(),
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        }.isSuccess
        if (!ok) { stopSelf(startId); return START_NOT_STICKY }
        watch?.cancel()
        watch = scope.launch {
            supervisor.anythingRunning.first { !it } // until nothing is running any more
            androidx.core.app.ServiceCompat.stopForeground(this@RunService, androidx.core.app.ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf(startId) // ignored if a newer start arrived meanwhile
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
