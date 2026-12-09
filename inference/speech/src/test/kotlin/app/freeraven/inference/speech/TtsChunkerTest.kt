package app.freeraven.inference.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TtsChunkerTest {
    @Test
    fun shortTextIsOnePiece() {
        assertEquals(listOf("Hello world."), TtsChunker.split("  Hello world.  ", 4000))
    }

    @Test
    fun blankTextIsNothing() {
        assertTrue(TtsChunker.split("   ", 100).isEmpty())
    }

    @Test
    fun prefersSentenceBoundaries() {
        val text = "First sentence here. Second one is longer than that. Third."
        val pieces = TtsChunker.split(text, 30)
        assertEquals(listOf("First sentence here.", "Second one is longer than", "that. Third."), pieces)
        pieces.forEach { assertTrue(it.length <= 30) }
    }

    @Test
    fun hardCutWithoutWhitespaceNeverSplitsSurrogatePairs() {
        val text = "a" + "😀".repeat(10) // 1 + 20 UTF-16 units
        val pieces = TtsChunker.split(text, 4)
        assertEquals(text, pieces.joinToString(""))
        pieces.forEach { p ->
            assertTrue(p.length <= 4)
            assertTrue(!Character.isHighSurrogate(p.last()))
            assertTrue(!Character.isLowSurrogate(p.first()))
        }
    }

    @Test
    fun longTextStaysWithinLimitAndKeepsAllWords() {
        val words = (1..2000).map { "word$it" }
        val text = words.chunked(12).joinToString(" ") { it.joinToString(" ") + "." }
        val pieces = TtsChunker.split(text, 4000)
        assertTrue(pieces.size > 1)
        pieces.forEach { assertTrue(it.length <= 4000) }
        assertEquals(text.split(" "), pieces.joinToString(" ").split(" "))
    }
}
