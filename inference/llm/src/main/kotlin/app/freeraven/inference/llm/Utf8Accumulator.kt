package app.freeraven.inference.llm

/**
 * Turns a stream of byte chunks into text without breaking multi-byte UTF-8
 * characters. A token can end halfway through a character (common with emoji
 * and non-Latin scripts); the incomplete tail is held back until the next
 * chunk completes it.
 */
class Utf8Accumulator {
    private var pending = ByteArray(0)

    /** Returns all text that is complete so far (possibly empty). */
    fun append(chunk: ByteArray): String {
        val bytes = if (pending.isEmpty()) chunk else pending + chunk
        val cut = completePrefixLength(bytes)
        pending = bytes.copyOfRange(cut, bytes.size)
        return if (cut == 0) "" else String(bytes, 0, cut, Charsets.UTF_8)
    }

    /** Text still held back; decoded with replacement characters if invalid. */
    fun flush(): String {
        val rest = pending
        pending = ByteArray(0)
        return if (rest.isEmpty()) "" else String(rest, Charsets.UTF_8)
    }

    companion object {
        /**
         * Length of the longest prefix that does not end inside a UTF-8 sequence.
         * Invalid bytes are let through (the decoder replaces them) so a bad
         * byte can never stall the stream.
         */
        fun completePrefixLength(b: ByteArray): Int {
            val n = b.size
            // Walk back over at most 3 continuation bytes to the last lead byte.
            var i = n - 1
            var back = 0
            while (i >= 0 && back < 4) {
                val c = b[i].toInt() and 0xFF
                if (c and 0xC0 != 0x80) {
                    val need = when {
                        c < 0x80 -> 1
                        c and 0xE0 == 0xC0 -> 2
                        c and 0xF0 == 0xE0 -> 3
                        c and 0xF8 == 0xF0 -> 4
                        else -> 1 // invalid lead byte: emit it
                    }
                    return if (n - i >= need) n else i
                }
                i--
                back++
            }
            return n // only continuation bytes: invalid, emit
        }
    }
}
