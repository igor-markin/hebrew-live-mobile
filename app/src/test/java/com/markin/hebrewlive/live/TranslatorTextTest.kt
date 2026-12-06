package com.markin.hebrewlive.live

import org.junit.Assert.assertEquals
import org.junit.Test

/** Numbers and menus as the small models understand them (0.20.0, cases of the 20 phrases of 05.12). */
class TranslatorTextTest {
    private fun he(s: String) = TranslatorText.hebrew(s)

    @Test fun menuPressAndOneItemASentence() = assertEquals(
        "לביטוח נסיעות לחו\"ל לחצו 4. לביטוחי חיים ובריאות לחצו 5. לביטוח משכנתה לחצו 6.",
        he("לביטוח נסיעות לחו\"ל יש להקיש ארבעה, לביטוחי חיים ובריאות יש להקיש חמש, לביטוח משכנתה יש להקיש שש."))

    @Test fun pressJoined() = assertEquals("לחצו 4 לשירות", he("הקישו-4 לשירות"))

    @Test fun rangeAndMisheardTwelve() = assertEquals(
        "וביום שישי בין 8 ל-12 בצהריים.", he("וביום שישי בין שמונה לשתם עשרה בצהריים."))

    @Test fun yearInWords() = assertEquals("המלחמה מסתיימת ב-88, העניין", he("המלחמה מסתיימת בשמונים ושמונה, העניין"))

    @Test fun halfPast() = assertEquals("התור שלך ביום שני בשעה 10:30", he("התור שלך ביום שני בשעה עשר וחצי"))

    @Test fun compounds() {
        assertEquals("עלה 325 שקלים", he("עלה שלוש מאות עשרים וחמישה שקלים"))
        assertEquals("5200", he("חמשת אלפים ומאתיים"))
        assertEquals("12 חודשים ושתי שנים", he("שנים עשר חודשים ושתי שנים"))
    }

    /** A unit alone, Monday, a town, «the century» stay words. */
    @Test fun leftAlone() {
        for (s in listOf("יש לי שלושה ילדים ואחד מהם בבית", "המאה ה-20 ובאר שבע", "ביום שני בבוקר", "אני בא אחד אחד"))
            assertEquals(s, he(s))
    }

    /** Counting (Pixel 06.12 10:50: «Один, два, …, девять, 10»): a list is digits throughout. */
    @Test fun list() {
        assertEquals("1, 2, 3, 4, 5, 6, 7, 8, 9, 10", he("אחת, שתיים, שלוש, ארבע, חמש, שש, שבע, שמונה, תשע, עשר"))
        assertEquals("יש לי שלושה ילדים, אחד בבית", he("יש לי שלושה ילדים, אחד בבית"))
    }

    @Test fun russian() {
        assertEquals("Стоимость 150 шекелей, нажмите 9, Google", TranslatorText.russian("Стоимость 150 НИШ, нажмите Nine, Google"))
        assertEquals("Press Nine", TranslatorText.russian("Press Nine"))
    }
}
