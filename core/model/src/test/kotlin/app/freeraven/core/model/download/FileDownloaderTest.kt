package app.freeraven.core.model.download

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.security.MessageDigest
import kotlin.random.Random

class FileDownloaderTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()
    private val data = Random(42).nextBytes(300_000)
    private val sha = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
    private val downloader = FileDownloader(OkHttpClient())

    @Before fun start() = server.start()
    @After fun stop() = server.shutdown()

    private fun body(bytes: ByteArray) = Buffer().write(bytes)

    @Test fun freshDownloadIsVerifiedAndRenamed() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(body(data)))
        val target = tmp.root.resolve("m/model.gguf")
        downloader.download(server.url("/f").toString(), target, data.size.toLong(), sha)
        assertArrayEquals(data, target.readBytes())
        assertFalse(target.resolveSibling("model.gguf.part").exists())
        assertNull(server.takeRequest().getHeader("Range"))
    }

    @Test fun resumesWithRangeWhenServerReturns206() = runTest {
        val target = tmp.root.resolve("model.gguf")
        target.resolveSibling("model.gguf.part").writeBytes(data.copyOfRange(0, 100_000))
        server.enqueue(MockResponse().setResponseCode(206).setBody(body(data.copyOfRange(100_000, data.size))))
        downloader.download(server.url("/f").toString(), target, data.size.toLong(), sha)
        assertEquals("bytes=100000-", server.takeRequest().getHeader("Range"))
        assertArrayEquals(data, target.readBytes())
    }

    @Test fun restartsWhenServerIgnoresRange() = runTest {
        val target = tmp.root.resolve("model.gguf")
        target.resolveSibling("model.gguf.part").writeBytes(ByteArray(50_000) { 7 })
        server.enqueue(MockResponse().setResponseCode(200).setBody(body(data)))
        downloader.download(server.url("/f").toString(), target, data.size.toLong(), sha)
        assertArrayEquals(data, target.readBytes())
    }

    @Test fun checksumMismatchDeletesPartialAndFails() = runTest {
        val target = tmp.root.resolve("model.gguf")
        val corrupt = data.copyOf().also { it[10] = (it[10] + 1).toByte() }
        server.enqueue(MockResponse().setResponseCode(200).setBody(body(corrupt)))
        try {
            downloader.download(server.url("/f").toString(), target, data.size.toLong(), sha)
            fail("expected checksum failure")
        } catch (e: DownloadException) {
            assertFalse(e.retryable)
            assertTrue(e.message!!.contains("Checksum"))
        }
        assertFalse(target.exists())
        assertFalse(target.resolveSibling("model.gguf.part").exists())
    }

    @Test fun fileWithoutChecksumIsCheckedBySize() = runTest {
        val target = tmp.root.resolve("tokenizer.json")
        server.enqueue(MockResponse().setResponseCode(200).setBody(body(data.copyOfRange(0, 1000))))
        downloader.download(server.url("/f").toString(), target, 1000, null)
        assertEquals(1000, target.length())
    }

    @Test fun truncatedBodyIsRetryableAndKeepsPartial() = runTest {
        val target = tmp.root.resolve("model.gguf")
        server.enqueue(MockResponse().setResponseCode(200).setBody(body(data.copyOfRange(0, 120_000))))
        try {
            downloader.download(server.url("/f").toString(), target, data.size.toLong(), sha)
            fail("expected incomplete download")
        } catch (e: DownloadException) {
            assertTrue(e.retryable)
        }
        assertEquals(120_000, target.resolveSibling("model.gguf.part").length())
    }

    @Test fun serverErrorIsRetryableClientErrorIsNot() = runTest {
        val target = tmp.root.resolve("model.gguf")
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(MockResponse().setResponseCode(404))
        val e1 = runCatching { downloader.download(server.url("/f").toString(), target, 10, null) }.exceptionOrNull() as DownloadException
        val e2 = runCatching { downloader.download(server.url("/f").toString(), target, 10, null) }.exceptionOrNull() as DownloadException
        assertTrue(e1.retryable)
        assertFalse(e2.retryable)
    }

    @Test fun progressIsReported() = runTest {
        val big = Random(1).nextBytes(9_000_000)
        val bigSha = MessageDigest.getInstance("SHA-256").digest(big).joinToString("") { "%02x".format(it) }
        server.enqueue(MockResponse().setResponseCode(200).setBody(body(big)))
        val seen = mutableListOf<Long>()
        downloader.download(server.url("/f").toString(), tmp.root.resolve("b.gguf"), big.size.toLong(), bigSha) { seen += it }
        assertTrue(seen.size >= 2)
        assertEquals(big.size.toLong(), seen.last())
    }
}
