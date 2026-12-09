package app.freeraven.orchestrator.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

data class ToolCall(val name: String, val arguments: JsonObject)

/**
 * A model reply split into tool calls and the visible text around them.
 * [unreadable]: the reply tried to call a tool (a <tool_call> block) but it could not be read.
 */
data class ParsedReply(
    val calls: List<ToolCall>,
    val text: String,
    val unreadable: Boolean = false,
    /** A well-formed call to a tool this bot does not have. */
    val unknownTool: String? = null,
)

/**
 * Text-based tool calling that works with every model, on-device and cloud.
 *
 * Tools are described in the system prompt; the model asks for a tool with
 * `<tool_call>{"name": ..., "arguments": {...}}</tool_call>` (the format Qwen
 * models are trained on). Results go back as `<tool_response>` blocks. The
 * parser also accepts Mistral's `[TOOL_CALLS]` and a bare or fenced JSON object,
 * because small models drift between formats.
 */
object ToolProtocol {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true; prettyPrint = false }

    fun systemSection(tools: List<ToolSpec>): String {
        if (tools.isEmpty()) return ""
        return buildString {
            appendLine("# Tools")
            appendLine("You can use these tools. To use one, reply with only:")
            appendLine("<tool_call>")
            appendLine("""{"name": "tool_name", "arguments": {"arg": "value"}}""")
            appendLine("</tool_call>")
            appendLine("You will get the result in <tool_response>. Use one tool at a time. When you have what you need, answer normally without <tool_call>.")
            appendLine()
            for (t in tools) {
                appendLine(json.encodeToString(JsonObject.serializer(), buildJsonObject {
                    put("name", t.name)
                    put("description", t.description)
                    put("parameters", t.parameters)
                }))
            }
        }.trimEnd()
    }

    fun toolResponse(name: String, result: ToolResult, maxChars: Int = 3000): String {
        val body = if (result.text.length > maxChars) result.text.take(maxChars) + "\n[…truncated]" else result.text
        val status = if (result.isError) "error" else "ok"
        return "<tool_response>\n{\"name\": \"$name\", \"status\": \"$status\"}\n$body\n</tool_response>"
    }

    private val tagged = Regex("<tool_call>\\s*(.*?)\\s*(</tool_call>|$)", RegexOption.DOT_MATCHES_ALL)
    // Qwen3.5's trained format: <function=name><parameter=key>value</parameter></function>
    private val qwenFunction = Regex("<function=([\\w.\\-]+)>(.*?)(</function>|$)", RegexOption.DOT_MATCHES_ALL)
    private val qwenParameter = Regex("<parameter=([\\w.\\-]+)>\\s*(.*?)\\s*(</parameter>|(?=<parameter=)|$)", RegexOption.DOT_MATCHES_ALL)
    // Android's regex engine (ICU) rejects an unescaped "}" or "]" that desktop Java accepts:
    // escape every literal brace and bracket (tools/check_android_regex.py checks this).
    private val mistral = Regex("\\[TOOL_CALLS\\]\\s*(\\[.*\\]|\\{.*\\})", RegexOption.DOT_MATCHES_ALL)
    private val fenced = Regex("^\\s*```(?:json)?\\s*(\\{.*\\})\\s*```\\s*$", RegexOption.DOT_MATCHES_ALL)
    // LFM2.5's trained format: <|tool_call_start|>[name(arg="value")]<|tool_call_end|>
    private val lfmBlock = Regex("<\\|tool_call_start\\|>(.*?)(<\\|tool_call_end\\|>|$)", RegexOption.DOT_MATCHES_ALL)

    fun parse(reply: String, knownTools: Set<String>): ParsedReply {
        val calls = mutableListOf<ToolCall>()
        var text = reply

        var unreadable = false
        var unknown: String? = null
        tagged.findAll(reply).toList().takeIf { it.isNotEmpty() }?.let { matches ->
            val sb = StringBuilder()
            var at = 0
            for (m in matches) {
                val got = callsFrom(m.groupValues[1], knownTools).ifEmpty { qwenCalls(m.groupValues[1], knownTools) }
                sb.append(reply, at, m.range.first)
                // Only a block that produced a call is removed; otherwise it is flagged, never silently dropped.
                if (got.isNotEmpty()) calls += got else { unreadable = true; unknown = unknown ?: nameOf(m.groupValues[1]) }
                at = m.range.last + 1
            }
            sb.append(reply.substring(at))
            text = sb.toString()
        }
        if (calls.isEmpty() && !unreadable) qwenFunction.find(reply)?.let { m ->
            val got = qwenCalls(m.value, knownTools)
            if (got.isNotEmpty()) { calls += got; text = reply.removeRange(m.range) } else unreadable = true
        }
        if (calls.isEmpty() && !unreadable) lfmBlock.find(reply)?.let { m ->
            val got = PythonicCalls.parse(m.groupValues[1]).filter { it.name in knownTools }
            if (got.isNotEmpty()) { calls += got; text = reply.removeRange(m.range) }
            else { unreadable = true; unknown = PythonicCalls.parse(m.groupValues[1]).firstOrNull()?.name }
        }
        if (calls.isEmpty()) mistral.find(reply)?.let { m ->
            callsFrom(m.groupValues[1], knownTools).let(calls::addAll)
            if (calls.isNotEmpty()) text = reply.substring(0, m.range.first)
        }
        if (calls.isEmpty()) {
            val body = fenced.find(reply)?.groupValues?.get(1) ?: reply.trim().takeIf { it.startsWith("{") && it.endsWith("}") }
            if (body != null) callsFrom(body, knownTools).takeIf { it.isNotEmpty() }?.let {
                calls.addAll(it)
                text = ""
            }
        }
        return ParsedReply(calls, text.trim(), unreadable = unreadable && calls.isEmpty(),
            unknownTool = unknown?.takeIf { calls.isEmpty() && it !in knownTools })
    }

    /** The tool name in a call block (JSON or Qwen form), known or not. */
    private fun nameOf(raw: String): String? =
        runCatching { (json.parseToJsonElement(raw.trim()) as? JsonObject)?.let { o ->
            ((o["function"] as? JsonObject ?: o)["name"] as? JsonPrimitive)?.contentOrNull } }.getOrNull()
            ?: qwenFunction.find(raw)?.groupValues?.get(1)

    /** `<function=name><parameter=k>v</parameter>…</function>` → calls (values as strings). */
    private fun qwenCalls(raw: String, knownTools: Set<String>): List<ToolCall> =
        qwenFunction.findAll(raw).mapNotNull { m ->
            val name = m.groupValues[1]
            if (name !in knownTools) return@mapNotNull null
            val args = qwenParameter.findAll(m.groupValues[2]).associate { p -> p.groupValues[1] to JsonPrimitive(p.groupValues[2].trim()) }
            ToolCall(name, JsonObject(args))
        }.toList()

    const val FORMAT_REMINDER = "Your tool call could not be read. To use a tool, reply with only " +
        "<tool_call>{\"name\": \"tool_name\", \"arguments\": {...}}</tool_call> using a tool from the list. " +
        "Otherwise answer the user directly."

    private fun callsFrom(raw: String, knownTools: Set<String>): List<ToolCall> {
        val el = runCatching { json.parseToJsonElement(raw.trim()) }.getOrNull() ?: return emptyList()
        val items = if (el is JsonArray) el.toList() else listOf(el)
        return items.mapNotNull { item -> toCall(item, knownTools) }
    }

    /**
     * Python-style calls, `[search(query="cats", limit=3), open_app(name='Maps')]`, as LFM models write them.
     * A small scanner rather than a regex: values may hold quotes, commas and brackets.
     */
    internal object PythonicCalls {
        fun parse(raw: String): List<ToolCall> {
            var s = raw.trim()
            if (s.startsWith("[")) s = s.substring(1)
            if (s.endsWith("]")) s = s.substring(0, s.length - 1)
            return splitTop(s, ',').mapNotNull { call(it.trim()) }
        }

        private fun call(src: String): ToolCall? {
            val open = src.indexOf('(')
            if (open <= 0 || !src.endsWith(")")) return null
            val name = src.substring(0, open).trim()
            if (name.isEmpty() || !name.all { it.isLetterOrDigit() || it == '_' || it == '.' || it == '-' }) return null
            val args = LinkedHashMap<String, JsonElement>()
            for (part in splitTop(src.substring(open + 1, src.length - 1), ',')) {
                val eq = part.indexOf('=')
                if (eq <= 0) continue
                args[part.substring(0, eq).trim()] = value(part.substring(eq + 1).trim())
            }
            return ToolCall(name, JsonObject(args))
        }

        private fun value(v: String): JsonElement {
            if (v.length >= 2 && (v[0] == '"' || v[0] == '\'') && v.last() == v[0]) return JsonPrimitive(unquote(v))
            when (v) {
                "True", "true" -> return JsonPrimitive(true)
                "False", "false" -> return JsonPrimitive(false)
                "None", "null" -> return kotlinx.serialization.json.JsonNull
            }
            v.toLongOrNull()?.let { return JsonPrimitive(it) }
            v.toDoubleOrNull()?.let { return JsonPrimitive(it) }
            if (v.startsWith("{") || v.startsWith("[")) runCatching { return json.parseToJsonElement(v) }
            return JsonPrimitive(v)
        }

        private fun unquote(v: String): String {
            val sb = StringBuilder()
            var i = 1
            while (i < v.length - 1) {
                val c = v[i]
                if (c == '\\' && i + 1 < v.length - 1) {
                    val n = v[i + 1]
                    sb.append(when (n) { 'n' -> '\n'; 't' -> '\t'; else -> n })
                    i += 2
                } else { sb.append(c); i++ }
            }
            return sb.toString()
        }

        /** Splits on [sep] outside quotes and brackets. */
        private fun splitTop(s: String, sep: Char): List<String> {
            val out = mutableListOf<String>()
            var depth = 0
            var quote: Char? = null
            var start = 0
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (quote != null) {
                    if (c == '\\') i++ else if (c == quote) quote = null
                } else when (c) {
                    '"', '\'' -> quote = c
                    '(', '[', '{' -> depth++
                    ')', ']', '}' -> depth--
                    sep -> if (depth == 0) { out += s.substring(start, i); start = i + 1 }
                }
                i++
            }
            if (start < s.length) out += s.substring(start)
            return out.filter { it.isNotBlank() }
        }
    }

    private fun toCall(el: JsonElement, knownTools: Set<String>): ToolCall? {
        val o = el as? JsonObject ?: return null
        val fn = o["function"] as? JsonObject // OpenAI-style nesting
        val name = ((fn ?: o)["name"] as? JsonPrimitive)?.contentOrNull ?: return null
        if (name !in knownTools) return null
        val argsEl = (fn ?: o)["arguments"] ?: (fn ?: o)["parameters"]
        val args = when (argsEl) {
            is JsonObject -> argsEl
            is JsonPrimitive -> argsEl.contentOrNull?.let { runCatching { json.parseToJsonElement(it).jsonObject }.getOrNull() } ?: JsonObject(emptyMap())
            else -> JsonObject(emptyMap())
        }
        return ToolCall(name, args)
    }
}
