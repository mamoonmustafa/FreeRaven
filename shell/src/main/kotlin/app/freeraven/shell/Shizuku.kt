package app.freeraven.shell

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.IBinder
import androidx.annotation.Keep
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/**
 * Shizuku user service: runs in its own process as the shell user (uid 2000), started by
 * Shizuku. It is not an Android app process (no Hilt, no content resolver), so it only runs
 * the argument lists FreeRaven sends, without a shell unless argv[0] is sh.
 */
class ShellService() : IShellService.Stub() {
    @Keep constructor(@Suppress("UNUSED_PARAMETER") context: Context) : this()

    override fun destroy() = exitProcess(0)

    override fun exec(argv: Array<String>, timeoutMs: Long): Bundle = try {
        execOnce(argv, timeoutMs)
    } catch (e: Throwable) {
        // A command that cannot start (missing binary, bad argument) must not crash this process.
        Bundle().apply {
            putInt("code", -3)
            putString("out", "")
            putString("err", "${e.javaClass.simpleName}: ${e.message.orEmpty()}".take(500))
        }
    }

    private fun execOnce(argv: Array<String>, timeoutMs: Long): Bundle {
        val p = ProcessBuilder(*argv).start()
        p.outputStream.close()
        var out = ""
        var err = ""
        // Drain both streams on their own threads so the timeout below works.
        val o = thread { out = runCatching { p.inputStream.bufferedReader().readText() }.getOrDefault("") }
        val e = thread { err = runCatching { p.errorStream.bufferedReader().readText() }.getOrDefault("") }
        val finished = p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        if (!finished) p.destroyForcibly()
        o.join(2000); e.join(2000)
        return Bundle().apply {
            putInt("code", if (finished) p.exitValue() else -1)
            putString("out", out.take(20_000))
            putString("err", err.take(5_000))
        }
    }
}

enum class ShizukuState {
    NOT_INSTALLED,
    NOT_RUNNING,
    TOO_OLD,
    NO_PERMISSION,
    /** The user chose "deny and don't ask again" in Shizuku. */
    DENIED,
    /** Running over adb, but OxygenOS limits what adb may do (Developer options switch). */
    LIMITED,
    READY,
}

data class ShellResult(val code: Int, val out: String, val err: String) {
    val ok get() = code == 0
}

/** Shizuku status and command runner (main process). */
@Singleton
class ShizukuManager @Inject constructor(@ApplicationContext private val context: Context) {
    private val _state = MutableStateFlow(ShizukuState.NOT_RUNNING)
    val state: StateFlow<ShizukuState> = _state

    @Volatile private var service: IShellService? = null
    @Volatile private var connected = CompletableDeferred<IShellService?>()
    private var started = false

    private val args by lazy {
        Shizuku.UserServiceArgs(ComponentName(context.packageName, ShellService::class.java.name))
            .tag("freeraven-shell")
            .processNameSuffix("shizuku")
            .daemon(false)
            .version(SERVICE_VERSION)
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder?) {
            val s = if (binder != null && binder.pingBinder()) IShellService.Stub.asInterface(binder) else null
            service = s
            connected.complete(s)
        }
        override fun onServiceDisconnected(name: ComponentName) {
            service = null
            connected = CompletableDeferred()
        }
    }

    // Kept as fields: Shizuku removes listeners by reference.
    private val received = Shizuku.OnBinderReceivedListener { refresh() }
    private val dead = Shizuku.OnBinderDeadListener { service = null; connected = CompletableDeferred(); refresh() }
    private val permission = Shizuku.OnRequestPermissionResultListener { _, _ -> refresh() }

    fun start() {
        if (started) return
        started = true
        Shizuku.addBinderReceivedListenerSticky(received)
        Shizuku.addBinderDeadListener(dead)
        Shizuku.addRequestPermissionResultListener(permission)
        refresh()
    }

    /** Re-reads the state in a fixed order (Shizuku's cached permission survives the binder dying). */
    fun refresh() {
        val before = _state.value
        _state.value = try {
            when {
                !installed() -> ShizukuState.NOT_INSTALLED
                !Shizuku.pingBinder() -> ShizukuState.NOT_RUNNING
                Shizuku.isPreV11() || Shizuku.getVersion() < 10 -> ShizukuState.TOO_OLD
                Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED ->
                    if (Shizuku.shouldShowRequestPermissionRationale()) ShizukuState.DENIED else ShizukuState.NO_PERMISSION
                Shizuku.getUid() != 0 && Shizuku.checkRemotePermission("android.permission.GRANT_RUNTIME_PERMISSIONS") != PackageManager.PERMISSION_GRANTED ->
                    ShizukuState.LIMITED
                else -> ShizukuState.READY
            }
        } catch (_: Throwable) {
            ShizukuState.NOT_RUNNING
        }
        if (_state.value != before) app.freeraven.core.data.log.AppLog.i("Shizuku", "State: ${before.name.lowercase()} -> ${_state.value.name.lowercase()}")
    }

    /** Commands can run (LIMITED may still refuse some; results are checked). */
    val usable: Boolean get() = _state.value == ShizukuState.READY || _state.value == ShizukuState.LIMITED

    fun requestPermission() = runCatching { Shizuku.requestPermission(REQUEST_CODE) }

    fun openManager(): Boolean = context.packageManager.getLaunchIntentForPackage(MANAGER)
        ?.let { runCatching { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess } ?: false

    private fun installed() = runCatching { context.packageManager.getPackageInfo(MANAGER, 0) }.isSuccess

    /** Runs [argv] as the shell user. Null if Shizuku is not usable or the service would not start. */
    suspend fun exec(argv: List<String>, timeoutMs: Long = 15_000): ShellResult? {
        refresh()
        if (!usable) return null
        val s = service ?: run {
            if (connected.isCompleted) connected = CompletableDeferred() // a previous attempt failed: start clean
            withContext(Dispatchers.Main) { runCatching { Shizuku.bindUserService(args, connection) } }
            withTimeoutOrNull(8_000) { connected.await() }
        } ?: run {
            connected = CompletableDeferred()
            return null
        }
        return withContext(Dispatchers.IO) {
            runCatching {
                val b = s.exec(argv.toTypedArray(), timeoutMs)
                ShellResult(b.getInt("code"), b.getString("out").orEmpty(), b.getString("err").orEmpty())
            }.getOrElse { ShellResult(-2, "", it.message ?: "The Shizuku service stopped") }
        }
    }

    companion object {
        const val MANAGER = "moe.shizuku.privileged.api"
        /** Bump when ShellService changes, so Shizuku restarts the old service. */
        private const val SERVICE_VERSION = 1
        private const val REQUEST_CODE = 4401
    }
}
