package app.freeraven.inference.speech

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioFramingTest {
    @Test
    fun pcm16ConvertsToUnitRange() {
        val out = Pcm16.toFloat(shortArrayOf(0, Short.MAX_VALUE, Short.MIN_VALUE, 16384, -16384))
        assertArrayEquals(floatArrayOf(0f, 32767f / 32768f, -1f, 0.5f, -0.5f), out, 0f)
    }

    @Test
    fun pcm16HonoursCount() {
        assertEquals(2, Pcm16.toFloat(shortArrayOf(1, 2, 3), 2).size)
    }

    @Test(expected = IllegalArgumentException::class)
    fun pcm16RejectsBadCount() {
        Pcm16.toFloat(shortArrayOf(1), 2)
    }

    @Test
    fun assemblerBuildsFixedFramesFromPartialReads() {
        val asm = FrameAssembler(4)
        val src = ShortArray(10) { (it * 1000).toShort() }
        assertTrue(asm.push(src, 3).isEmpty())
        assertEquals(3, asm.pending)
        val two = asm.push(src.copyOfRange(3, 10), 7) // 3 + 7 = 10 samples -> 2 frames, 2 left
        assertEquals(2, two.size)
        assertEquals(2, asm.pending)
        assertArrayEquals(FloatArray(4) { it * 1000 / 32768f }, two[0], 0f)
        assertArrayEquals(FloatArray(4) { (it + 4) * 1000 / 32768f }, two[1], 0f)
        val next = asm.push(src, 2)
        assertEquals(1, next.size)
        assertArrayEquals(floatArrayOf(8000 / 32768f, 9000 / 32768f, 0f, 1000 / 32768f), next[0], 0f)
    }

    @Test
    fun assemblerReturnsDistinctArrays() {
        val asm = FrameAssembler(2)
        val frames = asm.push(shortArrayOf(1, 2, 3, 4))
        assertEquals(2, frames.size)
        assertTrue(frames[0] !== frames[1])
        assertEquals(1 / 32768f, frames[0][0])
    }

    @Test
    fun assemblerIgnoresZeroCountAndClears() {
        val asm = FrameAssembler(512)
        assertTrue(asm.push(ShortArray(512), 0).isEmpty())
        asm.push(ShortArray(100))
        asm.clear()
        assertEquals(0, asm.pending)
        assertEquals(1, asm.push(ShortArray(512)).size)
    }
}
