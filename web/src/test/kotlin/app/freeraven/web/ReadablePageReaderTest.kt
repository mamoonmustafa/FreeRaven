package app.freeraven.web

import app.freeraven.web.read.TextChunker
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class ReadablePageReaderTest {
    private lateinit var server: MockWebServer
    private val reader = ReadablePageReader(testHttp)

    @Before fun setUp() { server = MockWebServer().apply { start() } }
    @After fun tearDown() = server.shutdown()

    private fun html(body: String, type: String = "text/html; charset=utf-8") =
        MockResponse().setHeader("Content-Type", type).setBody(body)

    private suspend fun expectReadError(block: suspend () -> Unit): PageReadException {
        try {
            block()
        } catch (e: PageReadException) {
            return e
        }
        fail("expected PageReadException")
        throw AssertionError()
    }

    @Test fun `extracts article text without page chrome`() = runTest {
        server.enqueue(html(resource("pages/article.html")))
        val page = reader.read(server.url("/ravens").toString())
        assertEquals("How Ravens Solve Puzzles | Bird Notes", page.title)
        assertTrue(page.untrusted)
        assertEquals(server.url("/ravens").toString(), page.url)
        for (bad in listOf("SCRIPT", "HEADER", "NAV", "ASIDE", "FORM", "FOOTER")) {
            assertFalse("$bad leaked:\n${page.text}", page.text.contains("${bad}_SHOULD_NOT_APPEAR"))
        }
        val paragraphs = page.text.split("\n\n")
        assertEquals("How Ravens Solve Puzzles", paragraphs[0])
        assertTrue(paragraphs[1].startsWith("Ravens are among the most intelligent birds."))
        assertEquals(
            "In one study, ravens chose a tool they would need only later, passing up an immediate small reward.\nThis line follows a line break.",
            paragraphs[2],
        )
        assertTrue(page.text.contains("Tools\n\n- Sticks for reaching food\n\n- Stones for dropping"))
        assertEquals(listOf(page.text), page.chunks)
    }

    @Test fun `picks the densest block when there is no article or main`() = runTest {
        server.enqueue(html(resource("pages/div_soup.html")))
        val page = reader.read(server.url("/").toString())
        assertTrue(page.text.startsWith("The densest block of text"))
        assertFalse(page.text.contains("Link one"))
        assertFalse(page.text.contains("RELATED_SHORT"))
        assertEquals(3, page.text.split("\n\n").size)
    }

    @Test fun `truncates to maxChars and chunks at paragraph boundaries`() = runTest {
        val paras = List(40) { i -> "Paragraph $i " + "word ".repeat(60).trim() + "." }
        server.enqueue(html("<html><head><title>Long</title></head><body><main>${paras.joinToString("") { "<p>$it</p>" }}</main></body></html>"))
        val page = reader.read(server.url("/long").toString(), maxChars = 9_000)
        assertTrue(page.text.length <= 9_000)
        assertTrue(page.text.length > 8_000)
        assertTrue(page.chunks.size >= 5)
        page.chunks.forEach { assertTrue("chunk ${it.length}", it.length <= TextChunker.DEFAULT_CHUNK_CHARS) }
        // Chunks end on whole paragraphs and reassemble to the text.
        page.chunks.forEach { assertTrue(it.trimEnd().endsWith(".")) }
        assertEquals(page.text, page.chunks.joinToString("\n\n"))
    }

    @Test fun `plain text is accepted`() = runTest {
        server.enqueue(html("First paragraph\nstill first.\n\n\n\nSecond   paragraph.", "text/plain"))
        val page = reader.read(server.url("/notes.txt").toString())
        assertEquals("First paragraph\nstill first.\n\nSecond paragraph.", page.text)
        assertTrue(page.title.endsWith("/notes.txt"))
    }

    @Test fun `follows redirects and reports final url`() = runTest {
        server.enqueue(MockResponse().setResponseCode(301).setHeader("Location", "/final"))
        server.enqueue(html(resource("pages/article.html")))
        val page = reader.read(server.url("/start").toString())
        assertEquals(server.url("/final").toString(), page.url)
    }

    @Test fun `detects charset from meta tag`() = runTest {
        val body = "<html><head><meta charset=\"windows-1252\"><title>Café</title></head><body><main><p>" +
            "Café crème brûlée. ".repeat(20) + "</p></main></body></html>"
        server.enqueue(MockResponse().setHeader("Content-Type", "text/html").setBody(Buffer().write(body.toByteArray(Charsets.ISO_8859_1))))
        val page = reader.read(server.url("/").toString())
        assertEquals("Café", page.title)
        assertTrue(page.text.startsWith("Café crème brûlée."))
    }

    @Test fun `rejects pdf, images and other types`() = runTest {
        server.enqueue(html("%PDF-1.7", "application/pdf"))
        assertEquals("PDF pages are not supported yet", expectReadError { reader.read(server.url("/a.pdf").toString()) }.message)
        server.enqueue(html("GIF89a", "image/gif"))
        assertTrue(expectReadError { reader.read(server.url("/a.gif").toString()) }.message!!.contains("Images"))
        server.enqueue(html("{}", "application/json"))
        assertTrue(expectReadError { reader.read(server.url("/a.json").toString()) }.message!!.contains("application/json"))
    }

    @Test fun `http errors, bad urls and empty pages are reported`() = runTest {
        server.enqueue(MockResponse().setResponseCode(404))
        val e = expectReadError { reader.read(server.url("/missing").toString()) }
        assertTrue(e.message!!.contains("404"))
        assertEquals(server.url("/missing").toString(), e.url)

        assertTrue(expectReadError { reader.read("file:///etc/passwd") }.message!!.contains("http"))

        server.enqueue(html("<html><head><title>App</title><script>render()</script></head><body><div id=root></div></body></html>"))
        assertTrue(expectReadError { reader.read(server.url("/spa").toString()) }.message!!.contains("No readable text"))
    }

    @Test fun `downloads at most 5 MB`() = runTest {
        val line = "x".repeat(99) + "\n"
        val big = line.repeat(60_000) // 6,000,000 bytes
        server.enqueue(html(big, "text/plain"))
        val page = reader.read(server.url("/big.txt").toString(), maxChars = Int.MAX_VALUE)
        assertTrue(page.text.length <= ReadablePageReader.MAX_BYTES)
        assertTrue(page.text.length > 5_000_000)
    }
}

class TextChunkerTest {
    @Test fun `long paragraph is split under the limit`() {
        val para = (1..800).joinToString(" ") { "word$it." } // ~6,800 chars, one paragraph
        val chunks = TextChunker.chunk("Intro.\n\n$para\n\nOutro.")
        assertTrue(chunks.size >= 5)
        chunks.forEach { assertTrue(it.length <= 2_000) }
        assertEquals("Intro.", chunks.first())
        assertEquals("Outro.", chunks.last())
        assertEquals(para, chunks.drop(1).dropLast(1).joinToString(" "))
    }

    @Test fun `small paragraphs are packed together`() {
        val text = List(10) { "p$it " + "a".repeat(300) }.joinToString("\n\n")
        val chunks = TextChunker.chunk(text)
        assertEquals(2, chunks.size)
        assertEquals(text, chunks.joinToString("\n\n"))
    }

    @Test fun `truncate prefers paragraph breaks`() {
        val text = "a".repeat(90) + "\n\n" + "b".repeat(50)
        assertEquals("a".repeat(90), TextChunker.truncate(text, 100))
        assertEquals("short", TextChunker.truncate("short", 100))
        assertEquals(10, TextChunker.truncate("x".repeat(50), 10).length)
    }
}
