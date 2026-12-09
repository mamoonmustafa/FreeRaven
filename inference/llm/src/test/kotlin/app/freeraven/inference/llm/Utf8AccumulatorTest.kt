package app.freeraven.inference.llm

import org.junit.Assert.assertEquals
import org.junit.Test

class Utf8AccumulatorTest {
    private fun stream(chunks: List<ByteArray>): List<String> {
        val acc = Utf8Accumulator()
        return chunks.map { acc.append(it) } + acc.flush()
    }

    @Test fun asciiPassesThrough() {
        assertEquals(listOf("Hel", "lo", ""), stream(listOf("Hel".toByteArray(), "lo".toByteArray())))
    }

    @Test fun emojiSplitAcrossTokensIsHeldUntilComplete() {
        val raven = "🐦".toByteArray() // 4 bytes
        val out = stream(listOf("a".toByteArray() + raven.copyOfRange(0, 2), raven.copyOfRange(2, 3), raven.copyOfRange(3, 4) + "b".toByteArray()))
        assertEquals(listOf("a", "", "🐦b", ""), out)
    }

    @Test fun threeByteCharacterSplitOneByteAtATime() {
        val bytes = "€".toByteArray()
        assertEquals(listOf("", "", "€", ""), stream(bytes.map { byteArrayOf(it) }))
    }

    @Test fun joinedOutputMatchesOriginalForEverySplitPoint() {
        val text = "Hi Raven 👋 – ça va? こんにちは"
        val bytes = text.toByteArray()
        for (cut in 0..bytes.size) {
            val joined = stream(listOf(bytes.copyOfRange(0, cut), bytes.copyOfRange(cut, bytes.size))).joinToString("")
            assertEquals("split at $cut", text, joined)
        }
    }

    @Test fun invalidBytesDoNotStallTheStream() {
        val out = stream(listOf(byteArrayOf(0x80.toByte(), 0x41), "z".toByteArray()))
        assertEquals("�Az", out.joinToString(""))
    }

    @Test fun truncatedTailIsFlushedAsReplacement() {
        val out = stream(listOf("x".toByteArray() + "€".toByteArray().copyOfRange(0, 2)))
        assertEquals("x", out[0])
        assertEquals("�", out[1])
    }
}
