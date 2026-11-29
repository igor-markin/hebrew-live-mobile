package com.markin.hebrewlive.live

import org.junit.Assert.assertEquals
import org.junit.Test

/** Issue #3: both models wrote «понедельник» for ראשון (Maccabi Dent calls, 28.11). The guard puts the day back. */
class WeekdaySundayTest {
    private fun fixed(he: String, ru: String) = WeekdayGuard.fix(he, ru).first

    @Test fun sundayAsMonday() =
        assertEquals("Клиники открыты в воскресенье с 8:00.", fixed("המרפאות פתוחות ביום ראשון משמונה בבוקר", "Клиники открыты в понедельник с 8:00."))

    @Test fun rangeFromSunday() =
        assertEquals("с воскресенья по четверг", fixed("בימים ראשון עד חמישי", "с понедельника по четверг"))

    @Test fun letterRangeFromSunday() =
        assertEquals("с воскресенья по четверг", fixed("בימים א' עד ה'", "с понедельника по четверг"))

    @Test fun rightDayStays() =
        assertEquals("в воскресенье", fixed("ביום ראשון", "в воскресенье"))

    @Test fun firstWithoutDayIsNoDay() =
        assertEquals("первый в очереди", fixed("ראשון בתור", "первый в очереди"))
}
