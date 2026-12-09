package app.freeraven.orchestrator.agent

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolProtocolTest {
    private val known = setOf("web_search", "time_now")

    @Test fun qwenTaggedCall() {
        val r = ToolProtocol.parse("Let me look.\n<tool_call>\n{\"name\": \"web_search\", \"arguments\": {\"query\": \"earbuds\"}}\n</tool_call>", known)
        assertEquals(1, r.calls.size)
        assertEquals("web_search", r.calls[0].name)
        assertEquals(JsonPrimitive("earbuds"), r.calls[0].arguments["query"])
        assertEquals("Let me look.", r.text)
    }

    @Test fun unterminatedTagStillParses() {
        val r = ToolProtocol.parse("<tool_call>{\"name\":\"time_now\",\"arguments\":{}}", known)
        assertEquals("time_now", r.calls.single().name)
    }

    @Test fun mistralFormat() {
        val r = ToolProtocol.parse("[TOOL_CALLS][{\"name\": \"web_search\", \"arguments\": {\"query\": \"x\"}}]", known)
        assertEquals("web_search", r.calls.single().name)
    }

    @Test fun fencedAndBareJson() {
        assertEquals("time_now", ToolProtocol.parse("```json\n{\"name\":\"time_now\",\"arguments\":{}}\n```", known).calls.single().name)
        assertEquals("time_now", ToolProtocol.parse(" {\"name\":\"time_now\",\"arguments\":{}} ", known).calls.single().name)
    }

    @Test fun argumentsAsStringAndOpenAiNesting() {
        val r = ToolProtocol.parse("<tool_call>{\"function\":{\"name\":\"web_search\",\"arguments\":\"{\\\"query\\\":\\\"q\\\"}\"}}</tool_call>", known)
        assertEquals(JsonPrimitive("q"), r.calls.single().arguments["query"])
    }

    @Test fun unknownToolOrPlainAnswerIsNotACall() {
        assertTrue(ToolProtocol.parse("<tool_call>{\"name\":\"rm_rf\",\"arguments\":{}}</tool_call>", known).calls.isEmpty())
        val plain = ToolProtocol.parse("The answer is {not json} here.", known)
        assertTrue(plain.calls.isEmpty())
        assertEquals("The answer is {not json} here.", plain.text)
    }

    @Test fun systemSectionListsToolsAsJson() {
        val s = ToolProtocol.systemSection(listOf(ToolSpec("web_search", "Search the web", buildJsonObject {
            put("type", "object"); putJsonObject("properties") { putJsonObject("query") { put("type", "string") } }
        })))
        assertTrue(s.contains("<tool_call>") && s.contains("\"name\":\"web_search\""))
        assertEquals("", ToolProtocol.systemSection(emptyList()))
    }

    @Test fun toolResponseTruncates() {
        val r = ToolProtocol.toolResponse("web_read", ToolResult("x".repeat(5000)), maxChars = 100)
        assertTrue(r.contains("[…truncated]") && r.length < 300)
        assertTrue(ToolProtocol.toolResponse("t", ToolResult("bad", isError = true)).contains("\"status\": \"error\""))
    }

    @Suppress("unused") private val unused = JsonObject(emptyMap())

    @Test fun qwenXmlToolCallsAreRead() {
        val reply = """Let me check.
<tool_call>
<function=web_search>
<parameter=query>
weather Lisbon
</parameter>
</function>
</tool_call>"""
        val p = ToolProtocol.parse(reply, setOf("web_search"))
        assertEquals("web_search", p.calls.single().name)
        assertEquals("weather Lisbon", (p.calls.single().arguments["query"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertEquals("Let me check.", p.text)
        assertEquals(false, p.unreadable)
    }

    @Test fun unreadableToolCallIsFlaggedNotSwallowed() {
        val p = ToolProtocol.parse("<tool_call>{\"name\": \"no_such_tool\", \"arguments\": {}}</tool_call>", setOf("web_search"))
        assertEquals(true, p.calls.isEmpty())
        assertEquals(true, p.unreadable)
        val q = ToolProtocol.parse("Sure! <tool_call>{broken json", setOf("web_search"))
        assertEquals(true, q.unreadable)
        assertEquals("Sure!", q.text)
    }
}
