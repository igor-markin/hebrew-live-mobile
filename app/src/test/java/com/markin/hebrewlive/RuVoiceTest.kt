package com.markin.hebrewlive

import android.media.AudioAttributes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RuVoiceTest {
    @Test fun spokenDropsTheOtherLanguageMark() {
        assertEquals("Для обслуживания нажмите три", RuVoice.spoken("[другой язык] Для обслуживания нажмите три"))
        assertNull(RuVoice.spoken("[другой язык]"))
        assertNull(RuVoice.spoken("…"))
        assertEquals("Нажмите 1.", RuVoice.spoken("Нажмите 1."))
    }

    @Test fun inACallTheVoiceGoesWhereTheCallIsHeard() {
        assertEquals(AudioAttributes.USAGE_VOICE_COMMUNICATION, RuVoice.attributes(true).usage)
        assertEquals(AudioAttributes.USAGE_MEDIA, RuVoice.attributes(false).usage)
    }
}
