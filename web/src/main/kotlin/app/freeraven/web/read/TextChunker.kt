package app.freeraven.web.read

/** Truncation and chunking at paragraph boundaries (paragraphs are separated by `\n\n`). */
object TextChunker {

    const val DEFAULT_CHUNK_CHARS = 2_000

    /**
     * Cuts [text] to at most [maxChars] characters, preferring a paragraph break,
     * then a line end, a sentence end or a space in the last fifth of the budget.
     */
    fun truncate(text: String, maxChars: Int): String {
        if (maxChars <= 0) return ""
        if (text.length <= maxChars) return text
        return text.substring(0, breakPoint(text, 0, maxChars)).trimEnd()
    }

    /**
     * Splits [text] into chunks of at most [size] characters. Whole paragraphs are
     * packed together; a paragraph longer than [size] is split at sentence or word
     * boundaries. Joining the chunks with `\n\n` gives back the text, except that
     * the pieces of an over-long paragraph lose the whitespace at their split points.
     */
    fun chunk(text: String, size: Int = DEFAULT_CHUNK_CHARS): List<String> {
        require(size > 0)
        val chunks = mutableListOf<String>()
        val current = StringBuilder()
        fun flush() {
            if (current.isNotEmpty()) chunks += current.toString()
            current.setLength(0)
        }
        for (para in text.split("\n\n").map { it.trim() }.filter { it.isNotEmpty() }) {
            if (para.length > size) {
                flush()
                splitLong(para, size, chunks)
                continue
            }
            val needed = if (current.isEmpty()) para.length else current.length + 2 + para.length
            if (needed > size) flush()
            if (current.isNotEmpty()) current.append("\n\n")
            current.append(para)
        }
        flush()
        return chunks
    }

    private fun splitLong(para: String, size: Int, out: MutableList<String>) {
        var start = 0
        while (start < para.length) {
            if (para.length - start <= size) {
                out += para.substring(start).trim()
                return
            }
            val end = breakPoint(para, start, size)
            val piece = para.substring(start, end).trim()
            if (piece.isNotEmpty()) out += piece
            start = end
            while (start < para.length && para[start].isWhitespace()) start++
        }
    }

    /** End index (exclusive) for a piece of at most [max] chars starting at [start]. */
    private fun breakPoint(s: String, start: Int, max: Int): Int {
        val limit = start + max // a break exactly at the limit is fine
        val floor = start + (max * 4) / 5
        // Scan only the window [floor, limit], so splitting a huge text stays linear.
        fun lastBefore(token: String, extra: Int): Int {
            var i = minOf(limit - extra, s.length - token.length)
            while (i + extra >= floor && i >= 0) {
                if (s.startsWith(token, i)) return i + extra
                i--
            }
            return -1
        }
        for ((token, extra) in listOf("\n\n" to 0, "\n" to 0, ". " to 1, " " to 0)) {
            val i = lastBefore(token, extra)
            if (i > start) return i
        }
        return limit
    }
}
