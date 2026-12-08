package com.markin.hebrewlive.live

import org.junit.Assert.assertEquals
import org.junit.Test

/** 0.26.4 (Igor 07.12, card «3.0 и правка 'клинуть'»): en→ru 3.0's «нажмите 2 клинуть 2», and only that. */
class ClickTwiceTest {
    @Test fun theRepeatedKeyGoes() = assertEquals("Чтобы назначить существующую дату назначения, нажмите 2.",
        TranslatorText.russian("Чтобы назначить существующую дату назначения, нажмите 2 клинуть 2."))

    @Test fun capitalAndStarStay() {
        assertEquals("Нажмите 7, чтобы продолжить", TranslatorText.russian("Нажмите 7 клинуть 7, чтобы продолжить"))
        assertEquals("нажмите *", TranslatorText.russian("нажмите * клинуть *"))
    }

    @Test fun anotherDigitStays() = assertEquals("нажмите 2 клинуть 3", TranslatorText.russian("нажмите 2 клинуть 3"))

    @Test fun aLongerNumberIsNotTheSame() = assertEquals("нажмите 2 клинуть 23", TranslatorText.russian("нажмите 2 клинуть 23"))

    @Test fun otherFormsStay() {
        assertEquals("клинуть 2", TranslatorText.russian("клинуть 2"))
        assertEquals("нажмите 2 клинните 2", TranslatorText.russian("нажмите 2 клинните 2"))
        assertEquals("нажмите 2, клинуть 2", TranslatorText.russian("нажмите 2, клинуть 2"))
    }
}
