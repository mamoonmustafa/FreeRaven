package app.freeraven.assist

import android.app.assist.AssistStructure
import android.content.Context
import android.graphics.Bitmap
import android.text.InputType
import app.freeraven.core.data.log.AppLog
import app.freeraven.gallery.TextReader
import app.freeraven.orchestrator.ChatPhoto
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What was on screen when the power button opened the assistant (Phase 6, "What's on my screen"): the
 * screenshot and the screen's text that Android hands the assistant session. Kept for 2 minutes, used once.
 */
object ScreenContext {
    class Snapshot(val screenshot: Bitmap?, val text: String, val app: String?, val at: Long = System.currentTimeMillis())

    private val _snapshot = MutableStateFlow<Snapshot?>(null)
    val snapshot: StateFlow<Snapshot?> = _snapshot

    fun clear() { _snapshot.value?.screenshot?.recycle(); _snapshot.value = null }

    fun put(screenshot: Bitmap? = null, text: String? = null, app: String? = null) {
        val old = _snapshot.value
        _snapshot.value = Snapshot(screenshot ?: old?.screenshot, text ?: old?.text.orEmpty(), app ?: old?.app)
    }

    /** The snapshot if it is recent, removed so a later question doesn't reuse a stale screen. */
    fun take(): Snapshot? {
        val s = _snapshot.value ?: return null
        _snapshot.value = null
        return s.takeIf { System.currentTimeMillis() - it.at < 2 * 60_000 && (it.screenshot != null || it.text.isNotBlank()) }
    }

    private val ABOUT_SCREEN = listOf("on my screen", "on the screen", "this screen", "my screen say", "what am i looking at", "what is this", "what's this", "whats this", "explain this",
        "read this", "translate this", "summarize this", "summarise this", "what does this say", "what does this mean", "this page")

    /** "What's on my screen?", "Explain this", "Translate this"… */
    fun isAboutScreen(text: String): Boolean {
        val t = text.lowercase().replace('’', '\'')
        return ABOUT_SCREEN.any { it in t }
    }

    /** The readable text in an assist structure: labels, text and descriptions in order, never passwords. */
    fun textOf(structure: AssistStructure?): String {
        structure ?: return ""
        val lines = LinkedHashSet<String>()
        fun walk(n: AssistStructure.ViewNode?, depth: Int) {
            if (n == null || depth > 40 || lines.size > 300) return
            val v = n.inputType and InputType.TYPE_MASK_VARIATION
            val password = v == InputType.TYPE_TEXT_VARIATION_PASSWORD || v == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                v == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD || v == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            if (n.visibility == android.view.View.VISIBLE && !password) {
                listOfNotNull(n.text?.toString(), n.contentDescription?.toString())
                    .map { it.replace(Regex("\\s+"), " ").trim() }.filter { it.length > 1 }.forEach { lines += it.take(300) }
            }
            for (i in 0 until n.childCount) walk(n.getChildAt(i), depth + 1)
        }
        for (w in 0 until structure.windowNodeCount) walk(structure.getWindowNodeAt(w).rootViewNode, 0)
        return lines.joinToString("\n").take(4000)
    }
}

/** Saves a picture as a chat photo (at most 1024 px, JPEG) with the text read from it. */
@Singleton
class PhotoSaver @Inject constructor(@ApplicationContext private val context: Context, private val reader: TextReader) {
    suspend fun save(bitmap: Bitmap, knownText: String = ""): ChatPhoto = withContext(Dispatchers.IO) {
        val longest = maxOf(bitmap.width, bitmap.height)
        val scaled = if (longest > 1024) Bitmap.createScaledBitmap(bitmap, bitmap.width * 1024 / longest, bitmap.height * 1024 / longest, true) else bitmap
        try {
            val dir = File(context.filesDir, "chat-photos").apply { mkdirs() }
            val file = File(dir, "screen-${System.currentTimeMillis()}.jpg")
            file.outputStream().use { scaled.compress(Bitmap.CompressFormat.JPEG, 88, it) }
            // The app's own text (from Android) is exact; OCR covers what is drawn inside pictures.
            val ocr = runCatching { reader.read(scaled) }.getOrDefault("")
            val text = listOf(knownText, ocr).filter { it.isNotBlank() }.joinToString("\n").take(4000)
            AppLog.i("Screen", "Screenshot saved · ${text.length} characters of text")
            ChatPhoto(file.absolutePath, text)
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
    }
}
