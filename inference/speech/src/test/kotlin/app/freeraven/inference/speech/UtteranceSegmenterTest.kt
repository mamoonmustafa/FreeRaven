package app.freeraven.inference.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UtteranceSegmenterTest {
    private val frame = VoiceActivityDetector.FRAME_SAMPLES // 512 samples = 32 ms

    /** Frame whose samples all equal [marker], so tests can see which frames ended up in an utterance. */
    private fun f(marker: Float = 0f) = FloatArray(frame) { marker }

    private fun framesFor(ms: Int) = ms * SAMPLE_RATE / 1000 / frame

    private fun feed(seg: UtteranceSegmenter, count: Int, prob: Float, marker: Float = 0f): List<Utterance> =
        (0 until count).mapNotNull { seg.accept(f(marker), prob) }

    @Test
    fun silenceOnlyGivesNothing() {
        val seg = UtteranceSegmenter()
        assertTrue(feed(seg, 200, 0.05f).isEmpty())
        assertNull(seg.flush())
    }

    @Test
    fun shortBurstIsDropped() {
        val seg = UtteranceSegmenter(SegmenterConfig(minSpeechMs = 250))
        val out = feed(seg, 10, 0f) + feed(seg, 3, 0.9f) + feed(seg, 40, 0f) // 96 ms of speech
        assertTrue(out.isEmpty())
        assertTrue(!seg.isSpeaking)
    }

    @Test
    fun speechThenSilenceGivesOneUtteranceWithPreRollAndPostRoll() {
        val config = SegmenterConfig(preRollMs = 300, postRollMs = 300, endSilenceMs = 700, minSpeechMs = 250)
        val seg = UtteranceSegmenter(config)
        val out = feed(seg, 20, 0f, marker = 0.1f) + // 640 ms of lead-in
            feed(seg, 30, 0.9f, marker = 0.5f) + // 960 ms of speech
            feed(seg, 40, 0f, marker = 0.2f) // silence (ends after 700 ms)
        assertEquals(1, out.size)
        val u = out.single()
        assertEquals(Utterance.EndReason.SILENCE, u.endReason)

        // Pre-roll: the newest lead-in frames covering at least 300 ms (10 frames = 320 ms).
        val preFrames = 10
        // Post-roll: whole silent frames up to 300 ms (9 frames = 288 ms).
        val postFrames = 9
        assertEquals((preFrames + 30 + postFrames) * frame, u.pcm.size)
        assertEquals(0.1f, u.pcm.first())
        assertEquals(0.5f, u.pcm[preFrames * frame])
        assertEquals(0.2f, u.pcm.last())
        assertEquals((20 - preFrames) * frame * 1000L / SAMPLE_RATE, u.startMs)
        assertEquals(u.startMs + u.pcm.size * 1000L / SAMPLE_RATE, u.endMs)
    }

    @Test
    fun utteranceEndsExactlyAfterEndSilence() {
        val seg = UtteranceSegmenter(SegmenterConfig(endSilenceMs = 320, preRollMs = 0))
        assertTrue(feed(seg, 20, 0.9f).isEmpty())
        // 320 ms = 10 frames: the 10th silent frame completes the utterance.
        assertTrue(feed(seg, 9, 0f).isEmpty())
        assertNotNull(seg.accept(f(), 0f))
    }

    @Test
    fun hysteresisKeepsHoveringProbabilityInOneUtterance() {
        val seg = UtteranceSegmenter(SegmenterConfig(startThreshold = 0.5f, endThreshold = 0.35f, endSilenceMs = 200))
        val out = ArrayList<Utterance>()
        out += feed(seg, 5, 0.9f)
        // Hovers between the two thresholds for 3 s: still speech.
        repeat(framesFor(3000)) { i -> seg.accept(f(), if (i % 2 == 0) 0.4f else 0.45f)?.let { out += it } }
        assertTrue(out.isEmpty())
        assertTrue(seg.isSpeaking)
        out += feed(seg, 10, 0f)
        assertEquals(1, out.size)
    }

    @Test
    fun probabilityBelowStartThresholdNeverStartsSpeech() {
        val seg = UtteranceSegmenter(SegmenterConfig(startThreshold = 0.5f, endThreshold = 0.35f))
        assertTrue(feed(seg, 100, 0.45f).isEmpty())
        assertTrue(!seg.isSpeaking)
    }

    @Test
    fun maxLengthSplitsAndContinues() {
        val config = SegmenterConfig(maxUtteranceMs = 1024, preRollMs = 0, postRollMs = 0, minSpeechMs = 100)
        val seg = UtteranceSegmenter(config)
        // 1024 ms = 32 frames. 80 frames of continuous speech: cut at 32 and 64, rest on flush.
        val out = feed(seg, 80, 0.9f).toMutableList()
        assertEquals(2, out.size)
        out.forEach {
            assertEquals(Utterance.EndReason.MAX_LENGTH, it.endReason)
            assertEquals(32 * frame, it.pcm.size)
        }
        assertEquals(0L, out[0].startMs)
        assertEquals(out[0].endMs, out[1].startMs)
        assertTrue(seg.isSpeaking)
        val last = seg.flush()
        assertNotNull(last)
        assertEquals(Utterance.EndReason.FLUSH, last!!.endReason)
        assertEquals(16 * frame, last.pcm.size)
        assertEquals(out[1].endMs, last.startMs)
    }

    @Test
    fun silenceAfterMaxLengthCutIsDropped() {
        val config = SegmenterConfig(maxUtteranceMs = 1024, preRollMs = 0, endSilenceMs = 320)
        val seg = UtteranceSegmenter(config)
        val out = feed(seg, 32, 0.9f) + feed(seg, 20, 0f)
        assertEquals(1, out.size)
        assertTrue(!seg.isSpeaking)
    }

    @Test
    fun flushReturnsUtteranceInProgress() {
        val seg = UtteranceSegmenter(SegmenterConfig(preRollMs = 0, postRollMs = 0))
        feed(seg, 20, 0.9f)
        feed(seg, 3, 0f)
        val u = seg.flush()
        assertNotNull(u)
        assertEquals(Utterance.EndReason.FLUSH, u!!.endReason)
        assertEquals(20 * frame, u.pcm.size) // trailing silence beyond the (zero) post-roll trimmed
        assertNull(seg.flush())
    }

    @Test
    fun twoUtterancesHaveIncreasingTimestamps() {
        val seg = UtteranceSegmenter(SegmenterConfig(endSilenceMs = 320))
        val out = feed(seg, 10, 0f) + feed(seg, 20, 0.9f) + feed(seg, 30, 0f) + feed(seg, 20, 0.9f) + feed(seg, 30, 0f)
        assertEquals(2, out.size)
        assertTrue(out[1].startMs >= out[0].endMs)
    }

    @Test
    fun resetClearsPositionAndState() {
        val seg = UtteranceSegmenter(SegmenterConfig(preRollMs = 0))
        feed(seg, 50, 0f)
        feed(seg, 10, 0.9f)
        seg.reset()
        assertTrue(!seg.isSpeaking)
        val out = feed(seg, 20, 0.9f) + feed(seg, 40, 0f)
        assertEquals(0L, out.single().startMs)
    }
}
