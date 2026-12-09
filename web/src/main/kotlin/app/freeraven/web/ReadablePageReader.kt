package app.freeraven.web

import app.freeraven.web.internal.USER_AGENT
import app.freeraven.web.internal.await
import app.freeraven.web.internal.readBodyCapped
import app.freeraven.web.internal.withCallTimeout
import app.freeraven.web.read.ReadableExtractor
import app.freeraven.web.read.TextChunker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import java.io.ByteArrayInputStream
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Downloads a page (HTML or plain text only; at most the first [MAX_BYTES] are read)
 * and returns its main readable text, truncated to `maxChars` and split into
 * ~[TextChunker.DEFAULT_CHUNK_CHARS]-char chunks at paragraph boundaries.
 * [PageContent.url] is the final URL after redirects. The text is always untrusted.
 */
@Singleton
class ReadablePageReader @Inject constructor(http: OkHttpClient) : PageReader {

    private val http = http.withCallTimeout(30)

    override suspend fun read(url: String, maxChars: Int): PageContent = withContext(Dispatchers.IO) {
        val target = url.trim().toHttpUrlOrNull()
            ?: throw PageReadException("Only http:// and https:// pages can be read", url)
        val request = Request.Builder().url(target)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "text/html,application/xhtml+xml,text/plain;q=0.9,*/*;q=0.1")
            .build()
        try {
            http.await(request).use { resp ->
                if (!resp.isSuccessful) throw PageReadException("The page returned HTTP ${resp.code}", url)
                val mediaType = resp.body?.contentType()
                val html = isHtml(mediaType, url)
                // Pages over the cap are not rejected: only the first MAX_BYTES are parsed.
                val (bytes, _) = resp.readBodyCapped(MAX_BYTES)
                if (bytes.isEmpty()) throw PageReadException("The page is empty", url)
                toContent(resp.request.url.toString(), bytes, mediaType, html, maxChars, url)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: PageReadException) {
            throw e
        } catch (e: IOException) {
            throw PageReadException("Could not load the page (${e.message ?: e.javaClass.simpleName})", url, e)
        }
    }

    /** True for HTML, false for plain text; throws for everything else. */
    private fun isHtml(mediaType: MediaType?, url: String): Boolean {
        val t = mediaType?.type?.lowercase() ?: return true // no Content-Type: let the HTML parser try
        val s = mediaType.subtype.lowercase()
        return when {
            t == "text" && s == "html" -> true
            t == "application" && s == "xhtml+xml" -> true
            t == "text" && s == "plain" -> false
            s == "pdf" -> throw PageReadException("PDF pages are not supported yet", url)
            t == "image" -> throw PageReadException("Images are not supported by the page reader", url)
            t == "audio" || t == "video" -> throw PageReadException("Audio and video are not supported by the page reader", url)
            else -> throw PageReadException("Unsupported content type $t/$s; only HTML and plain-text pages can be read", url)
        }
    }

    private fun toContent(
        finalUrl: String,
        bytes: ByteArray,
        mediaType: MediaType?,
        html: Boolean,
        maxChars: Int,
        requestedUrl: String,
    ): PageContent {
        val charset = mediaType?.charset()
        val (title, fullText) = if (html) {
            // null charset → jsoup detects it from the BOM / <meta charset>.
            val doc = Jsoup.parse(ByteArrayInputStream(bytes), charset?.name(), finalUrl)
            ReadableExtractor.extract(doc).let { it.title to it.text }
        } else {
            "" to ReadableExtractor.plain(String(bytes, charset ?: Charsets.UTF_8))
        }
        if (fullText.isBlank()) {
            throw PageReadException("No readable text found on this page (it may need JavaScript)", requestedUrl)
        }
        val text = TextChunker.truncate(fullText, maxChars.coerceAtLeast(1))
        return PageContent(
            url = finalUrl,
            title = title.ifBlank { fallbackTitle(finalUrl) },
            text = text,
            chunks = TextChunker.chunk(text),
            untrusted = true,
        )
    }

    private fun fallbackTitle(url: String): String {
        val u = url.toHttpUrlOrNull() ?: return url
        return u.host + u.encodedPath.takeIf { it != "/" }.orEmpty()
    }

    companion object {
        const val MAX_BYTES = 5L * 1024 * 1024
    }
}
