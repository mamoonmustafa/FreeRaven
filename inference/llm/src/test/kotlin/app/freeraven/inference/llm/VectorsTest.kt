package app.freeraven.inference.llm

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VectorsTest {
    @Test fun blobRoundTrip() {
        val v = floatArrayOf(0.1f, -2.5f, 3e-7f, 1f)
        assertArrayEquals(v, Vectors.fromBytes(Vectors.toBytes(v)), 0f)
        assertEquals(16, Vectors.toBytes(v).size)
    }

    @Test fun cosine() {
        assertEquals(1f, Vectors.cosine(floatArrayOf(1f, 2f), floatArrayOf(2f, 4f)), 1e-6f)
        assertEquals(0f, Vectors.cosine(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f)), 1e-6f)
        assertEquals(-1f, Vectors.cosine(floatArrayOf(1f, 0f), floatArrayOf(-3f, 0f)), 1e-6f)
        assertEquals(0f, Vectors.cosine(floatArrayOf(1f), floatArrayOf(1f, 2f)), 0f)
    }

    @Test fun promptPrefixes() {
        assertEquals("task: search result | query: cats", EmbeddingPrompts.format("embeddinggemma-300m", "cats", true))
        assertEquals("title: none | text: cats", EmbeddingPrompts.format("embeddinggemma-300m", "cats", false))
        assertTrue(EmbeddingPrompts.format("bge-small-en", "cats", true).startsWith("Represent this sentence"))
        assertEquals("cats", EmbeddingPrompts.format("bge-small-en", "cats", false))
    }
}
