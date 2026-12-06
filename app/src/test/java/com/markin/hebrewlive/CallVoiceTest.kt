package com.markin.hebrewlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class CallVoiceTest {
    private fun wav(rate: Int, channels: Int = 1, bits: Int = 16, extra: Int = 0): ByteArray {
        val b = ByteBuffer.allocate(44 + extra + 8 + 4).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(0).put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(channels.toShort()).putInt(rate)
            .putInt(rate * 2 * channels).putShort((2 * channels).toShort()).putShort(bits.toShort())
        if (extra > 0) { b.put("LIST".toByteArray()).putInt(extra - 8); repeat(extra - 8) { b.put(0) } }
        b.put("data".toByteArray()).putInt(4).putInt(0)
        return b.array()
    }

    /** The TTS engine's file: where the samples start and their rate; another chunk before «data» is skipped. */
    @Test fun header() {
        assertEquals(44 to 24000, CallVoice.wavHeader(wav(24000)))
        assertEquals(64 to 22050, CallVoice.wavHeader(wav(22050, extra = 20)))
        assertNull(CallVoice.wavHeader(wav(24000, channels = 2)))
        assertNull(CallVoice.wavHeader(ByteArray(10)))
    }

    /** A call through the app (MODE_CALL_REDIRECT, 5) is still a call: the session must not end (Pixel 06.12 12:20). */
    @Test fun redirectIsACall() {
        org.junit.Assert.assertTrue(inCall(2))
        org.junit.Assert.assertTrue(inCall(5))
        org.junit.Assert.assertFalse(inCall(0))
        org.junit.Assert.assertFalse(inCall(3))
    }
}
