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

    /** 0.24.2: an empty choice (after an update) is star02 for a woman or unknown, star05 for a man, not the first. */
    @Test fun ruVoiceForEmptyChoice() {
        val all = listOf("ru-RU-language", "ru-ru-x-dfc-local", CallVoice.RU_FEMALE, CallVoice.RU_MALE)
        org.junit.Assert.assertEquals(CallVoice.RU_FEMALE, CallVoice.ruVoiceFor("", "f", all))
        org.junit.Assert.assertEquals(CallVoice.RU_FEMALE, CallVoice.ruVoiceFor("", "", all))
        org.junit.Assert.assertEquals(CallVoice.RU_MALE, CallVoice.ruVoiceFor("", "m", all))
        org.junit.Assert.assertEquals("ru-ru-x-dfc-local", CallVoice.ruVoiceFor("ru-ru-x-dfc-local", "f", all))
        org.junit.Assert.assertEquals(CallVoice.RU_FEMALE, CallVoice.ruVoiceFor("ru-ru-x-gone-local", "f", all))
        org.junit.Assert.assertEquals("ru-RU-language", CallVoice.ruVoiceFor("", "f", listOf("ru-RU-language")))
        org.junit.Assert.assertNull(CallVoice.ruVoiceFor("", "f", emptyList()))
    }

    /** 0.24.3: a long phrase in parts of up to 90 characters (the 277-character ad of 06.12 16:28). */
    @Test fun longPhraseInParts() {
        val ad = "Хотите сэкономить время, не ожидая на линии в приложении Maccabi Dent, ты можешь выполнить различные действия быстро и легко, скоординировать и отменить встречу, связаться с клиникой, ввести медицинский файл, присоединиться к листу ожидания, посмотреть очереди и многое другое."
        val parts = CallVoice.parts(ad)
        assertEquals(ad, parts.joinToString(" "))
        org.junit.Assert.assertTrue(parts.toString(), parts.all { it.length <= CallVoice.PART })
        org.junit.Assert.assertTrue(parts.size in 3..5)
        assertEquals(listOf("Звонки."), CallVoice.parts("Звонки."))
        val noCommas = "слово ".repeat(40).trim()
        assertEquals(noCommas, CallVoice.parts(noCommas).joinToString(" "))
        org.junit.Assert.assertTrue(CallVoice.parts(noCommas).all { it.length <= CallVoice.PART })
    }
}
