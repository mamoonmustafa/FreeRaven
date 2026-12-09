package app.freeraven.ui.agents

import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import app.freeraven.orchestrator.agent.ReportBody
import java.io.OutputStream

/**
 * Writes a report as an A4 PDF with Android's own PdfDocument (no extra library).
 * Markdown markers are removed; headings are bold, sources are numbered links.
 */
object ReportPdf {
    private const val PAGE_W = 595 // A4 in points
    private const val PAGE_H = 842
    private const val MARGIN = 48

    private sealed interface Block {
        data class Heading(val text: String) : Block
        data class Body(val text: String) : Block
    }

    fun write(title: String, r: ReportBody, out: OutputStream) {
        val blocks = buildList {
            add(Block.Heading(title.lineSequence().first().take(120)))
            add(Block.Heading("Summary")); add(Block.Body(plain(r.summary)))
            add(Block.Heading("Findings")); add(Block.Body(plain(r.findings)))
            if (r.sources.isNotEmpty()) {
                add(Block.Heading("Sources"))
                add(Block.Body(r.sources.mapIndexed { i, s -> "${i + 1}. ${s.title.ifBlank { s.url }}\n   ${s.url}" }.joinToString("\n")))
            }
            r.notVerified?.let { add(Block.Heading("Not verified")); add(Block.Body(plain(it))) }
            add(Block.Body("Made with FreeRaven on this phone."))
        }

        val body = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply { textSize = 11f }
        val head = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply { textSize = 15f; typeface = Typeface.DEFAULT_BOLD }
        val width = PAGE_W - 2 * MARGIN
        val doc = PdfDocument()
        var pageNo = 0
        var page: PdfDocument.Page? = null
        var y = 0f

        fun newPage() {
            page?.let { doc.finishPage(it) }
            pageNo++
            page = doc.startPage(PdfDocument.PageInfo.Builder(PAGE_W, PAGE_H, pageNo).create())
            y = MARGIN.toFloat()
        }

        fun draw(layout: StaticLayout) {
            // Split long blocks across pages line by line.
            var line = 0
            while (line < layout.lineCount) {
                if (page == null || y + (layout.getLineBottom(line) - layout.getLineTop(line)) > PAGE_H - MARGIN) newPage()
                val canvas = page!!.canvas
                val top = layout.getLineTop(line)
                var last = line
                while (last + 1 < layout.lineCount && y + (layout.getLineBottom(last + 1) - top) <= PAGE_H - MARGIN) last++
                canvas.save()
                canvas.translate(MARGIN.toFloat(), y - top)
                canvas.clipRect(0, top, width, layout.getLineBottom(last))
                layout.draw(canvas)
                canvas.restore()
                y += layout.getLineBottom(last) - top
                line = last + 1
            }
        }

        try {
            for (b in blocks) {
                val (text, paint, gap) = when (b) {
                    is Block.Heading -> Triple(b.text, head, 14f)
                    is Block.Body -> Triple(b.text, body, 6f)
                }
                y += gap
                draw(StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
                    .setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(2f, 1f).build())
            }
            page?.let { doc.finishPage(it) }
            doc.writeTo(out)
        } finally {
            doc.close()
        }
    }

    /** Markdown to plain text: drops heading marks, emphasis and code fences, keeps bullets and links' text. */
    fun plain(md: String): String = md.lines().joinToString("\n") { line ->
        line.replace(Regex("^#{1,6}\\s*"), "")
            .replace(Regex("^\\s*[-*+]\\s+"), "• ")
            .replace("**", "").replace("__", "").replace("`", "")
            .replace(Regex("\\[([^\\]]+)\\]\\(([^)]+)\\)"), "$1 ($2)")
    }.replace(Regex("\n?```[a-z]*\n?"), "\n").trim()
}
