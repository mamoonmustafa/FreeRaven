package app.freeraven.routines

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.freeraven.MainActivity
import app.freeraven.core.data.log.AppLog
import app.freeraven.orchestrator.ChatService
import app.freeraven.orchestrator.agent.AgentService
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.ZonedDateTime
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A routine (Phase 7): an agent job that runs by itself on a schedule, e.g. "Every morning at 8, brief me
 * on my calendar and messages". The result is a normal agent report plus a notification.
 * [days] are ISO day numbers (1 = Monday … 7 = Sunday).
 */
data class Routine(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val agentId: String,
    val prompt: String,
    val hour: Int,
    val minute: Int,
    val days: Set<Int> = (1..7).toSet(),
    val enabled: Boolean = true,
    val chargingOnly: Boolean = false,
    val lastRun: Long? = null,
    val lastTaskId: String? = null,
)

/** Pure schedule maths, kept apart so it can be unit-tested. */
object RoutineSchedule {
    /** The next time [r] should run after [now], or null if it has no days. */
    fun next(r: Routine, now: ZonedDateTime): ZonedDateTime? {
        if (r.days.isEmpty()) return null
        for (i in 0..7) {
            val day = now.toLocalDate().plusDays(i.toLong())
            if (day.dayOfWeek.value !in r.days) continue
            val at = day.atTime(r.hour, r.minute).atZone(now.zone)
            if (at.isAfter(now)) return at
        }
        return null
    }

    /** "Every day · 08:00", "Weekdays · 07:30", "Mon, Wed · 18:00". */
    fun describe(r: Routine): String {
        val time = String.format(java.util.Locale.US, "%02d:%02d", r.hour, r.minute)
        val days = when (r.days) {
            (1..7).toSet() -> "Every day"
            (1..5).toSet() -> "Weekdays"
            setOf(6, 7) -> "Weekends"
            emptySet<Int>() -> "Never"
            else -> r.days.sorted().joinToString(", ") { DayOfWeek.of(it).getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH) }
        }
        return "$days · $time"
    }

    /** Built-in starting point: a short morning briefing by the Personal Assistant. */
    fun morningBriefing() = Routine(
        name = "Morning briefing", agentId = "assistant", hour = 8, minute = 0,
        prompt = "Give me a short morning briefing for today: my calendar, anything important in my text messages and " +
            "notifications, and the next alarm. Lead with what needs action today. Keep it brief.",
    )
}

/** Routines, kept as JSON in the app's private storage. */
@Singleton
class RoutineStore @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences("routines", Context.MODE_PRIVATE)
    private val _routines = MutableStateFlow(load())
    val routines: StateFlow<List<Routine>> = _routines

    fun get(id: String) = _routines.value.firstOrNull { it.id == id }

    @Synchronized fun save(r: Routine) { write(_routines.value.filterNot { it.id == r.id } + r) }
    @Synchronized fun delete(id: String) { write(_routines.value.filterNot { it.id == id }) }
    @Synchronized fun markRun(id: String, taskId: String) {
        get(id)?.let { write(_routines.value.map { r -> if (r.id == id) r.copy(lastRun = System.currentTimeMillis(), lastTaskId = taskId) else r }) }
    }

    private fun write(list: List<Routine>) {
        _routines.value = list.sortedWith(compareBy({ it.hour }, { it.minute }))
        val arr = JSONArray()
        list.forEach { r ->
            arr.put(JSONObject().apply {
                put("id", r.id); put("name", r.name); put("agentId", r.agentId); put("prompt", r.prompt)
                put("hour", r.hour); put("minute", r.minute); put("days", JSONArray(r.days.sorted()))
                put("enabled", r.enabled); put("chargingOnly", r.chargingOnly)
                r.lastRun?.let { put("lastRun", it) }; r.lastTaskId?.let { put("lastTaskId", it) }
            })
        }
        prefs.edit().putString("list", arr.toString()).apply()
    }

    private fun load(): List<Routine> = runCatching {
        val arr = JSONArray(prefs.getString("list", "[]"))
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val d = o.getJSONArray("days")
            Routine(o.getString("id"), o.getString("name"), o.getString("agentId"), o.getString("prompt"), o.getInt("hour"), o.getInt("minute"),
                (0 until d.length()).map { d.getInt(it) }.toSet(), o.optBoolean("enabled", true), o.optBoolean("chargingOnly", false),
                o.optLong("lastRun").takeIf { o.has("lastRun") }, o.optString("lastTaskId").takeIf { o.has("lastTaskId") })
        }.sortedWith(compareBy({ it.hour }, { it.minute }))
    }.getOrElse { AppLog.w("Routines", "Could not read routines: ${it.message}"); emptyList() }
}

