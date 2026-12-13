package com.markin.hebrewlive

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class WavTest {
    private fun le(b: ByteArray) = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)

    @Test fun monoHeaderAndSamples() {
        val out = ByteArrayOutputStream()
        val n = Wav.write(out, 16000, shortArrayOf(1, -2, 3))
        val b = le(out.toByteArray())
        assertEquals(44L + 6, n)
        assertEquals(50, out.size())
        assertEquals("RIFF", String(out.toByteArray(), 0, 4))
        assertEquals(42, b.getInt(4))
        assertEquals(1, b.getShort(22).toInt())        // channels
        assertEquals(16000, b.getInt(24))
        assertEquals(32000, b.getInt(28))              // bytes per second
        assertEquals(6, b.getInt(40))
        assertEquals(-2, b.getShort(46).toInt())
    }

    /** Both sides: the other side left, me right, interleaved; the shorter side ends in silence. */
    @Test fun stereoInterleavedAndPadded() {
        val out = ByteArrayOutputStream()
        Wav.write(out, 16000, shortArrayOf(10, 11, 12), shortArrayOf(20))
        val b = le(out.toByteArray())
        assertEquals(2, b.getShort(22).toInt())
        assertEquals(64000, b.getInt(28))
        assertEquals(4, b.getShort(32).toInt())        // block align
        assertEquals(12, b.getInt(40))
        val samples = (0 until 6).map { b.getShort(44 + it * 2).toInt() }
        assertEquals(listOf(10, 20, 11, 0, 12, 0), samples)
    }

    /** More than one chunk of 4096 frames. */
    @Test fun longRecording() {
        val out = ByteArrayOutputStream()
        val left = ShortArray(10_000) { (it % 100).toShort() }
        Wav.write(out, 16000, left)
        val b = le(out.toByteArray())
        assertEquals(44 + 20_000, out.size())
        assertEquals(9999 % 100, b.getShort(44 + 9999 * 2).toInt())
    }

    /** «Одной дорожкой» (0.34.0): both sides added, clipped, the shorter side padded with silence. */
    @Test fun mixAddsBothSidesAndClips() {
        assertEquals(listOf(30, 11, 32767, -32768), Wav.mix(shortArrayOf(10, 11, 30000, -30000), shortArrayOf(20, 0, 30000, -30000)).map { it.toInt() })
        assertEquals(listOf(1, 2, 3), Wav.mix(shortArrayOf(1), shortArrayOf(0, 2, 3)).map { it.toInt() })
    }
}
