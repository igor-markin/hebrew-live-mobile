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

    @Test fun theAddressFollowsTheOtherSide() {
        assertEquals("Madam, ", MyText.label("f"))
        assertEquals("Sir, ", MyText.label("m"))
        assertEquals("Sir, ", MyText.label(null))   // unknown: Hebrew's default, the masculine
    }

    /** Outputs of the phone's en→he model with the address in front (host build, 06.12). */
    @Test fun theAddressIsCutOff() {
        // «Madam, can you call me back tomorrow?»
        assertEquals("את יכולה להתקשר אליי מחר?", MyText.cutLabel("גברתי, את יכולה להתקשר אליי מחר?"))
        // «Sir, wait a minute, I'll check.»
        assertEquals("חכה רגע, אני אבדוק.", MyText.cutLabel("אדוני, חכה רגע, אני אבדוק."))
        // no address in the Hebrew: the caller translates without it
        assertNull(MyText.cutLabel("את יכולה להתקשר אליי מחר?"))
        assertNull(MyText.cutLabel("גברתי,"))
    }
}
