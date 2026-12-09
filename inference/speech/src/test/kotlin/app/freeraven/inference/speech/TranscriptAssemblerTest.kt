package app.freeraven.inference.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class TranscriptAssemblerTest {
    private fun seg(t0: Long, t1: Long, text: String) = RawSegment(t0, t1, text.toByteArray(Charsets.UTF_8))

    @Test
    fun joinsSegmentsAndConvertsCentiseconds() {
        val t = TranscriptAssembler.assemble(listOf(seg(0, 150, " Hello there."), seg(150, 320, " How are you?")), 4000)
        assertEquals("Hello there. How are you?", t.text)
        assertEquals(listOf(TranscriptSegment(0, 1500, "Hello there."), TranscriptSegment(1500, 3200, "How are you?")), t.segments)
        assertEquals(4000, t.durationMs)
    }

    @Test
    fun characterSplitAcrossSegmentsIsKeptWhole() {
        // "café 😀 ok": split the bytes of the emoji (4 bytes) between two segments.
        val bytes = " café 😀 ok".toByteArray(Charsets.UTF_8)
        val emojiStart = " café ".toByteArray(Charsets.UTF_8).size
        val a = RawSegment(0, 100, bytes.copyOfRange(0, emojiStart + 2))
        val b = RawSegment(100, 200, bytes.copyOfRange(emojiStart + 2, bytes.size))
        val t = TranscriptAssembler.assemble(listOf(a, b), 2000)
        assertEquals("café 😀 ok", t.text)
        assertEquals(listOf("café 😀", "ok"), t.segments.map { it.text })
    }

    @Test
    fun timesAreClampedToUnpaddedDuration() {
        val t = TranscriptAssembler.assemble(listOf(seg(20, 100, " Hi")), 600)
        assertEquals(TranscriptSegment(200, 600, "Hi"), t.segments.single())
    }

    @Test
    fun blankSegmentsAreSkipped() {
        val t = TranscriptAssembler.assemble(listOf(seg(0, 50, "  "), seg(50, 100, " Yes")), 1000)
        assertEquals(listOf("Yes"), t.segments.map { it.text })
        assertEquals("Yes", t.text)
    }

    @Test
    fun emptyResult() {
        val t = TranscriptAssembler.assemble(emptyList(), 1234)
        assertEquals("", t.text)
        assertEquals(emptyList<TranscriptSegment>(), t.segments)
    }

    @Test
    fun shortAudioIsPaddedToOneSecond() {
        val pcm = FloatArray(4000) { 0.25f }
        val padded = TranscriptAssembler.padForWhisper(pcm)
        assertEquals(SAMPLE_RATE, padded.size)
        assertEquals(0.25f, padded[3999])
        assertEquals(0f, padded[4000])
        val long = FloatArray(SAMPLE_RATE * 2)
        assertSame(long, TranscriptAssembler.padForWhisper(long))
        assertEquals(250L, TranscriptAssembler.durationMs(4000))
    }
}