/** Puts each routine's next run into WorkManager (kept across restarts and reboots). */
@Singleton
class RoutineScheduler @Inject constructor(@ApplicationContext private val context: Context, private val store: RoutineStore) {
    private val work get() = WorkManager.getInstance(context)

    fun schedule(r: Routine) {
        if (!r.enabled) { cancel(r.id); return }
        val next = RoutineSchedule.next(r, ZonedDateTime.now()) ?: run { cancel(r.id); return }
        val delay = next.toInstant().toEpochMilli() - System.currentTimeMillis()
        val req = OneTimeWorkRequestBuilder<RoutineWorker>()
            .setInitialDelay(delay.coerceAtLeast(0), TimeUnit.MILLISECONDS)
            .setInputData(workDataOf(RoutineWorker.KEY_ID to r.id))
            .setConstraints(Constraints.Builder().setRequiresCharging(r.chargingOnly).build())
            .addTag("routine")
            .build()
        work.enqueueUniqueWork("routine-${r.id}", ExistingWorkPolicy.REPLACE, req)
        AppLog.i("Routines", "${r.name} scheduled for $next")
    }

    fun cancel(id: String) { work.cancelUniqueWork("routine-$id") }

    fun scheduleAll() = store.routines.value.forEach { schedule(it) }

    /** Runs a routine straight away (the "Run now" button); its schedule is unchanged. */
    fun runNow(r: Routine) {
        val req = OneTimeWorkRequestBuilder<RoutineWorker>()
            .setInputData(workDataOf(RoutineWorker.KEY_ID to r.id, RoutineWorker.KEY_NOW to true))
            .addTag("routine")
            .build()
        work.enqueueUniqueWork("routine-now-${r.id}", ExistingWorkPolicy.KEEP, req)
    }
}

/** Runs one routine in the background: an agent task, then a notification, then the next run is scheduled. */
@HiltWorker
class RoutineWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val store: RoutineStore,
    private val scheduler: RoutineScheduler,
    private val agents: AgentService,
    private val chat: ChatService,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val id = inputData.getString(KEY_ID) ?: return Result.success()
        val now = inputData.getBoolean(KEY_NOW, false)
        val r = store.get(id) ?: return Result.success()
        if (!r.enabled && !now) return Result.success()
        AppLog.i("Routines", "Running ${r.name}" + if (now) " (run now)" else "")
        runCatching { setForeground(foreground(r)) }
        try {
            agents.ensureDefaults()
            val agent = agents.get(r.agentId)
            if (agent == null) {
                notify(r, "The agent for this routine no longer exists. Edit the routine in Agents.", null)
                return Result.success()
            }
            val model = chat.resolveDefaultModel(agent.modelId)
            if (model == null) {
                notify(r, "No model is set up. Download one in Settings → Models.", null)
                return Result.success()
            }
            val (taskId, answer) = agents.runAndWait(r.agentId, r.prompt, model, requestedBy = "routine:${r.id}")
            store.markRun(r.id, taskId)
            notify(r, answer, taskId)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            AppLog.e("Routines", "${r.name} failed: ${e.message}", e)
            notify(r, "It could not run: ${e.message ?: e.javaClass.simpleName}", null)
        } finally {
            if (!now) store.get(id)?.let { scheduler.schedule(it) }
        }
        return Result.success()
    }

    private fun channel(nm: NotificationManager) = nm.createNotificationChannel(
        NotificationChannel(CHANNEL, "Routines", NotificationManager.IMPORTANCE_DEFAULT).apply { description = "Results of your scheduled routines" })

    private fun foreground(r: Routine): ForegroundInfo {
        val nm = applicationContext.getSystemService(NotificationManager::class.java)
        channel(nm)
        val n = NotificationCompat.Builder(applicationContext, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle(r.name)
            .setContentText("Working on it…")
            .setOngoing(true)
            .build()
        return ForegroundInfo(WORKING_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    private fun notify(r: Routine, text: String, taskId: String?) {
        val ctx = applicationContext
        if (ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        channel(nm)
        val open = Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        taskId?.let { open.putExtra(MainActivity.EXTRA_ROUTE, app.freeraven.ui.main.Routes.task(it)) }
        val pi = PendingIntent.getActivity(ctx, r.id.hashCode(), open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        // The first lines of the answer, without Markdown headings.
        val summary = text.lines().map { it.trim().trimStart('#', '-', '*', ' ') }.filter { it.isNotBlank() && !it.startsWith("Summary", true) }
            .take(6).joinToString("\n").take(600)
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle(r.name)
            .setContentText(summary.lineSequence().firstOrNull().orEmpty())
            .setStyle(NotificationCompat.BigTextStyle().bigText(summary))
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        nm.notify(r.id.hashCode(), n)
    }

    companion object {
        const val KEY_ID = "routine_id"
        const val KEY_NOW = "run_now"
        private const val CHANNEL = "routines"
        private const val WORKING_ID = 4401
    }
}
