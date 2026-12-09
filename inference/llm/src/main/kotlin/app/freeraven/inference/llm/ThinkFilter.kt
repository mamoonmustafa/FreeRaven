package app.freeraven.inference.llm

import app.freeraven.core.model.chat.ChatEvent

/**
 * Separates `<think>…</think>` (Qwen, Phi-4-reasoning) and `[THINK]…[/THINK]`
 * (Mistral reasoning models) from the
 * visible reply in a token stream. Tags may arrive split across chunks, so a
 * possible partial tag at the end of a chunk is held back until the next one.
 * Reasoning text is dropped; the UI only learns that thinking started/ended.
 */
class ThinkFilter(private val emitThoughts: Boolean = false) {
    private var inThink = false
    /** Closing tag of the block we are in. */
    private var close = ""
    private var held = ""
    private var stripLeadingWhitespace = true

    fun feed(chunk: String): List<ChatEvent> {
        val out = mutableListOf<ChatEvent>()
        var s = held + chunk
        held = ""
        while (s.isNotEmpty()) {
            if (inThink) {
                val idx = s.indexOf(close)
                if (idx >= 0) {
                    if (emitThoughts && idx > 0) out += ChatEvent.ThoughtText(s.substring(0, idx))
                    inThink = false
                    out += ChatEvent.Thinking(false)
                    stripLeadingWhitespace = true
                    s = s.substring(idx + close.length)
                    continue
                }
                val keepClose = partialSuffix(s, listOf(close))
                if (emitThoughts && s.length > keepClose) out += ChatEvent.ThoughtText(s.substring(0, s.length - keepClose))
                held = s.substring(s.length - keepClose)
                break
            }
            val hit = TAGS.mapNotNull { (open, cl) -> s.indexOf(open).takeIf { it >= 0 }?.let { Triple(it, open, cl) } }.minByOrNull { it.first }
            if (hit != null) {
                emitText(s.substring(0, hit.first), out)
                inThink = true
                close = hit.third
                out += ChatEvent.Thinking(true)
                s = s.substring(hit.first + hit.second.length)
                continue
            }
            // Hold back a suffix that could be the start of an opening tag.
            val keep = partialSuffix(s, TAGS.map { it.first })
            emitText(s.substring(0, s.length - keep), out)
            held = s.substring(s.length - keep)
            break
        }
        return out
    }

    /** Flushes held text at the end of the stream. */
    fun finish(): List<ChatEvent> {
        val out = mutableListOf<ChatEvent>()
        if (!inThink && held.isNotEmpty()) emitText(held, out)
        if (inThink) out += ChatEvent.Thinking(false)
        held = ""
        inThink = false
        return out
    }

    private fun emitText(text: String, out: MutableList<ChatEvent>) {
        var t = text
        if (stripLeadingWhitespace) {
            t = t.trimStart()
            if (t.isEmpty()) return
            stripLeadingWhitespace = false
        }
        if (t.isNotEmpty()) out += ChatEvent.Text(t)
    }

    private fun partialSuffix(s: String, tags: List<String>): Int {
        var best = 0
        for (tag in tags) for (len in minOf(tag.length - 1, s.length) downTo 1) {
            if (len > best && s.endsWith(tag.substring(0, len))) { best = len; break }
        }
        return best
    }

    private companion object {
        val TAGS = listOf("<think>" to "</think>", "[THINK]" to "[/THINK]")
    }
}
