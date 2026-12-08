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

/** What «Madam,» leaves masculine (Pixel 06.12 13:42), made feminine. */
class MyTextFeminineTest {
    @Test fun youInALaterClause() {
        // «I can speak Russian and you will hear everything in Hebrew»
        assertEquals("אני יכול לדבר רוסית ואת תשמעי הכל בעברית.", MyText.feminine("אני יכול לדבר רוסית ואתה תשמע הכל בעברית."))
        // «and now that you're told in Hebrew, you can hear it all in Russian»
        assertEquals("ועכשיו שאומרים לך שאת בעברית את יכולה לשמוע הכל ברוסית",
            MyText.feminine("ועכשיו שאומרים לך שאתה בעברית אתה יכול לשמוע הכל ברוסית"))
        // «I'll come at five, and you wait for me at the entrance»
        assertEquals("אני אבוא בחמש, ואת תחכי לי בכניסה.", MyText.feminine("אני אבוא בחמש, ואתה תחכה לי בכניסה."))
        // «and you can't even press»
        assertEquals("ואת אפילו לא יכולה ללחוץ", MyText.feminine("ואתה אפילו לא יכול ללחוץ"))
        // «are you sure?»
        assertEquals("את בטוחה?", MyText.feminine("אתה בטוח?"))
    }

    @Test fun leavesTheRestAlone() {
        // «I can», «always»: mine and not a verb
        assertEquals("אני יכול לבוא מחר.", MyText.feminine("אני יכול לבוא מחר."))
        assertEquals("את תמיד צודקת", MyText.feminine("אתה תמיד צודקת"))
        // already feminine
        assertEquals("את יכולה להתקשר אליי מחר?", MyText.feminine("את יכולה להתקשר אליי מחר?"))
    }
}
