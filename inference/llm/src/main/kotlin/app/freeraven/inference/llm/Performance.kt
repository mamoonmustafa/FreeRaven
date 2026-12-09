package app.freeraven.inference.llm

import android.content.Context
import android.os.PowerManager
import app.freeraven.core.data.log.AppLog
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Heat guard (Phase 7): watches the phone's thermal status while a model writes. Hot: a short pause
 * between tokens so the phone can cool. Critical: the reply stops cleanly instead of the phone throttling
 * hard or shutting the app down.
 */
@Singleton
class ThermalGuard @Inject constructor(@ApplicationContext context: Context) {
    private val pm = context.getSystemService(PowerManager::class.java)
    @Volatile var status: Int = runCatching { pm.currentThermalStatus }.getOrDefault(PowerManager.THERMAL_STATUS_NONE)
        private set

    init {
        runCatching {
            pm.addThermalStatusListener(context.mainExecutor) { s ->
                if (s != status) AppLog.i("Engine", "Phone heat: ${name(s)}" + when {
                    s >= PowerManager.THERMAL_STATUS_CRITICAL -> " · replies stop until it cools"
                    s >= PowerManager.THERMAL_STATUS_SEVERE -> " · replies slow down a little"
                    else -> ""
                })
                status = s
            }
        }
    }

    /** Milliseconds to wait before the next token; throws when the phone is too hot to go on. */
    fun pauseMs(): Long = pauseFor(status)

    companion object {
        fun pauseFor(status: Int): Long = when {
            status >= PowerManager.THERMAL_STATUS_CRITICAL ->
                throw LlamaException("The phone is too hot, so the reply was stopped to let it cool down. Try again in a few minutes.")
            status >= PowerManager.THERMAL_STATUS_SEVERE -> 40L
            else -> 0L
        }

        fun name(s: Int) = when (s) {
            PowerManager.THERMAL_STATUS_NONE -> "normal"
            PowerManager.THERMAL_STATUS_LIGHT -> "warm"
            PowerManager.THERMAL_STATUS_MODERATE -> "hot"
            PowerManager.THERMAL_STATUS_SEVERE -> "very hot"
            PowerManager.THERMAL_STATUS_CRITICAL -> "critical"
            else -> "emergency"
        }
    }
}

/** Speed-test results per model file: the CPU thread count that was fastest on this phone. */
@Singleton
class ThreadTuning @Inject constructor(@ApplicationContext context: Context) {
    private val prefs = context.getSharedPreferences("engine_tuning", Context.MODE_PRIVATE)

    private fun key(path: String) = File(path).name

    /** Threads to load [path] with: the speed test's winner, or 4 (safe on the Snapdragon 8 Gen 3). */
    fun threadsFor(path: String): Int = prefs.getInt("threads:${key(path)}", DEFAULT_THREADS)

    /** "9.4 tokens/s with 6 threads", or null before a speed test. */
    fun summary(path: String): String? = prefs.getString("summary:${key(path)}", null)

    fun save(path: String, threads: Int, summary: String) {
        prefs.edit().putInt("threads:${key(path)}", threads).putString("summary:${key(path)}", summary).apply()
    }

    companion object { const val DEFAULT_THREADS = 4 }
}

/** One speed-test run. */
data class BenchResult(val threads: Int, val firstWordMs: Long, val tokensPerSecond: Double)
