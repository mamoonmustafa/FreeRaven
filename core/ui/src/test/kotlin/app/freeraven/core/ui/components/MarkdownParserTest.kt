package app.freeraven.core.ui.components

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Test

class MarkdownParserTest {
    @Test fun blocks() {
        val md = "# Title\nSome *text* here\nsecond line\n\n- one\n- two\n1. first\n\n```kotlin\nval x = 1\n```\n> quote"
        val b = MarkdownParser.blocks(md)
        assertEquals(MdBlock.Heading(1, "Title"), b[0])
        assertEquals(MdBlock.Paragraph("Some *text* here\nsecond line"), b[1])
        assertEquals(MdBlock.Bullet("•", "one", 0), b[2])
        assertEquals(MdBlock.Bullet("1.", "first", 0), b[4])
        assertEquals(MdBlock.Code("kotlin", "val x = 1"), b[5])
        assertEquals(MdBlock.Quote("quote"), b[6])
    }

    @Test fun unterminatedCodeFenceWhileStreaming() {
        assertEquals(listOf(MdBlock.Paragraph("Here:"), MdBlock.Code("", "print(1)")), MarkdownParser.blocks("Here:\n```\nprint(1)"))
    }

    @Test fun inlineStylesStripMarkers() {
        val s = MarkdownParser.inline("a **bold** and *it* and `code` x*y*z 2*3", Color.Black, Color.White)
        assertEquals("a bold and it and code x*y*z 2*3", s.text)
        assertEquals(3, s.spanStyles.size)
    }
}
