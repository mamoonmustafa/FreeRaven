package app.freeraven.core.data.log

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * FreeRaven's own log (Settings → Logs): every step and every error, kept on the phone so the
 * user can copy or share it when something does not work.
 *
 * Privacy: log what happened, sizes and timings, never the text of the user's messages or
 * the model's replies. Entries survive crashes and restarts (one file, trimmed to [MAX]).
 */
object AppLog {
    enum class Level { DEBUG, INFO, WARN, ERROR }

    data class Entry(val time: Long, val level: Level, val tag: String, val message: String)

    const val MAX = 3000
    private const val FILE_LIMIT = 1_500_000L

    private val lock = Any()
    private val buffer = ArrayDeque<Entry>(MAX)
    private val _entries = MutableStateFlow<List<Entry>>(emptyList())
    val entries: StateFlow<List<Entry>> = _entries

    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "applog").apply { isDaemon = true } }
    @Volatile private var file: File? = null

    /** Call once from Application.onCreate: loads the previous runs' entries. */
    fun init(context: Context) {
        val f = File(File(context.filesDir, "logs").apply { mkdirs() }, "app.log")
        file = f
        val previous = runCatching { if (f.exists()) f.readLines().mapNotNull(::parse) else emptyList() }.getOrDefault(emptyList())
        synchronized(lock) {
            buffer.clear()
            previous.takeLast(MAX).forEach { buffer.addLast(it) }
            _entries.value = buffer.toList()
        }
        writer.execute { if (f.length() > FILE_LIMIT) rewrite(f) }
    }

    fun d(tag: String, message: String) = add(Level.DEBUG, tag, message, null)
    fun i(tag: String, message: String) = add(Level.INFO, tag, message, null)
    fun w(tag: String, message: String, error: Throwable? = null) = add(Level.WARN, tag, message, error)
    fun e(tag: String, message: String, error: Throwable? = null) = add(Level.ERROR, tag, message, error)

    /** Marks where a new app start begins. */
    fun session(info: String) = add(Level.INFO, "App", "──── App started · $info ────", null)

    private fun add(level: Level, tag: String, message: String, error: Throwable?) {
        val text = if (error == null) message else "$message — ${error.javaClass.simpleName}: ${error.message ?: ""}" +
            error.stackTrace.take(4).joinToString("") { "\n    at $it" } +
            generateSequence(error.cause) { it.cause }.take(3).joinToString("") { c ->
                "\n  caused by ${c.javaClass.simpleName}: ${c.message ?: ""}" + c.stackTrace.take(2).joinToString("") { "\n    at $it" }
            }
        val entry = Entry(System.currentTimeMillis(), level, tag, text.take(4000))
        // Also to logcat (not available in desktop unit tests, hence runCatching).
        runCatching {
            when (level) {
                Level.DEBUG -> Log.d("FreeRaven/$tag", text)
                Level.INFO -> Log.i("FreeRaven/$tag", text)
                Level.WARN -> Log.w("FreeRaven/$tag", text)
                Level.ERROR -> Log.e("FreeRaven/$tag", text)
            }
        }
        synchronized(lock) {
            if (buffer.size >= MAX) buffer.removeFirst()
            buffer.addLast(entry)
            _entries.value = buffer.toList()
        }
        val f = file ?: return
        writer.execute { runCatching { f.appendText(format(entry) + "\n") } }
    }

    /** The most useful message of an error: its own, or its first cause's. */
    fun reason(e: Throwable): String =
        generateSequence(e) { it.cause }.firstNotNullOfOrNull { it.message?.takeIf { m -> m.isNotBlank() } } ?: e.javaClass.simpleName

    fun clear() {
        synchronized(lock) {
            buffer.clear()
            _entries.value = emptyList()
        }
        val f = file ?: return
        writer.execute { runCatching { f.writeText("") } }
    }

    private val time = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    /** Human-readable text for copying and sharing. */
    fun render(entries: List<Entry>): String = entries.joinToString("\n") { e ->
        "${synchronized(time) { time.format(Date(e.time)) }} ${e.level.name.first()} ${e.tag}: ${e.message}"
    }

    // File format: time<TAB>LEVEL<TAB>tag<TAB>message, with newlines in the message escaped.
    private fun format(e: Entry) = "${e.time}\t${e.level}\t${e.tag}\t${e.message.replace("\\", "\\\\").replace("\n", "\\n")}"

    private fun parse(line: String): Entry? {
        val p = line.split('\t', limit = 4)
        if (p.size < 4) return null
        val level = runCatching { Level.valueOf(p[1]) }.getOrNull() ?: return null
        val msg = StringBuilder()
        var i = 0
        val s = p[3]
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                msg.append(if (s[i + 1] == 'n') '\n' else s[i + 1]); i += 2
            } else { msg.append(c); i++ }
        }
        return Entry(p[0].toLongOrNull() ?: return null, level, p[2], msg.toString())
    }

    private fun rewrite(f: File) {
        val keep = synchronized(lock) { buffer.toList() }
        runCatching { f.writeText(keep.joinToString("") { format(it) + "\n" }) }
    }
}
