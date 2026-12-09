package app.freeraven.share

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import app.freeraven.MainActivity
import app.freeraven.orchestrator.ChatService
import app.freeraven.orchestrator.TextAttachment
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** Something shared into FreeRaven from another app, waiting to become a chat draft. */
data class Shared(val text: String, val files: List<TextAttachment>)

@Singleton
class ShareInbox @Inject constructor() {
    /** A share that has not been turned into a chat yet. */
    val pending = MutableStateFlow<Shared?>(null)
    /** conversationId → draft for the chat screen to pick up once. */
    private val drafts = ConcurrentHashMap<String, Shared>()

    fun putDraft(conversationId: String, shared: Shared) { drafts[conversationId] = shared }
    fun takeDraft(conversationId: String): Shared? = drafts.remove(conversationId)
}

/**
 * Share target: text, links, text files and photos from any app's share sheet.
 * Reads everything right away (the read grant ends with this activity), hands it to the
 * main screen and closes. A photo becomes an example for photo search ("find photos like this").
 */
@AndroidEntryPoint
class ShareActivity : ComponentActivity() {
    @Inject lateinit var inbox: ShareInbox

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lifecycleScope.launch {
            val shared = withContext(Dispatchers.IO) { runCatching { read(intent) }.getOrNull() }
            if (shared == null || (shared.text.isBlank() && shared.files.isEmpty())) {
                Toast.makeText(this@ShareActivity, "FreeRaven can take text, links, text files and photos.", Toast.LENGTH_LONG).show()
            } else {
                inbox.pending.value = shared
                startActivity(Intent(this@ShareActivity, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            }
            finish()
        }
    }

    private fun read(intent: Intent): Shared {
        val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)?.trim()
        val body = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.trim()
        val text = listOfNotNull(subject?.takeIf { it.isNotEmpty() && body?.contains(it) != true }, body)
            .joinToString("\n").take(ChatService.MAX_ATTACHMENT_CHARS)
        val uris = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> emptyList()
        }
        // A shared photo: "find photos like this one" (gallery_search similar_to).
        uris.firstOrNull { contentResolver.getType(it)?.startsWith("image/") == true }?.let { image ->
            val name = saveExample(image) ?: return Shared(text, emptyList())
            return Shared(text.ifBlank { "Find photos like the one I shared." },
                listOf(TextAttachment("shared photo", "The user shared a photo saved as $name. To find similar photos, " +
                    "call gallery_search with similar_to=\"$name\".")))
        }
        val files = uris.take(5).mapNotNull { readText(it) }
        return Shared(text, files)
    }

    /** Saves a shared image as a small JPEG in FreeRaven's cache; old ones are removed. */
    private fun saveExample(uri: Uri): String? = runCatching {
        val dir = java.io.File(cacheDir, "shared").apply { mkdirs() }
        dir.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 7L * 24 * 3600 * 1000 }?.forEach { it.delete() }
        val bitmap = android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(contentResolver, uri)) { d, info, _ ->
            d.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
            val scale = 1024f / maxOf(info.size.width, info.size.height)
            if (scale < 1f) d.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1), (info.size.height * scale).toInt().coerceAtLeast(1))
        }
        val name = "shared-${java.util.UUID.randomUUID()}.jpg"
        java.io.File(dir, name).outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it) }
        bitmap.recycle()
        name
    }.getOrNull()

    /** A shared file, if it is text; binary files are skipped. */
    private fun readText(uri: Uri): TextAttachment? {
        val r = contentResolver
        if (r.getType(uri)?.startsWith("text/") == false) return null
        var name = "shared.txt"
        r.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) name = c.getString(0) ?: name }
        val bytes = r.openInputStream(uri)?.use { input ->
            val limit = ChatService.MAX_ATTACHMENT_CHARS * 4
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            while (out.size() < limit) {
                val n = input.read(buf, 0, minOf(buf.size, limit - out.size()))
                if (n < 0) break
                out.write(buf, 0, n)
            }
            out.toByteArray()
        } ?: return null
        if (bytes.take(4096).any { it == 0.toByte() }) return null
        val text = bytes.toString(Charsets.UTF_8)
        return TextAttachment(name, if (text.length > ChatService.MAX_ATTACHMENT_CHARS) text.take(ChatService.MAX_ATTACHMENT_CHARS) + "\n[…truncated]" else text)
    }
}
