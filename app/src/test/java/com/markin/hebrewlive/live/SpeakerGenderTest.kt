package com.markin.hebrewlive.live

import com.markin.hebrewlive.MyVoice
import org.junit.Assert.assertEquals
import org.junit.Test

/** Igor speaks as a man, Olya as a woman (10.12): my own present forms follow the speaker's gender. */
class SpeakerGenderTest {
    @Test fun womanSpeaking() {
        assertEquals("אני יכולה לבוא מחר.", MyText.feminineMe("אני יכול לבוא מחר."))
        assertEquals("אני לא צריכה את זה", MyText.feminineMe("אני לא צריך את זה"))
        assertEquals("הייתי מוכנה", MyText.feminineMe("הייתי מוכן"))
        // the other side's forms are not mine
        assertEquals("אתה יכול לבוא", MyText.feminineMe("אתה יכול לבוא"))
        // already feminine stays
        assertEquals("אני יכולה", MyText.feminineMe("אני יכולה"))
    }

    @Test fun pickByGender() {
        assertEquals("אני יכולה", MyText.me("אני יכול", "f"))
        assertEquals("אני יכול", MyText.me("אני יכולה", "m"))
        assertEquals("אני יכול", MyText.me("אני יכולה", null))
    }

    @Test fun intro() {
        assertEquals("אני מדברת דרך מתרגם.", MyVoice.intro("f"))
        assertEquals("אני מדבר דרך מתרגם.", MyVoice.intro("m"))
    }
}
