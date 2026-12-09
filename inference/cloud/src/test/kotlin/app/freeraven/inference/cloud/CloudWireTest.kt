package app.freeraven.inference.cloud

import app.freeraven.core.model.chat.ChatEvent
import app.freeraven.core.model.chat.ChatTurn
import app.freeraven.core.model.chat.FinishReason
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class SseTest {
    @Test fun parsesEventsCommentsAndMultilineData() {
        val text = ": keep-alive\n\ndata: {\"a\":1}\n\nevent: x\ndata: line1\ndata: line2\n\ndata: [DONE]\n\n"
        assertEquals(listOf("{\"a\":1}", "line1\nline2", "[DONE]"), Sse.events(text.lineSequence()).toList())
    }

    @Test fun handlesCrlfAndMissingTrailingBlankLine() {
        assertEquals(listOf("x", "y"), Sse.events("data: x\r\n\r\ndata:y".lineSequence()).toList())
    }
}

class OpenAiWireTest {
    // Chunk shapes from the OpenAI Chat Completions streaming reference.
    private val first = """{"id":"chatcmpl-123","object":"chat.completion.chunk","created":1694268190,"model":"m","system_fingerprint":"fp","choices":[{"index":0,"delta":{"role":"assistant","content":""},"logprobs":null,"finish_reason":null}]}"""
    private val hello = """{"id":"chatcmpl-123","object":"chat.completion.chunk","created":1694268190,"model":"m","choices":[{"index":0,"delta":{"content":"Hello"},"logprobs":null,"finish_reason":null}]}"""
    private val last = """{"id":"chatcmpl-123","object":"chat.completion.chunk","created":1694268190,"model":"m","choices":[{"index":0,"delta":{},"logprobs":null,"finish_reason":"stop"}]}"""

    @Test fun parsesChunks() {
        assertEquals("", OpenAiWire.parseChunk(first)!!.text)
        assertEquals("Hello", OpenAiWire.parseChunk(hello)!!.text)
        assertEquals(FinishReason.STOP, OpenAiWire.parseChunk(last)!!.finish)
        assertNull(OpenAiWire.parseChunk("[DONE]"))
    }

    @Test fun reasoningOnlyChunkCountsAsThinking() {
        val d = OpenAiWire.parseChunk("""{"choices":[{"index":0,"delta":{"reasoning_content":"hmm"},"finish_reason":null}]}""")!!
        assertTrue(d.thinking)
    }

    @Test fun lengthAndFilter() {
        assertEquals(FinishReason.LENGTH, OpenAiWire.parseChunk("""{"choices":[{"delta":{},"finish_reason":"length"}]}""")!!.finish)
        assertEquals(FinishReason.REFUSED, OpenAiWire.parseChunk("""{"choices":[{"delta":{},"finish_reason":"content_filter"}]}""")!!.finish)
    }

    @Test fun inStreamErrorThrows() {
        try {
            OpenAiWire.parseChunk("""{"error":{"message":"quota exceeded"}}""")
            fail()
        } catch (e: CloudApiException) {
            assertTrue(e.message!!.contains("quota"))
        }
    }

    @Test fun models() {
        assertEquals(listOf("a", "b"), OpenAiWire.parseModels("""{"object":"list","data":[{"id":"b","object":"model"},{"id":"a","object":"model"}]}"""))
    }
}

class GeminiWireTest {
    @Test fun textAndFinish() {
        val d = GeminiWire.parseChunk("""{"candidates":[{"content":{"role":"model","parts":[{"text":"Hi "},{"text":"there"}]},"finishReason":"STOP","index":0}],"modelVersion":"x"}""")
        assertEquals("Hi there", d.text)
        assertEquals(FinishReason.STOP, d.finish)
    }

    @Test fun thoughtPartsAreHidden() {
        val d = GeminiWire.parseChunk("""{"candidates":[{"content":{"parts":[{"text":"reasoning","thought":true}]}}]}""")
        assertNull(d.text)
        assertTrue(d.thinking)
    }

    @Test fun blockedPromptAndSafetyFinish() {
        assertEquals(FinishReason.REFUSED, GeminiWire.parseChunk("""{"promptFeedback":{"blockReason":"SAFETY"}}""").finish)
        val s = GeminiWire.parseChunk("""{"candidates":[{"content":{"parts":[]},"finishReason":"SAFETY"}]}""")
        assertEquals(FinishReason.REFUSED, s.finish)
        assertEquals("SAFETY", s.finishDetail)
        assertEquals(FinishReason.LENGTH, GeminiWire.parseChunk("""{"candidates":[{"finishReason":"MAX_TOKENS"}]}""").finish)
    }

    @Test fun modelsFilteredToGenerateContent() {
        val page = GeminiWire.parseModels("""{"models":[
            {"name":"models/gemini-x","supportedGenerationMethods":["generateContent","countTokens"]},
            {"name":"models/embed-y","supportedGenerationMethods":["embedContent"]}],"nextPageToken":"t2"}""")
        assertEquals(listOf("gemini-x"), page.models)
        assertEquals("t2", page.nextPageToken)
    }
}

class EndpointPolicyTest {
    private fun ok(u: String) = EndpointPolicy.check(u) is EndpointPolicy.Result.Ok

    @Test fun httpsAlwaysAllowed() = assertTrue(ok("https://example.com/v1"))

