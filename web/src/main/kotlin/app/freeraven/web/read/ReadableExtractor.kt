package app.freeraven.web.read

import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.select.NodeTraversor
import org.jsoup.select.NodeVisitor

/**
 * Pulls the main readable text out of an HTML document: drops page chrome
 * (scripts, navigation, header/footer, sidebars, forms), picks `<article>`,
 * `<main>` or the block with the most paragraph text, and renders it as plain
 * text with blank lines between paragraphs.
 */
object ReadableExtractor {

    data class Extracted(val title: String, val text: String)

    private const val NOISE = "script, style, noscript, template, svg, canvas, iframe, object, embed, " +
        "nav, header, footer, aside, form, button, input, select, textarea, dialog, " +
        "[hidden], [aria-hidden=true], [role=navigation], [role=banner], [role=contentinfo], " +
        "[role=complementary], [role=dialog], [role=search]"

    /** Below this much text a semantic container (`<article>`/`<main>`) is considered empty. */
    private const val MIN_CONTAINER_CHARS = 200

    private val BLOCK_TAGS = setOf(
        "p", "div", "section", "article", "main", "h1", "h2", "h3", "h4", "h5", "h6",
        "ul", "ol", "li", "dl", "dt", "dd", "pre", "blockquote", "table", "thead", "tbody", "tr",
        "figure", "figcaption", "hr", "address", "details", "summary", "center",
    )

    fun extract(doc: Document): Extracted {
        val title = doc.title().trim().ifEmpty { doc.selectFirst("h1")?.text()?.trim().orEmpty() }
        val body = doc.body()
        body.select(NOISE).remove()
        val root = pickRoot(body)
        return Extracted(title, render(root))
    }

    private fun pickRoot(body: Element): Element {
        val articles = body.select("article").filter { it.text().length >= MIN_CONTAINER_CHARS }
        // Several articles (e.g. a feed) → the common container renders them all; a single one wins.
        if (articles.size == 1) return articles.first()
        if (articles.size > 1) return articles.maxBy { it.text().length }.takeIf { isDominant(it, articles) } ?: body
        body.select("main, [role=main]").maxByOrNull { it.text().length }
            ?.takeIf { it.text().length >= MIN_CONTAINER_CHARS }?.let { return it }
        return densest(body) ?: body
    }

    private fun isDominant(best: Element, all: List<Element>): Boolean {
        val total = all.sumOf { it.text().length }
        return best.text().length * 2 >= total
    }

    /**
     * Readability-style score: each paragraph adds its text length to its parent and
     * half to its grandparent; text that is mostly links counts less.
     */
    private fun densest(body: Element): Element? {
        val scores = HashMap<Element, Double>()
        for (p in body.select("p, pre, blockquote, li")) {
            val len = p.text().length
            if (len < 25) continue
            val linkLen = p.select("a").sumOf { it.text().length }
            val score = len * (1.0 - linkLen.toDouble() / len)
            p.parent()?.let { scores.merge(it, score, Double::plus) }
            p.parent()?.parent()?.let { scores.merge(it, score / 2, Double::plus) }
        }
        val best = scores.maxByOrNull { it.value } ?: return null
        return best.key.takeIf { best.value >= MIN_CONTAINER_CHARS }
    }

    /** Plain text with `\n\n` between blocks and `\n` for `<br>`. */
    internal fun render(root: Element): String {
        val sb = StringBuilder()
        var preDepth = 0
        NodeTraversor.traverse(object : NodeVisitor {
            override fun head(node: Node, depth: Int) {
                when (node) {
                    is TextNode -> {
                        val t = if (preDepth > 0) node.wholeText else node.text()
                        if (t.isNotEmpty()) sb.append(t)
                    }
                    is Element -> {
                        val tag = node.normalName()
                        if (tag == "pre") preDepth++
                        when {
                            tag == "br" -> sb.append('\n')
                            tag in BLOCK_TAGS -> {
                                sb.append(PARA)
                                if (tag == "li") sb.append("- ")
                            }
                            tag == "td" || tag == "th" -> sb.append(' ')
                        }
                    }
                }
            }

            override fun tail(node: Node, depth: Int) {
                if (node is Element) {
                    val tag = node.normalName()
                    if (tag == "pre") preDepth--
                    if (tag in BLOCK_TAGS) sb.append(PARA)
                }
            }
        }, root)
        return normalize(sb.toString())
    }

    private const val PARA = "\u0000"

    /** Collapses whitespace inside lines and turns block markers into single blank lines. */
    internal fun normalize(raw: String): String =
        raw.replace("\r\n", "\n").replace('\r', '\n')
            .split(PARA)
            .map { block ->
                block.split('\n').joinToString("\n") { line ->
                    line.replace(Regex("[\\t\\u00A0 ]+"), " ").trim()
                }.replace(Regex("\n{2,}"), "\n").trim()
            }
            .filter { it.isNotEmpty() && it != "-" }
            .joinToString("\n\n")

    /** Normalises `text/plain` content the same way: paragraphs separated by one blank line. */
    fun plain(text: String): String =
        text.replace("\r\n", "\n").replace('\r', '\n')
            .split(Regex("\n\\s*\n"))
            .map { para -> para.lines().joinToString("\n") { it.replace(Regex("[\\t ]+"), " ").trim() }.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n\n")
}
