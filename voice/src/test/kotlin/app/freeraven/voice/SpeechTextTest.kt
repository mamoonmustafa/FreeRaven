package app.freeraven.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechTextTest {
    @Test fun markdownBecomesSpeakableText() {
        val md = """
            ## Weather in Lisbon
            - **Tomorrow:** 21 °C and *sunny* [1]
            - See [the forecast](https://example.com/forecast) or https://x.example/y
            ```kotlin
            val x = 1
            ```
            Use `time_now` for the time.
        """.trimIndent()
        val s = SpeechText.clean(md)
        assertTrue(s.startsWith("Weather in Lisbon"))
        assertTrue("Tomorrow: 21 °C and sunny" in s)
        assertTrue("See the forecast or a link" in s)
        assertTrue("(code shown on screen)" in s)
        assertTrue("Use time_now for the time." in s)
        assertFalse(s.contains("**") || s.contains("##") || s.contains("[1]") || s.contains("https"))
    }

    @Test fun toolMarkupIsNeverSpoken() {
        assertEquals("Let me check.", SpeechText.clean("Let me check. <tool_call>{\"name\": \"web_search\"}</tool_call>"))
    }

    @Test fun sentencesEndOnlyAtRealBoundaries() {
        val t = "Qwen 3.5 is small. It runs on phones! Next"
        assertEquals("Qwen 3.5 is small. It runs on phones!".length, SpeechText.lastSentenceEnd(t))
        assertEquals(-1, SpeechText.lastSentenceEnd("Version 3.5 is"))
        // Inside an unfinished code block nothing is spoken early.
        assertEquals(-1, SpeechText.lastSentenceEnd("Here. ```\nval x = 1. "))
    }
}
