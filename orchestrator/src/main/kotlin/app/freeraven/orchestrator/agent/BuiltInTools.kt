package app.freeraven.orchestrator.agent

import app.freeraven.web.PageReader
import app.freeraven.web.WebSearch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Optional
import javax.inject.Inject

internal fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.ifEmpty { null }

/** JSON Schema for an object with string properties; [required] lists the mandatory ones. */
internal fun schema(vararg props: Pair<String, String>, required: List<String> = props.map { it.first }): JsonObject = buildJsonObject {
    put("type", "object")
    putJsonObject("properties") {
        for ((name, desc) in props) putJsonObject(name) { put("type", "string"); put("description", desc) }
    }
    putJsonArray("required") { required.forEach { add(JsonPrimitive(it)) } }
}

class TimeNowTool @Inject constructor() : AgentTool {
    override val spec = ToolSpec("time_now", "Current date, time and time zone on the phone.", schema(required = emptyList()))
    override val risk = ToolRisk.READ
    override suspend fun run(args: JsonObject, ctx: ToolContext) =
        ToolResult(ZonedDateTime.now().format(DateTimeFormatter.ofPattern("EEEE d MMMM yyyy, HH:mm (z, 'UTC'xxx)")))
}

class CalculatorTool @Inject constructor() : AgentTool {
    override val spec = ToolSpec("calculator", "Exact arithmetic: + - * / ^ % and parentheses, e.g. \"(120*0.15)+120\".",
        schema("expression" to "The arithmetic expression"))
    override val risk = ToolRisk.READ
    override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
        val expr = args.str("expression") ?: return ToolResult("Missing expression", isError = true)
        return runCatching { ToolResult("$expr = ${Calculator.format(Calculator.eval(expr))}") }
            .getOrElse { ToolResult("Could not calculate: ${it.message}", isError = true) }
    }
}

/**
 * A small, safe arithmetic parser (no eval, no functions): numbers, + - * / ^ %
 * (percent of: "15%" = 0.15), unary minus and parentheses.
 */
object Calculator {
    private val MC = MathContext(34, RoundingMode.HALF_EVEN)

    fun eval(expression: String): BigDecimal {
        val p = Parser(expression.replace(",", "").replace("×", "*").replace("÷", "/"))
        val v = p.expr()
        p.skip()
        require(p.done()) { "unexpected '${p.rest()}'" }
        return v
    }

    fun format(v: BigDecimal): String = v.round(MathContext(15, RoundingMode.HALF_EVEN)).stripTrailingZeros().toPlainString()

    private class Parser(val s: String) {
        var i = 0
        fun skip() { while (i < s.length && s[i].isWhitespace()) i++ }
        fun done() = i >= s.length
        fun rest() = s.substring(i)
        private fun eat(c: Char): Boolean { skip(); if (i < s.length && s[i] == c) { i++; return true }; return false }

        fun expr(): BigDecimal {
            var v = term()
            while (true) v = when {
                eat('+') -> v.add(term(), MC)
                eat('-') -> v.subtract(term(), MC)
                else -> return v
            }
        }

        fun term(): BigDecimal {
            var v = power()
            while (true) v = when {
                eat('*') -> v.multiply(power(), MC)
                eat('/') -> { val d = power(); require(d.signum() != 0) { "division by zero" }; v.divide(d, MC) }
                else -> return v
            }
        }

        fun power(): BigDecimal {
            val base = unary()
            if (eat('^')) {
                val e = power()
                val n = runCatching { e.intValueExact() }.getOrNull()
                require(n != null && n in -1000..1000) { "only whole-number powers are supported" }
                return if (n >= 0) base.pow(n, MC) else BigDecimal.ONE.divide(base.pow(-n, MC), MC)
            }
            return base
        }

        fun unary(): BigDecimal = when {
            eat('-') -> unary().negate()
            eat('+') -> unary()
            else -> postfix()
        }

        fun postfix(): BigDecimal {
            var v = atom()
            while (eat('%')) v = v.divide(BigDecimal(100), MC)
            return v
        }

        fun atom(): BigDecimal {
            skip()
            if (eat('(')) {
                val v = expr()
                require(eat(')')) { "missing )" }
                return v
            }
            val start = i
            while (i < s.length && (s[i].isDigit() || s[i] == '.')) i++
            require(i > start) { if (done()) "expression ended early" else "unexpected '${s[i]}'" }
            return BigDecimal(s.substring(start, i))
        }
    }
}

