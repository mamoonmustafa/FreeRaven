package app.freeraven.voice

/** Turns a markdown reply into text worth hearing, and finds where sentences end. Pure, unit-tested. */
object SpeechText {
    private val CODE_BLOCK = Regex("```.*?(```|$)", RegexOption.DOT_MATCHES_ALL)
    private val INLINE_CODE = Regex("`([^`]*)`")
    private val IMAGE = Regex("!\\[([^\\]]*)\\]\\([^)]*\\)")
    private val LINK = Regex("\\[([^\\]]+)\\]\\([^)]*\\)")
    private val URL = Regex("https?://\\S+")
    private val CITATION = Regex("\\[\\d+(,\\s*\\d+)*\\]")
    private val HEADING = Regex("(?m)^\\s{0,3}#{1,6}\\s*")
    private val LIST_MARK = Regex("(?m)^\\s*([-*+]|\\d+[.)])\\s+")
    private val QUOTE = Regex("(?m)^\\s*>\\s?")
    private val EMPHASIS = Regex("(\\*\\*|__|\\*|_|~~)(?=\\S)(.+?)(?<=\\S)\\1")
    private val TABLE_RULE = Regex("(?m)^\\s*\\|?\\s*:?-{3,}.*$")
    private val TOOL_MARKUP = Regex("<tool_call>.*?(</tool_call>|$)|</?think>", RegexOption.DOT_MATCHES_ALL)
    private val SPACES = Regex("[ \\t]+")

    fun clean(markdown: String): String {
        var t = markdown
        t = TOOL_MARKUP.replace(t, " ")
        t = CODE_BLOCK.replace(t, " (code shown on screen) ")
        t = IMAGE.replace(t) { it.groupValues[1] }
        t = LINK.replace(t) { it.groupValues[1] }
        t = URL.replace(t, "a link")
        t = CITATION.replace(t, "")
        t = INLINE_CODE.replace(t) { it.groupValues[1] }
        t = TABLE_RULE.replace(t, "")
        t = t.replace('|', ',')
        t = HEADING.replace(t, "")
        t = LIST_MARK.replace(t, "")
        t = QUOTE.replace(t, "")
        t = EMPHASIS.replace(t) { it.groupValues[2] }
        t = t.lines().joinToString("\n") { SPACES.replace(it, " ").trim() }
        return t.replace(Regex("\n{2,}"), "\n").trim()
    }

    /**
     * End of the last complete sentence in [text] at or after [from] (exclusive index), or -1.
     * A sentence ends at . ! ? or a line break followed by whitespace, so "3.5" or "e.g." mid-line
     * does not cut it. Text inside an unfinished code block is never spoken early.
     */
    fun lastSentenceEnd(text: String, from: Int = 0): Int {
        if (text.substring(from).count { it == '`' } % 2 == 1 || openFence(text)) return -1
        var end = -1
        for (i in maxOf(from, 0) until text.length - 1) {
            val c = text[i]
            val next = text[i + 1]
            if ((c == '.' || c == '!' || c == '?') && next.isWhitespace()) end = i + 1
            if (c == '\n' && i > from) end = i + 1
        }
        return end
    }

    private fun openFence(text: String): Boolean = Regex("```").findAll(text).count() % 2 == 1
}