    @Test fun httpOnlyOnLocalNetwork() {
        assertTrue(ok("http://192.168.1.20:11434/v1"))
        assertTrue(ok("http://10.0.0.5:1234/v1"))
        assertTrue(ok("http://172.20.1.1/v1"))
        assertTrue(ok("http://100.101.102.103:11434/v1")) // Tailscale
        assertTrue(ok("http://mypc.local:1234/v1"))
        assertTrue(ok("http://localhost:8080"))
        assertFalse(ok("http://example.com/v1"))
        assertFalse(ok("http://8.8.8.8/v1"))
        assertFalse(ok("http://172.32.0.1/v1"))
        assertFalse(ok("ftp://192.168.1.2"))
        assertFalse(ok("not a url"))
    }

    @Test fun trailingSlashRemoved() {
        assertEquals(EndpointPolicy.Result.Ok("https://x.io/v1"), EndpointPolicy.check(" https://x.io/v1/ "))
    }
}

class HttpClientsTest {
    private val server = MockWebServer()
    private val http = OkHttpClient()
    @Before fun start() = server.start()
    @After fun stop() = server.shutdown()

    private val turns = listOf(ChatTurn(ChatTurn.Role.USER, "hi"))

    @Test fun openAiStreamsTextAndSendsAuthAndHistory() = runTest {
        val sse = buildString {
            append("data: {\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":\"\"},\"finish_reason\":null}]}\n\n")
            append("data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"Hel\"},\"finish_reason\":null}]}\n\n")
            append("data: {\"choices\":[{\"index\":0,\"delta\":{\"content\":\"lo\"},\"finish_reason\":null}]}\n\n")
            append("data: {\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n")
            append("data: [DONE]\n\n")
        }
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(sse))
        val events = OpenAiCompatClient(http).stream(server.url("/v1").toString(), "sk-test", "m", "Be brief.", turns, "Test").toList()
        assertEquals("Hello", events.filterIsInstance<ChatEvent.Text>().joinToString("") { it.text })
        assertEquals(ChatEvent.Finished(FinishReason.STOP, null), events.last())
        val req = server.takeRequest()
        assertEquals("/v1/chat/completions", req.path)
        assertEquals("Bearer sk-test", req.getHeader("Authorization"))
        val body = req.body.readUtf8()
        assertTrue(body.contains("\"role\":\"system\"") && body.contains("\"stream\":true"))
    }

    @Test fun openAiHttpErrorBecomesReadableMessage() = runTest {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"message":"Incorrect API key provided"}}"""))
        try {
            OpenAiCompatClient(http).stream(server.url("/v1").toString(), "bad", "m", "", turns, "OpenAI").toList()
            fail()
        } catch (e: CloudApiException) {
            assertEquals(401, e.status)
            assertTrue(e.message!!.contains("rejected"))
            assertTrue(e.message!!.contains("Incorrect API key"))
        }
    }

    @Test fun geminiUsesSseKeyHeaderAndModelRole() = runTest {
        val sse = "data: {\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":[{\"text\":\"Hi\"}]}}]}\n\n" +
            "data: {\"candidates\":[{\"content\":{\"role\":\"model\",\"parts\":[{\"text\":\"!\"}]},\"finishReason\":\"STOP\"}]}\n\n"
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(sse))
        val history = listOf(ChatTurn(ChatTurn.Role.USER, "a"), ChatTurn(ChatTurn.Role.ASSISTANT, "b"), ChatTurn(ChatTurn.Role.USER, "c"))
        val events = GeminiClient(http, server.url("/v1beta").toString().trimEnd('/')).stream("g-key", "gemini-x", "sys", history).toList()
        assertEquals("Hi!", events.filterIsInstance<ChatEvent.Text>().joinToString("") { it.text })
        val req = server.takeRequest()
        assertEquals("/v1beta/models/gemini-x:streamGenerateContent?alt=sse", req.path)
        assertEquals("g-key", req.getHeader("x-goog-api-key"))
        val body = req.body.readUtf8()
        assertTrue(body.contains("\"role\":\"model\"") && body.contains("systemInstruction"))
    }

    @Test fun geminiFallsBackToJsonArray() = runTest {
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json")
            .setBody("""[{"candidates":[{"content":{"parts":[{"text":"A"}]}}]},{"candidates":[{"content":{"parts":[{"text":"B"}]},"finishReason":"STOP"}]}]"""))
        val events = GeminiClient(http, server.url("/v1beta").toString().trimEnd('/')).stream("k", "m", "", turns).toList()
        assertEquals("AB", events.filterIsInstance<ChatEvent.Text>().joinToString("") { it.text })
    }

    @Test fun geminiModelsPaginate() = runTest {
        server.enqueue(MockResponse().setBody("""{"models":[{"name":"models/a","supportedGenerationMethods":["generateContent"]}],"nextPageToken":"p2"}"""))
        server.enqueue(MockResponse().setBody("""{"models":[{"name":"models/b","supportedGenerationMethods":["generateContent"]}]}"""))
        val models = GeminiClient(http, server.url("/v1beta").toString().trimEnd('/')).listModels("k")
        assertEquals(listOf("a", "b"), models)
        server.takeRequest()
        assertTrue(server.takeRequest().path!!.contains("pageToken=p2"))
    }
}
