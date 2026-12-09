package app.freeraven.web

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.io.FileOutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Renders a page in an off-screen (never attached) WebView and saves the first
 * screen as a JPEG under `cacheDir/web-shots/`.
 *
 * Captures a viewport of `widthPx` × `widthPx * 16 / 9` (portrait phone screen),
 * not the whole document: full-page capture needs the process-wide
 * `WebView.enableSlowWholeDocumentDraw()`, which would slow every WebView in the app.
 *
 * UNTESTED: needs a real device/emulator; it only compiles in this module's JVM build.
 */
@Singleton
class WebViewScreenshotter @Inject constructor(
    @ApplicationContext private val context: Context,
) : PageScreenshotter {

    override suspend fun capture(url: String, widthPx: Int): File {
        if (url.trim().toHttpUrlOrNull() == null) throw PageReadException("Only http:// and https:// pages can be captured", url)
        val width = widthPx.coerceIn(320, 2160)
        val height = width * 16 / 9
        val bitmap = try {
            withTimeout(TIMEOUT_MS) { withContext(Dispatchers.Main) { render(url.trim(), width, height) } }
        } catch (e: TimeoutCancellationException) {
            throw PageReadException("The page took too long to load (over ${TIMEOUT_MS / 1000} s)", url, e)
        }
        return withContext(Dispatchers.IO) {
            try {
                save(bitmap)
            } finally {
                bitmap.recycle()
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun render(url: String, width: Int, height: Int): Bitmap {
        val loaded = CompletableDeferred<Unit>()
        val webView = WebView(context)
        try {
            webView.settings.apply {
                javaScriptEnabled = true // most pages render nothing useful without it
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                setGeolocationEnabled(false)
                mediaPlaybackRequiresUserGesture = true
                javaScriptCanOpenWindowsAutomatically = false
                setSupportMultipleWindows(false)
                cacheMode = WebSettings.LOAD_DEFAULT
                loadWithOverviewMode = true
                useWideViewPort = true
                // Keep the engine tokens (sites need them) but drop device model and build,
                // like Chrome's reduced user agent.
                userAgentString = userAgentString.replace(Regex("\\(Linux; Android [^)]*\\)"), "(Linux; Android 10; K; wv)") + " FreeRaven/0.2"
            }
            webView.setBackgroundColor(Color.WHITE)
            webView.webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String?) {
                    loaded.complete(Unit)
                }

                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                    if (request.isForMainFrame) {
                        loaded.completeExceptionally(PageReadException("Could not load the page (${error.description})", url))
                    }
                }

                // Only http(s) navigation inside the WebView; no intents, files or custom schemes.
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                    request.url.scheme?.lowercase() !in setOf("http", "https")
            }
            layout(webView, width, height)
            webView.loadUrl(url)
            loaded.await()
            delay(SETTLE_MS) // late layout, web fonts, lazy images
            layout(webView, width, height)
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.WHITE)
            webView.draw(canvas)
            // A WebView that is not on screen may paint nothing: never hand back a blank picture.
            if (isBlank(bitmap)) {
                bitmap.recycle()
                throw IllegalStateException("The page could not be rendered as a picture. Use web_read for its text.")
            }
            return bitmap
        } finally {
            webView.stopLoading()
            webView.destroy()
        }
    }

    private fun layout(view: WebView, width: Int, height: Int) {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, width, height)
    }

    private fun save(bitmap: Bitmap): File {
        val dir = File(context.cacheDir, DIR).apply { mkdirs() }
        prune(dir)
        val file = File(dir, "shot-${System.currentTimeMillis()}.jpg")
        FileOutputStream(file).use { out ->
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) {
                throw PageReadException("Could not save the screenshot", file.path)
            }
        }
        return file
    }

    /** Keeps the cache folder small: only the newest [KEEP_FILES] shots survive. */
    private fun prune(dir: File) {
        dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(KEEP_FILES - 1)?.forEach { it.delete() }
    }

    companion object {
        const val DIR = "web-shots"
        const val TIMEOUT_MS = 20_000L
        const val SETTLE_MS = 1_500L
        private const val JPEG_QUALITY = 85
        private const val KEEP_FILES = 20
    }
}

/** True if a 24 x 24 grid of samples is all one colour (an empty render). */
internal fun isBlank(b: Bitmap): Boolean {
    val first = b.getPixel(0, 0)
    for (i in 0 until 24) for (j in 0 until 24) {
        if (b.getPixel((b.width - 1) * i / 23, (b.height - 1) * j / 23) != first) return false
    }
    return true
}