class WebSearchTool @Inject constructor(
    private val search: Optional<WebSearch>,
    private val settings: app.freeraven.web.WebSearchSettings,
) : AgentTool {
    override val spec = ToolSpec("web_search", "Search the web. Returns titles, links and snippets.",
        schema("query" to "What to search for"))
    override val risk = ToolRisk.READ
    override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
        val q = args.str("query") ?: return ToolResult("Missing query", isError = true)
        val ws = search.orElse(null) ?: return ToolResult("Web search is not set up. Set it up in Settings → Web search.", isError = true)
        val out = ws.search(q, settings.resultsPerSearch())
        if (out.results.isEmpty()) return ToolResult("No results. ${out.errors.joinToString("; ")}".trim(), isError = true)
        val text = out.results.mapIndexed { n, r -> "[${n + 1}] ${r.title}\n${r.url}\n${r.snippet}" }.joinToString("\n\n")
        return ToolResult(text, sources = out.results.map { Source(it.title, it.url) })
    }
}

class WebReadTool @Inject constructor(private val reader: Optional<PageReader>) : AgentTool {
    override val spec = ToolSpec("web_read", "Read the main text of a web page.", schema("url" to "Full https:// link of the page"))
    override val risk = ToolRisk.READ
    override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
        val url = args.str("url") ?: return ToolResult("Missing url", isError = true)
        WebUrlPolicy.reject(url)?.let { return ToolResult(it, isError = true) }
        val r = reader.orElse(null) ?: return ToolResult("Reading web pages is not set up yet.", isError = true)
        val page = r.read(url, maxChars = 6_000)
        return ToolResult("Title: ${page.title}\n\n${page.chunks.firstOrNull() ?: page.text}", sources = listOf(Source(page.title, page.url)))
    }
}

/**
 * URLs a model may open. Only http(s) to public hosts: a page or message could
 * otherwise steer the model into fetching the user's router or home PC.
 */
object WebUrlPolicy {
    fun reject(url: String): String? {
        val uri = runCatching { java.net.URI(url.trim()) }.getOrNull() ?: return "Not a valid link."
        val scheme = uri.scheme?.lowercase()
        if (scheme != "https" && scheme != "http") return "Only http and https links can be opened."
        val host = uri.host ?: return "The link has no host."
        if (app.freeraven.inference.cloud.EndpointPolicy.isLocalHost(host)) return "Links to the local network or this phone are not opened."
        return null
    }
}

class WebScreenshotTool @Inject constructor(private val shots: Optional<app.freeraven.web.PageScreenshotter>) : AgentTool {
    override val spec = ToolSpec("web_screenshot", "Take a screenshot of a web page to show the user.", schema("url" to "Full https:// link of the page"))
    override val risk = ToolRisk.READ
    override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
        val url = args.str("url") ?: return ToolResult("Missing url", isError = true)
        WebUrlPolicy.reject(url)?.let { return ToolResult(it, isError = true) }
        val s = shots.orElse(null) ?: return ToolResult("Screenshots are not available.", isError = true)
        val file = s.capture(url)
        return ToolResult("Screenshot saved and shown to the user.", sources = listOf(Source("Screenshot of $url", url)), images = listOf(file.absolutePath))
    }
}

/** Memory shared by a bot's chats; searched by meaning when an embedding model is installed. */
class MemorySaveTool @Inject constructor(private val store: MemoryStore) : AgentTool {
    override val spec = ToolSpec("memory_save", "Save one short fact or preference about the user for later.",
        schema("fact" to "The fact, in one sentence"))
    override val risk = ToolRisk.REVERSIBLE
    override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
        val fact = args.str("fact")?.take(500) ?: return ToolResult("Missing fact", isError = true)
        store.save(ctx.botId, ctx.agentId, fact)
        return ToolResult("Saved: $fact")
    }
}

class MemorySearchTool @Inject constructor(private val store: MemoryStore) : AgentTool {
    override val spec = ToolSpec("memory_search", "Search what the user asked you to remember and your knowledge files.",
        schema("query" to "What to look for"))
    override val risk = ToolRisk.READ
    override suspend fun run(args: JsonObject, ctx: ToolContext): ToolResult {
        val query = args.str("query") ?: return ToolResult("Missing query", isError = true)
        val hits = store.search(ctx.botId, query, agentId = ctx.agentId)
        if (hits.isEmpty()) return ToolResult("Nothing saved matches that.")
        return ToolResult(hits.joinToString("\n") { h ->
            val from = if (h.source.startsWith("file:")) " (from ${h.source.removePrefix("file:")})" else ""
            "- ${h.content}$from"
        })
    }
}

/** Limits for an integer argument, used by tools that take counts. */
internal fun JsonObject.int(key: String, default: Int, range: IntRange): Int =
    ((this[key] as? JsonPrimitive)?.intOrNull ?: default).coerceIn(range)
