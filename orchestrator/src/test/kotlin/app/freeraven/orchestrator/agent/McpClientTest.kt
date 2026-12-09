package app.freeraven.orchestrator.agent

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class McpClientTest {
    private lateinit var web: MockWebServer

    @Before fun setUp() { web = MockWebServer(); web.start() }
    @After fun tearDown() { web.shutdown() }

    private fun client() = McpClient(McpServer("s1", "Notion", web.url("/mcp").toString()), "tok", OkHttpClient())

    private fun initResponses() {
        web.enqueue(MockResponse().setHeader("Content-Type", "application/json").setHeader("Mcp-Session-Id", "abc")
            .setBody("""{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-06-18","capabilities":{}}}"""))
        web.enqueue(MockResponse().setResponseCode(202))
    }

    @Test fun listsToolsOverJsonAndKeepsSession() = runTest {
        initResponses()
        web.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(
            """{"jsonrpc":"2.0","id":2,"result":{"tools":[
               {"name":"search","description":"Search pages","inputSchema":{"type":"object"},"annotations":{"readOnlyHint":true}},
               {"name":"create-page","description":"Create","inputSchema":{"type":"object"}}]}}"""))
        val tools = client().listTools()
        assertEquals(listOf("search", "create-page"), tools.map { it.name })
        assertTrue(tools[0].readOnly); assertFalse(tools[1].readOnly)
        val init = web.takeRequest()
        assertEquals("Bearer tok", init.getHeader("Authorization"))
        assertEquals("2025-06-18", init.getHeader("MCP-Protocol-Version"))
        web.takeRequest()
        assertEquals("abc", web.takeRequest().getHeader("Mcp-Session-Id"))
    }

    @Test fun callsToolOverEventStream() = runTest {
        initResponses()
        web.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
            "event: message\ndata: {\"jsonrpc\":\"2.0\",\"id\":2,\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"Found 3 pages\"}]}}\n\n"))
        val (text, isError) = client().callTool("search", buildJsonObject { put("query", "plans") })
        assertEquals("Found 3 pages", text)
        assertFalse(isError)
    }

    @Test fun rejectedTokenGivesClearError() = runTest {
        web.enqueue(MockResponse().setResponseCode(401))
        val msg = runCatching { client().listTools() }.exceptionOrNull()?.message.orEmpty()
        assertTrue(msg, msg.contains("access token"))
    }

    @Test fun toolNamesAreSafe() {
        val s = McpServer("x", "My Notion!", "https://a")
        assertEquals("mcp_my_notion_create_page", McpTool.toolName(s, "create-page"))
    }
}
