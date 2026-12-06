package com.markin.hebrewlive

import android.speech.tts.TextToSpeech
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowTextToSpeech

/** «Рация» stops the Russian said to me at once (0.25.0, the call of 06.12 18:47). */
@RunWith(AndroidJUnit4::class)
@org.robolectric.annotation.Config(sdk = [35], application = android.app.Application::class)
class RadioStopTest {
    private fun voice(): Pair<CallVoice, ShadowTextToSpeech> {
        val v = CallVoice(ApplicationProvider.getApplicationContext())
        v.start {}
        val f = CallVoice::class.java.getDeclaredField("tts").apply { isAccessible = true }
        return v to shadowOf(f.get(v) as TextToSpeech)
    }

    /** 18:47:45: the next phrase was taken 39 ms before the press and spoken 276 ms after it. Now it is not spoken. */
    @Test fun pressBetweenTakingAndSpeaking() {
        val (v, shadow) = voice()
        v.beforeSpeak = { v.beforeSpeak = null; assertTrue(v.stopLocal()) }
        v.sayLocal("В вашем сервисе, система маршрутизации вызова.", "ru")
        assertNull(shadow.lastSpokenText)
        assertFalse(v.speakingLocal)
    }

    /** A press while a phrase sounds stops it and drops what waits; the next phrase after it is said as usual. */
    @Test fun pressWhileSpeaking() {
        val (v, shadow) = voice()
        v.sayLocal("Добро пожаловать.", "ru")
        assertEquals("Добро пожаловать.", shadow.lastSpokenText)
        v.sayLocal("ноль — получите ссылку", "ru", card = 4, menuDigit = '0')
        assertTrue(v.speakingLocal)
        assertTrue(v.stopLocal())
        assertTrue(shadow.isStopped)
        assertFalse(v.speakingLocal)
        assertFalse(v.stopLocal())
        v.sayLocal("Нажмите 2.", "ru")
        assertEquals("Нажмите 2.", shadow.lastSpokenText)
    }
}
