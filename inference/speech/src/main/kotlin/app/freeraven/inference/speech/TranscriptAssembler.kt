package app.freeraven.inference.speech

/** One whisper segment as returned by the native layer: times in centiseconds, text as UTF-8 bytes. */
internal class RawSegment(val startCs: Long, val endCs: Long, val utf8: ByteArray)

/** Pure helpers between whisper's raw output and the [Transcript] contract. */
internal object TranscriptAssembler {

    /** whisper.cpp hallucinates more on clips under a second; it is padded with silence up to this. */
    const val MIN_SAMPLES = SAMPLE_RATE

    /** Returns [pcm] padded with trailing silence to at least [MIN_SAMPLES] (or [pcm] itself). */
    fun padForWhisper(pcm: FloatArray): FloatArray =
        if (pcm.size >= MIN_SAMPLES) pcm else pcm.copyOf(MIN_SAMPLES)

    /**
     * Builds a [Transcript]. The segments' bytes are decoded as one UTF-8 string, since
     * a multi-byte character can be split across two segments; each segment boundary is
     * moved forward past continuation bytes so every segment holds whole characters.
     * Times are converted to ms and clamped to [durationMs] (the unpadded length).
     */
    fun assemble(segments: List<RawSegment>, durationMs: Long): Transcript {
        val total = segments.sumOf { it.utf8.size }
        val all = ByteArray(total)
        val starts = IntArray(segments.size + 1)
        var offset = 0
        segments.forEachIndexed { i, s ->
            starts[i] = offset
            s.utf8.copyInto(all, offset)
            offset += s.utf8.size
        }
        starts[segments.size] = total
        for (i in 1 until segments.size) {
            var b = starts[i]
            while (b < total && isContinuation(all[b])) b++
            starts[i] = b
        }
        // Boundaries never move past the next one, since each was moved by the same rule.
        for (i in 1..segments.size) if (starts[i] < starts[i - 1]) starts[i] = starts[i - 1]

        val out = ArrayList<TranscriptSegment>(segments.size)
        segments.forEachIndexed { i, s ->
            val text = String(all, starts[i], starts[i + 1] - starts[i], Charsets.UTF_8).trim()
            if (text.isNotEmpty()) {
                val start = (s.startCs * 10).coerceIn(0, durationMs)
                val end = (s.endCs * 10).coerceIn(start, durationMs)
                out += TranscriptSegment(start, end, text)
            }
        }
        val text = String(all, Charsets.UTF_8).trim()
        return Transcript(text = text, segments = out, durationMs = durationMs)
    }

    fun durationMs(samples: Int): Long = samples * 1000L / SAMPLE_RATE

    private fun isContinuation(b: Byte): Boolean = (b.toInt() and 0xC0) == 0x80
}
