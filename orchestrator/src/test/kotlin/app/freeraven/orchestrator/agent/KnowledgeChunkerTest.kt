package app.freeraven.orchestrator.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeChunkerTest {
    @Test fun shortTextIsOneChunk() {
        assertEquals(listOf("Hello.\n\nWorld."), KnowledgeChunker.split("Hello.\n\nWorld."))
    }

    @Test fun chunksStayUnderTheLimitAndKeepAllText() {
        val para = (1..40).joinToString(" ") { "Sentence number $it is here." }
        val text = listOf(para, para, "Short end.").joinToString("\n\n")
        val chunks = KnowledgeChunker.split(text, size = 300)
        assertTrue(chunks.size > 3)
        assertTrue(chunks.all { it.length <= 300 })
        val words = { s: String -> s.split(Regex("\\s+")).filter { it.isNotBlank() } }
        assertEquals(words(text), chunks.flatMap(words))
    }

    @Test fun hugeWordsAreCutAndCountIsCapped() {
        val blob = "x".repeat(5000)
        assertTrue(KnowledgeChunker.split(blob, size = 800).all { it.length <= 800 })
        assertEquals(3, KnowledgeChunker.split((1..10).joinToString("\n\n") { "p$it " + "y".repeat(700) }, maxChunks = 3).size)
        assertTrue(KnowledgeChunker.split("  \n\n  ").isEmpty())
    }
}
