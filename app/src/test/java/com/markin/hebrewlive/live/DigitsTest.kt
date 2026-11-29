package com.markin.hebrewlive.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DigitsTest {
    @Test fun dictatedNumberKeepsEveryDigit() {
        // A made-up number, with the recognizer's clipped forms of שלוש and שמונה.
        assertEquals("3 7, 0, 8, 2, 1", LiveText.dictatedDigits("לוש שבע, אפס, מונה, שתיים, אחת"))
    }

    @Test fun countingIsDigitsToo() {
        assertEquals("1, 2, 3, 4, 5, 6", LiveText.dictatedDigits("אחד, שתיים, שלוש, ארבע, חמש, שש"))
    }

    @Test fun aSentenceWithNumbersGoesToTheModel() {
        assertNull(LiveText.dictatedDigits("הקישו חמש"))
        assertNull(LiveText.dictatedDigits("בין השעות שמונה בבוקר לשמונה בערב"))
        assertNull(LiveText.dictatedDigits("שלוש ארבע"))   // two words: too few to be sure
    }
}
