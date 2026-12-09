package app.freeraven.core.model.download

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest

class DownloadException(message: String, val retryable: Boolean) : IOException(message)

/**
 * Downloads one file with resume and verification.
 *
 * Bytes go to `<target>.part`. If a partial file exists, the request asks for
 * the rest with an HTTP Range header (Hugging Face's CDN answers 206); a server
 * that ignores the range (200) restarts from zero. After the last byte the size
 * and, when known, the SHA-256 of the whole file are checked; only then is the
 * file renamed into place. Hashing happens after completion, so a resumed file
 * is verified exactly like a fresh one.
 */
class FileDownloader(private val http: OkHttpClient) {

    /**
     * @param onProgress called with bytes of this file on disk so far.
     * @return the finished file.
     */
    suspend fun download(
        url: String,
        target: File,
        expectedSize: Long,
        expectedSha256: String?,
        onProgress: suspend (Long) -> Unit = {},
    ): File {
        if (target.exists() && target.length() == expectedSize) return target
        target.parentFile?.mkdirs()
        val part = File(target.path + ".part")
        var have = if (part.exists()) part.length() else 0L
        if (have > expectedSize) {
            part.delete()
            have = 0
        }

        if (have < expectedSize) {
            val req = Request.Builder().url(url).apply {
                if (have > 0) header("Range", "bytes=$have-")
            }.build()
            http.newCall(req).execute().use { resp ->
                val append = when (resp.code) {
                    206 -> true
                    200 -> false // range ignored: start over
                    416 -> true  // nothing left to send
                    in 500..599, 408, 429 -> throw DownloadException("Server error ${resp.code}", retryable = true)
                    else -> throw DownloadException("Download failed: HTTP ${resp.code}", retryable = false)
                }
                if (resp.code == 416) return@use
                if (!append) have = 0
                val body = resp.body ?: throw DownloadException("Empty response", retryable = true)
                FileOutputStream(part, append).use { out ->
                    body.byteStream().use { input ->
                        val buf = ByteArray(256 * 1024)
                        var sinceReport = 0L
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            have += n
                            sinceReport += n
                            if (sinceReport >= 4L * 1024 * 1024) {
                                sinceReport = 0
                                onProgress(have)
                            }
                        }
                    }
                }
            }
        }

        val size = part.length()
        onProgress(size)
        if (size != expectedSize) {
            if (size > expectedSize) part.delete()
            throw DownloadException("Incomplete download ($size of $expectedSize bytes)", retryable = size < expectedSize)
        }
        if (expectedSha256 != null) {
            val actual = sha256(part)
            if (!actual.equals(expectedSha256, ignoreCase = true)) {
                part.delete()
                throw DownloadException("Checksum mismatch: the file was corrupted or changed on the server", retryable = false)
            }
        }
        if (target.exists()) target.delete()
        if (!part.renameTo(target)) throw DownloadException("Could not save ${target.name}", retryable = false)
        return target
    }

    companion object {
        fun sha256(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(1 shl 20)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
