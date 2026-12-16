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
        assertEquals(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY, RuVoice.attributes(true, "a11y").usage)
        assertEquals(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE, RuVoice.attributes(true, "guide").usage)
        assertEquals(AudioAttributes.USAGE_MEDIA, RuVoice.attributes(false, "a11y").usage)
    }

    @Test fun theVoiceStopsWhenTheCallEnds() {
        assertEquals(true, RuVoice.inCall(android.media.AudioManager.MODE_IN_CALL))
        assertEquals(true, RuVoice.inCall(android.media.AudioManager.MODE_IN_COMMUNICATION))
        assertEquals(false, RuVoice.inCall(android.media.AudioManager.MODE_NORMAL))
        assertEquals(false, RuVoice.inCall(android.media.AudioManager.MODE_RINGTONE))
    }

    @Test fun aPhraseThatWaitedIsReadFasterOrSkipped() {
        assertEquals(false to 1.5f, RuVoice.plan(1.0, 3, 1.5f))
        assertEquals(false to 1.5f * RuVoice.CATCH_UP, RuVoice.plan(5.0, 0, 1.5f))
        assertEquals(false to RuVoice.MAX_RATE, RuVoice.plan(5.0, 2, 2.0f))
        assertEquals(true to 1.5f, RuVoice.plan(11.0, 1, 1.5f))
        // the newest phrase is read however long it waited
        assertEquals(false, RuVoice.plan(30.0, 0, 1.5f).first)
    }
}
