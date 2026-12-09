package app.freeraven.inference.speech

/**
 * Splits text into pieces no longer than Android TTS accepts
 * (TextToSpeech.getMaxSpeechInputLength(), about 4000 chars). Prefers sentence ends,
 * then whitespace, and never splits a surrogate pair. Pure; unit-tested.
 */
object TtsChunker {
    fun split(text: String, maxLength: Int): List<String> {
        require(maxLength >= 2) { "maxLength must be at least 2" }
        val out = ArrayList<String>()
        var rest = text.trim()
        while (rest.length > maxLength) {
            var cut = lastBreak(rest, maxLength, sentence = true)
            if (cut <= 0) cut = lastBreak(rest, maxLength, sentence = false)
            if (cut <= 0) {
                cut = maxLength
                if (Character.isHighSurrogate(rest[cut - 1])) cut--
            }
            val piece = rest.substring(0, cut).trim()
            if (piece.isNotEmpty()) out += piece
            rest = rest.substring(cut).trim()
        }
        if (rest.isNotEmpty()) out += rest
        return out
    }

    /** Index just after the last break within the first [limit] chars, or 0 if there is none. */
    private fun lastBreak(s: String, limit: Int, sentence: Boolean): Int {
        for (i in limit - 1 downTo 1) {
            val c = s[i]
            if (sentence) {
                // ". " / "! " / "? " / ".\n": cut after the punctuation.
                if (c.isWhitespace() && s[i - 1] in SENTENCE_ENDS) return i
            } else if (c.isWhitespace()) {
                return i
            }
        }
        return 0
    }

    private val SENTENCE_ENDS = charArrayOf('.', '!', '?', ';', ':', '\n', '。', '！', '？')
}
