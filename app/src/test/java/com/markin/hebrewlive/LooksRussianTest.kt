package com.markin.hebrewlive

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Translator.looksRussian: the check phrase of a load (MainActivity.CHECK_PHRASE) tells a working GPU from garbage. */
class LooksRussianTest {
    @Test fun translation() =
        assertTrue(Translator.looksRussian("Здравствуйте, я хочу записаться к стоматологу во вторник в 10:00 утра."))

    @Test fun withLatinName() = assertTrue(Translator.looksRussian("Я живу в Кармиэле и работаю в Google."))

    @Test fun garbageOfTheGpu() = assertFalse(Translator.looksRussian("Ин什么是फ्रा设施ের"))

    @Test fun hebrewEcho() = assertFalse(Translator.looksRussian("שלום, אני רוצה לקבוע תור"))

    @Test fun empty() = assertFalse(Translator.looksRussian("  ... "))
}
