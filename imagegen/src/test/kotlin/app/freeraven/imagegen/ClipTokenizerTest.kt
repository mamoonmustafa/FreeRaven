package app.freeraven.imagegen

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** CLIP ids against Hugging Face's own tokenizer (@huggingface/tokenizers, prepared as the Jeveration demo does). */
class ClipTokenizerTest {
    private val tokenizer = ClipTokenizer(javaClass.getResource("/jeveration/clip_tokenizer.json")!!.readText())
    private val fixtures = Json.parseToJsonElement(javaClass.getResource("/jeveration/fixtures_basic.json")!!.readText()).jsonObject

    @Test fun matchesReferenceIds() {
        for (case in fixtures["clip"]!!.jsonArray) {
            val text = case.jsonObject["text"]!!.jsonPrimitive.content
            val want = case.jsonObject["ids"]!!.jsonArray.map { it.jsonPrimitive.long }.toLongArray()
            assertArrayEquals("\"$text\"", want, tokenizer.encode(text))
        }
    }

    @Test fun longPromptsKeepTheEndTokenLast() {
        val ids = tokenizer.encode((1..200).joinToString(" ") { "tree" })
        assertEquals(Jev.CLIP_LEN, ids.size)
        assertEquals(ClipTokenizer.START.toLong(), ids.first())
        assertEquals(ClipTokenizer.END.toLong(), ids.last())
    }

    @Test fun specialTokenTextStaysSpecial() {
        val ids = tokenizer.tokenize("a <|endoftext|> b")
        assertEquals(listOf(ClipTokenizer.START, ids[1], ClipTokenizer.END, ids[3], ClipTokenizer.END), ids)
    }
}
