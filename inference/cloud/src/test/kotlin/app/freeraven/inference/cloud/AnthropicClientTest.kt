package app.freeraven.inference.cloud

import app.freeraven.core.model.chat.ChatEvent
import app.freeraven.core.model.chat.ChatTurn
import app.freeraven.core.model.chat.FinishReason
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Runs the real Anthropic Java SDK against a local server, so the SDK's JSON
 * stack (Jackson, kotlin-reflect) and our event handling are exercised on the JVM.
 * Event shapes follow the Messages streaming reference.
 */
class AnthropicClientTest {
    private val server = MockWebServer()
    @Before fun start() = server.start()
    @After fun stop() = server.shutdown()

    private fun sse(vararg events: Pair<String, String>) = events.joinToString("") { (e, d) -> "event: $e\ndata: $d\n\n" }

    private val messageStart = "message_start" to """{"type":"message_start","message":{"id":"msg_1","type":"message","role":"assistant","content":[],"model":"claude-opus-5-5","stop_reason":null,"stop_sequence":null,"usage":{"input_tokens":5,"output_tokens":1}}}"""

    private val refusedAfterFallbackStream = sse(
        messageStart,
        "content_block_start" to """{"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":"","signature":""}}""",
        "content_block_delta" to """{"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"Let me think"}}""",
        "content_block_stop" to """{"type":"content_block_stop","index":0}""",
        "content_block_start" to """{"type":"content_block_start","index":1,"content_block":{"type":"text","text":""}}""",
        "content_block_delta" to """{"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"Hel"}}""",
        "content_block_delta" to """{"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"lo"}}""",
        "content_block_stop" to """{"type":"content_block_stop","index":1}""",
        "content_block_start" to """{"type":"content_block_start","index":2,"content_block":{"type":"fallback","from":{"model":"claude-opus-5-5"},"to":{"model":"claude-opus-4-8"}}}""",
        "content_block_stop" to """{"type":"content_block_stop","index":2}""",
        "message_delta" to """{"type":"message_delta","delta":{"stop_reason":"refusal","stop_sequence":null},"usage":{"output_tokens":12}}""",
        "message_stop" to """{"type":"message_stop"}""",
    )

    private fun client() = AnthropicClientWrapper(server.url("/").toString().trimEnd('/'))
    private val turns = listOf(ChatTurn(ChatTurn.Role.USER, "hi"))

    @Test fun streamsTextThinkingAndRefusalThroughTheSdk() = runTest {
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(refusedAfterFallbackStream))
        val events = client().stream("sk-ant-test", "claude-opus-5-5", null, "Be brief.", turns).toList()

        assertEquals("Hello", events.filterIsInstance<ChatEvent.Text>().joinToString("") { it.text })
        assertEquals(listOf(true, false), events.filterIsInstance<ChatEvent.Thinking>().map { it.active })
        assertEquals(FinishReason.REFUSED, (events.last() as ChatEvent.Finished).reason)

        val req = server.takeRequest()
        assertEquals("/v1/messages", req.path)
        // The SDK sends the key either as x-api-key or as a Bearer token, depending on its version.
        assertTrue(req.getHeader("x-api-key") == "sk-ant-test" || req.getHeader("Authorization") == "Bearer sk-ant-test")
        assertTrue(req.getHeader("anthropic-beta").orEmpty().contains("server-side-fallback-2026-07-01"))
        val body = req.body.readUtf8()
        assertTrue(body, body.contains("\"fallbacks\":\"default\""))
        assertTrue(body.contains("\"stream\":true"))
        assertTrue(body.contains("\"system\":\"Be brief.\""))
        assertFalse(body.contains("temperature"))
    }

    @Test fun modelsWithoutServerSideFallbackDoNotSendIt() = runTest {
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(sse(
            messageStart,
            "content_block_start" to """{"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}""",
            "content_block_delta" to """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Hi"}}""",
            "content_block_stop" to """{"type":"content_block_stop","index":0}""",
            "message_delta" to """{"type":"message_delta","delta":{"stop_reason":"end_turn","stop_sequence":null},"usage":{"output_tokens":2}}""",
            "message_stop" to """{"type":"message_stop"}""",
        )))
        val events = client().stream("k", "claude-haiku-5-5", 8192, "", turns).toList()
        assertEquals(FinishReason.STOP, (events.last() as ChatEvent.Finished).reason)
        val req = server.takeRequest()
        assertNull(req.getHeader("anthropic-beta")?.takeIf { it.contains("server-side-fallback") })
        val body = req.body.readUtf8()
        assertFalse(body.contains("fallbacks"))
        assertTrue(body, body.contains("\"max_tokens\":8192"))
    }

    @Test fun authErrorBecomesCloudApiException() = runTest {
        server.enqueue(MockResponse().setResponseCode(401).setHeader("Content-Type", "application/json")
            .setBody("""{"type":"error","error":{"type":"authentication_error","message":"invalid x-api-key"}}"""))
        val e = runCatching { client().stream("bad", "claude-opus-5-5", null, "", turns).toList() }.exceptionOrNull()
        assertTrue("got $e", e is CloudApiException && e.status == 401)
    }
}
