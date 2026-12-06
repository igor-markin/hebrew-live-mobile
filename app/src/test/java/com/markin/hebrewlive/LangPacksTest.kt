package com.markin.hebrewlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The language sets of the translator (0.20.0) and the check phrase of a load. */
class LangPacksTest {
    @Test fun everyFileIsPinned() {
        for (p in LangPacks.ALL) for (f in p.files) {
            assertTrue(f.name, f.sha256.matches(Regex("[0-9a-f]{64}")))
            assertTrue(f.name, f.size > 100_000)
            assertTrue(f.url, f.url.startsWith(LangPacks.CDN) && f.attachment.isNotEmpty())
        }
    }

    @Test fun eachSetIsBothWaysWithEnglish() {
        assertEquals(setOf("heen", "enhe"), LangPacks.HE.pairs)
        assertEquals(setOf("enru", "ruen"), LangPacks.RU.pairs)
        for (p in LangPacks.ALL) for (pair in p.pairs)
            assertEquals(pair, setOf("model.bin", "lex.bin", "vocab.spm"), p.files.filter { it.pair == pair }.map { it.name }.toSet())
    }

    @Test fun aCallNeedsHebrewAndRussian() {
        assertEquals(listOf("he", "ru"), LangPacks.LIVE.map { it.lang })
        assertEquals(listOf("ru"), LangPacks.needed("en", "ru").map { it.lang })
        assertEquals(listOf("he"), LangPacks.needed("he", "en").map { it.lang })
    }

    @Test fun translation() =
        assertTrue(BergamotEngine.looksRussian("Здравствуйте, я хочу записаться к стоматологу во вторник в 10:00 утра."))

    @Test fun withLatinName() = assertTrue(BergamotEngine.looksRussian("Я живу в Кармиэле и работаю в Google."))

    @Test fun englishIsNotRussian() = assertFalse(BergamotEngine.looksRussian("Hello, I want to make an appointment"))

    @Test fun hebrewEcho() = assertFalse(BergamotEngine.looksRussian("שלום, אני רוצה לקבוע תור"))

    @Test fun empty() = assertFalse(BergamotEngine.looksRussian("  ... "))
}
