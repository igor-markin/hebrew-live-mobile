package com.markin.hebrewlive.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** My own Russian phrase on its way into Hebrew (0.22, Igor 06.12). */
class MyTextTest {
    @Test fun aSentenceFromVosk() {
        assertEquals("Я приду завтра.", MyText.sentence("я приду завтра"))
        assertEquals("Можно завтра в десять?", MyText.sentence("можно завтра в десять"))
        assertEquals("Где это находится?", MyText.sentence("  где   это находится "))
        assertEquals("Ты придёшь ли завтра?", MyText.sentence("ты придёшь ли завтра"))
        assertEquals("Хорошо.", MyText.sentence("хорошо"))
        assertEquals("", MyText.sentence("   "))
    }

    @Test fun theLabelFollowsTheOtherSide() {
        assertEquals("I told her: ", MyText.label("f"))
        assertEquals("I told him: ", MyText.label("m"))
    }

    @Test fun theLabelIsCutOff() {
        // «I told her: can you call me back tomorrow?»
        assertEquals("את יכולה להתקשר אליי מחר?", MyText.cutLabel("אמרתי לה: את יכולה להתקשר אליי מחר?"))
        // «I told him: can you call me back tomorrow?»
        assertEquals("אתה יכול להתקשר אליי מחר?", MyText.cutLabel("אמרתי לו: אתה יכול להתקשר אליי מחר?"))
        // no label in the Hebrew: the caller translates without it
        assertNull(MyText.cutLabel("את יכולה להתקשר אליי מחר?"))
        assertNull(MyText.cutLabel("אמרתי לה:"))
    }
}
