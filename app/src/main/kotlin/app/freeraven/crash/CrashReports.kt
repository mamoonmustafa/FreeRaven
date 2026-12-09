package app.freeraven.crash

import app.freeraven.core.data.log.AppLog
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * "FreeRaven closed unexpectedly": on the next start, collects why the last run ended
 * (Android's exit record, the native crash record, our own log lines) into one text the
 * user can copy. Nothing leaves the phone unless the user shares it.
 */
@Singleton
class CrashReports @Inject constructor(@ApplicationContext private val context: Context) {
    private val dir = File(context.filesDir, "crash").apply { mkdirs() }
    private val reportFile = File(dir, "last-report.txt")
    private val javaFile = File(dir, "java-crash.txt")
    private val prefs = context.getSharedPreferences("crash", Context.MODE_PRIVATE)

    private val _report = MutableStateFlow<String?>(null)
    /** The newest unseen report, or null. */
    val report: StateFlow<String?> = _report

    /** Last saved report (also after it was dismissed), for Settings → Developer. */
    fun lastReport(): String? = reportFile.takeIf { it.exists() }?.readText()

    fun dismiss() { _report.value = null }

    /** Call first thing in Application.onCreate. */
    fun install() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            AppLog.e("Crash", "Uncaught error on thread ${thread.name}", e)
            runCatching {
                val sw = StringWriter()
                e.printStackTrace(PrintWriter(sw))
                javaFile.writeText("Thread: ${thread.name}\n$sw")
            }
            previous?.uncaughtException(thread, e)
        }
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { runCatching { collect() } }
    }

    private fun collect() {
        val am = context.getSystemService(ActivityManager::class.java)
        val lastSeen = prefs.getLong("seen", 0L)
        val all = am.getHistoricalProcessExitReasons(context.packageName, 0, 16)
            .filter { it.timestamp > lastSeen && it.processName == context.packageName }
        prefs.edit().putLong("seen", maxOf(lastSeen, all.maxOfOrNull { it.timestamp } ?: 0L)).apply()
        // Crashes always count. Being killed for memory or by a signal is routine in the
        // background (OxygenOS does it a lot), so those count only if FreeRaven was on screen.
        val exits = all.filter { e ->
            e.reason in CRASHES || (e.reason in KILLS && e.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE)
        }.sortedByDescending { it.timestamp }
        val java = javaFile.takeIf { it.exists() }?.readText()
        if (exits.isEmpty() && java == null) return
        javaFile.delete()

        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val text = buildString {
            appendLine("FreeRaven crash report")
            val pkg = runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull()
            appendLine("App ${pkg?.versionName} (${pkg?.longVersionCode}) · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
            exits.firstOrNull()?.let { appendLine("Why: ${reasonName(it.reason)}") }
            for ((i, exit) in exits.take(4).withIndex()) {
                appendLine()
                appendLine("=== Exit ${i + 1} of ${exits.size} ===")
                appendLine("When: ${time.format(Date(exit.timestamp))}")
                appendLine("Reason: ${reasonName(exit.reason)} · status ${exit.status} · importance ${exit.importance} · ${exit.description ?: "no description"}")
                appendLine("Memory at exit: PSS ${exit.pss / 1024} MB, RSS ${exit.rss / 1024} MB")
                if (exit.reason == ApplicationExitInfo.REASON_CRASH_NATIVE || exit.reason == ApplicationExitInfo.REASON_ANR) {
                    val trace = runCatching { exit.traceInputStream?.use { it.readBytes() } }.getOrNull()
                    if (trace != null) {
                        appendLine("— Crash record (readable parts) —")
                        appendLine(readableStrings(trace, if (exit.reason == ApplicationExitInfo.REASON_ANR) 200 else 160))
                    }
                }
                val log = logLines(exit.pid)
                if (log.isNotBlank()) {
                    appendLine("— Log of that run —")
                    appendLine(log)
                }
            }
            if (java != null) {
                appendLine()
                appendLine("— Java/Kotlin exception —")
                appendLine(java.take(12_000))
            }
        }
        reportFile.writeText(text)
        _report.value = text
        AppLog.e("Crash", "The last run ended unexpectedly: " + (text.lineSequence().firstOrNull { it.startsWith("Why:") }?.removePrefix("Why: ") ?: "see the crash report"))
    }

    /** The app's own log lines from the crashed process (Android lets an app read its own). */
    private fun logLines(pid: Int): String = runCatching {
        val p = ProcessBuilder("logcat", "-d", "-v", "threadtime", "--pid=$pid", "-t", "400").redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor()
        out.lines().filter { l -> KEEP.any { it in l } }.takeLast(200).joinToString("\n")
    }.getOrDefault("")

    /** Printable text runs from the tombstone protobuf: abort message, signal, function names. */
    private fun readableStrings(bytes: ByteArray, max: Int): String {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        for (b in bytes) {
            val c = b.toInt() and 0xFF
            if (c in 32..126) sb.append(c.toChar())
            else {
                if (sb.length >= 6) out += sb.toString()
                sb.setLength(0)
            }
        }
        if (sb.length >= 6) out += sb.toString()
        return out.distinct().take(max).joinToString("\n")
    }

    private fun reasonName(r: Int) = when (r) {
        ApplicationExitInfo.REASON_CRASH -> "Java/Kotlin crash"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash (llama.cpp, whisper.cpp or ONNX Runtime)"
        ApplicationExitInfo.REASON_ANR -> "not responding (ANR)"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "closed by Android: phone low on memory"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "closed by Android: too much CPU or memory"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "failed to start"
        ApplicationExitInfo.REASON_SIGNALED -> "killed by a signal"
        else -> "reason $r"
    }

    private companion object {
        val CRASHES = setOf(
            ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE, ApplicationExitInfo.REASON_ANR,
            ApplicationExitInfo.REASON_INITIALIZATION_FAILURE,
        )
        val KILLS = setOf(
            ApplicationExitInfo.REASON_LOW_MEMORY, ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE, ApplicationExitInfo.REASON_SIGNALED,
        )
        /** Log tags worth keeping: ours, llama.cpp, the runtime, and the crash itself. */
        val KEEP = listOf("FreeRaven", "llama", "ggml", "libc", "AndroidRuntime", "DEBUG", "F/", "E/", "W/", "whisper", "onnx")
    }
}

@dagger.hilt.android.lifecycle.HiltViewModel
class CrashReportViewModel @Inject constructor(val reports: CrashReports) : androidx.lifecycle.ViewModel()
