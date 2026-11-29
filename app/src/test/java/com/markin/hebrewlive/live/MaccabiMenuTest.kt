package com.markin.hebrewlive.live

import org.junit.Assert.assertEquals
import org.junit.Test

/** Slips from the Maccabi *3555 call on the Pixel, 28.11. */
class MaccabiMenuTest {
    @Test fun pleasePressHeardAsAnnaPressed() {
        assertEquals("אנא הקישו 4, והזמנת", MenuWords.fix("אנה הקיש ארבעה, והזמנת"))
    }

    @Test fun pressAndOneAsOneWord() {
        assertEquals("אנא הקישו-1, ללכד", MenuWords.fix("אנה הקישוחת, ללכד"))
    }

    @Test fun maccabiPharm() {
        assertEquals("והזמנת תרופות ממכבי פארם, אנא", LiveText.heardFix("והזמנת תרופות ממכבי פעם, אנא"))
        assertEquals("תרופות מכבי פארם אנא", LiveText.heardFix("תרופות מכבי פעם אנא"))
    }

    @Test fun greetingIsNotPeace() {
        assertEquals(listOf("Маккаби,", "здравствуйте,", "я", "Ая."),
            LiveText.greetingWords("מכבי, שלום, אני איה.", listOf("Маккаби,", "мир,", "я", "Ая.")))
        assertEquals(listOf("мир"), LiveText.greetingWords("מכבי בן-שלום, המרפאות סגורות", listOf("мир")))
    }
}
