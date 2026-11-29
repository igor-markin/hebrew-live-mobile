package com.markin.hebrewlive.live

import org.junit.Assert.assertEquals
import org.junit.Test

/** The schedule from the Maccabi Dent call of 28.11 stalled the card for 15 s on the second ":00". */
class NumberGuardClockTest {
    private val source = "מועדי פעילות המוקד הינם בימים א' עד ה' בין השעות שמונה בבוקר לשמונה בערב"

    @Test fun secondDoubleZeroIsNotAnUnsaidZero() {
        val words = "с 8:00 до 20:00".split(" ")
        assertEquals(null, NumberGuard.unheard(source, "Центр работает с воскресенья по четверг", words))
    }

    @Test fun repeatedHalfHourIsAllowedWhenSaid() {
        val src = "בין השעות שמונה וחצי לשמונה וחצי בערב"
        assertEquals(null, NumberGuard.unheard(src, "", "с 8:30 до 20:30".split(" ")))
    }

    @Test fun anUnsaidHourIsStillHeldBack() {
        // "9" was never said: the guard must still stop at it.
        assertEquals(1, NumberGuard.unheard(source, "", "с 9:00 до 20:00".split(" ")))
    }
}
