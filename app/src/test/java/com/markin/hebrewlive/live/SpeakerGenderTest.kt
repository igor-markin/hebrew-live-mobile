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

    /** 10.12 12:48: «как мне правильно соединиться с оператором» went out as «איך אני מתחברת». */
    @Test fun manSpeakingMoreVerbs() {
        assertEquals("איך אני מתחבר עם המפעיל?", MyText.masculineMe("איך אני מתחברת עם המפעיל?"))
        assertEquals("אני מצטער", MyText.masculineMe("אני מצטערת"))
        assertEquals("אני לא מסביר טוב", MyText.masculineMe("אני לא מסבירה טוב"))
        assertEquals("אני כותב לך", MyText.masculineMe("אני כותבת לך"))
        // the last letter in its final form
        assertEquals("אני משלם", MyText.masculineMe("אני משלמת"))
        assertEquals("אני מזמין תור", MyText.masculineMe("אני מזמינה תור"))
        // «from» + a place or a company is not a verb
        assertEquals("אני ממשפחת כהן", MyText.masculineMe("אני ממשפחת כהן"))
        assertEquals("אני מחיפה", MyText.masculineMe("אני מחיפה"))
        assertEquals("אני מחברת ביטוח", MyText.masculineMe("אני מחברת ביטוח"))
        // and a woman's forms from the same list
        assertEquals("אני מתחברת", MyText.feminineMe("אני מתחבר"))
        // already masculine, and words of other shapes, stay
        assertEquals("אני מקווה", MyText.masculineMe("אני מקווה"))
        assertEquals("אני מתחבר", MyText.masculineMe("אני מתחבר"))
        assertEquals("אני בבית", MyText.masculineMe("אני בבית"))
        // not after «אני»: the other side's forms are not mine
        assertEquals("את מתחברת", MyText.masculineMe("את מתחברת"))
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
