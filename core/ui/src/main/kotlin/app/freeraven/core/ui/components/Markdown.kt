package app.freeraven.core.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.freeraven.core.ui.theme.Raven

/** Blocks of a small Markdown subset: what chat models actually produce. */
sealed interface MdBlock {
    data class Paragraph(val text: String) : MdBlock
    data class Heading(val level: Int, val text: String) : MdBlock
    data class Bullet(val marker: String, val text: String, val indent: Int) : MdBlock
    data class Code(val language: String, val code: String) : MdBlock
    data class Quote(val text: String) : MdBlock
}

object MarkdownParser {
    private val bullet = Regex("^(\\s*)([-*+]|\\d+[.)])\\s+(.*)$")
    private val heading = Regex("^(#{1,6})\\s+(.*)$")

    fun blocks(text: String): List<MdBlock> {
        val out = mutableListOf<MdBlock>()
        val para = StringBuilder()
        fun flush() {
            if (para.isNotBlank()) out += MdBlock.Paragraph(para.toString().trim())
            para.clear()
        }
        val lines = text.lines()
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trimStart()
            when {
                trimmed.startsWith("```") -> {
                    flush()
                    val lang = trimmed.removePrefix("```").trim()
                    val code = StringBuilder()
                    i++
                    while (i < lines.size && !lines[i].trimStart().startsWith("```")) {
                        if (code.isNotEmpty()) code.append('\n')
                        code.append(lines[i])
                        i++
                    }
                    out += MdBlock.Code(lang, code.toString()) // unterminated fence (still streaming) is fine
                }
                heading.matches(trimmed) -> {
                    flush()
                    val m = heading.find(trimmed)!!
                    out += MdBlock.Heading(m.groupValues[1].length, m.groupValues[2])
                }
                bullet.matches(line) -> {
                    flush()
                    val m = bullet.find(line)!!
                    val marker = m.groupValues[2].let { if (it[0].isDigit()) it else "•" }
                    out += MdBlock.Bullet(marker, m.groupValues[3], m.groupValues[1].length / 2)
                }
                trimmed.startsWith(">") -> {
                    flush()
                    out += MdBlock.Quote(trimmed.removePrefix(">").trim())
                }
                line.isBlank() -> flush()
                else -> {
                    if (para.isNotEmpty()) para.append('\n')
                    para.append(line)
                }
            }
            i++
        }
        flush()
        return out
    }

    /** Inline **bold**, *italic* / _italic_ and `code`. */
    fun inline(text: String, codeBg: Color, codeFg: Color): AnnotatedString = buildAnnotatedString {
        var i = 0
        while (i < text.length) {
            when {
                text.startsWith("**", i) && text.indexOf("**", i + 2) > i + 2 -> {
                    val end = text.indexOf("**", i + 2)
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(inline(text.substring(i + 2, end), codeBg, codeFg)) }
                    i = end + 2
                }
                text[i] == '`' && text.indexOf('`', i + 1) > i -> {
                    val end = text.indexOf('`', i + 1)
                    withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = codeBg, color = codeFg)) {
                        append(text.substring(i + 1, end))
                    }
                    i = end + 1
                }
                (text[i] == '*' || text[i] == '_') && i + 1 < text.length && !text[i + 1].isWhitespace() &&
                    text.indexOf(text[i], i + 1).let { it > i + 1 && !text[it - 1].isWhitespace() } &&
                    (i == 0 || !text[i - 1].isLetterOrDigit()) -> {
                    val end = text.indexOf(text[i], i + 1)
                    withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(text.substring(i + 1, end)) }
                    i = end + 1
                }
                else -> {
                    append(text[i])
                    i++
                }
            }
        }
    }
}

@Composable
fun MarkdownText(text: String, modifier: Modifier = Modifier, color: Color = Raven.colors.text) {
    val blocks = remember(text) { MarkdownParser.blocks(text) }
    val c = Raven.colors
    val body = MaterialTheme.typography.bodyMedium
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (b in blocks) when (b) {
            is MdBlock.Paragraph -> Text(MarkdownParser.inline(b.text, c.surface3, c.accent), style = body, color = color)
            is MdBlock.Heading -> Text(MarkdownParser.inline(b.text, c.surface3, c.accent),
                style = body.copy(fontWeight = FontWeight.Bold, fontSize = if (b.level <= 2) 16.sp else 15.sp), color = color)
            is MdBlock.Bullet -> Row(Modifier.padding(start = (b.indent * 14).dp)) {
                Text(if (b.marker == "•") "•  " else "${b.marker} ", style = body, color = c.muted)
                Text(MarkdownParser.inline(b.text, c.surface3, c.accent), style = body, color = color)
            }
            is MdBlock.Code -> Text(
                b.code,
                style = body.copy(fontFamily = FontFamily.Monospace, fontSize = 12.5.sp),
                color = color,
                modifier = Modifier.fillMaxWidth()
                    .background(c.background, RoundedCornerShape(10.dp))
                    .horizontalScroll(rememberScrollState())
                    .padding(10.dp),
                softWrap = false,
            )
            is MdBlock.Quote -> Text(MarkdownParser.inline(b.text, c.surface3, c.accent), style = body, color = c.muted,
                modifier = Modifier.padding(start = 8.dp))
        }
    }
}
