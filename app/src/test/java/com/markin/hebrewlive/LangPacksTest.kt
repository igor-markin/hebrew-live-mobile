package com.markin.hebrewlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The model sets of the translator (0.20.0; draft, final and Russian since 0.32.0) and the check phrase of a load. */
class LangPacksTest {
    @Test fun everyFileIsPinned() {
        for (p in LangPacks.ALL) for (f in p.files) {
            assertTrue(f.name, f.sha256.matches(Regex("[0-9a-f]{64}")))
            assertTrue(f.name, f.size > 100_000)
            assertTrue(f.url, f.url.startsWith("https://") && f.url == f.base + f.attachment && f.attachment.isNotEmpty())
        }
    }

    /** 0.32.0: one direction each: he→en (draft), he→en big (final) and en→ru 3.0; nothing the other way round. */
    @Test fun eachSetIsOneDirection() {
        assertEquals(setOf("heen"), LangPacks.HE.pairs)
        assertEquals(setOf("enru"), LangPacks.RU.pairs)
        assertEquals(setOf(LangPacks.HE_BIG_PAIR), LangPacks.HE_BIG.pairs)
        assertEquals(listOf("he", "he-big", "ru"), LangPacks.ALL.map { it.lang })
        for (p in listOf(LangPacks.HE, LangPacks.RU)) for (pair in p.pairs)
            assertEquals(pair, setOf("model.bin", "lex.bin", "vocab.spm"), p.files.filter { it.pair == pair }.map { it.name }.toSet())
    }

    /** OPUS-MT big: its own set, one direction, the files Bergamot reads for it; part of a call since 0.32.0. */
    @Test fun bigHebrewModel() {
        val big = LangPacks.HE_BIG
        assertTrue(LangPacks.LIVE.contains(big))
        assertEquals(setOf(LangPacks.HE_BIG_PAIR), big.pairs)
        assertEquals(setOf("model.bin", "srcvocab.spm", "trgvocab.spm"), big.files.map { it.name }.toSet())
        assertTrue(big.lang !in listOf("he", "ru"))
        // 08.12: the mirror went into `folder` by position, and the phone asked Mozilla's CDN for the file: 404
        for (f in big.files) {
            assertEquals(LangPacks.MIRROR + f.attachment, f.url)
            assertEquals(LangPacks.HE_BIG_PAIR, f.folder)
        }
    }

    @Test fun configOfTinyModel() {
        val dir = java.nio.file.Files.createTempDirectory("tiny").toFile()
        for (n in listOf("model.bin", "lex.bin", "vocab.spm")) java.io.File(dir, n).writeText("x")
        val c = BergamotEngine.config(dir)
        assertTrue(c, c.contains("vocabs: [$dir/vocab.spm, $dir/vocab.spm]"))
        assertTrue(c, c.contains("shortlist: [$dir/lex.bin, false]"))
        assertTrue(c, c.contains("gemm-precision: int8shiftAlphaAll"))
        assertTrue(c, c.contains("max-length-factor: 3.0"))
    }

    @Test fun configOfBigModel() {
        val dir = java.nio.file.Files.createTempDirectory("big").toFile()
        for (n in listOf("model.bin", "srcvocab.spm", "trgvocab.spm")) java.io.File(dir, n).writeText("x")
        val c = BergamotEngine.config(dir, mapOf("gemm-precision" to "int8shift"))
        assertTrue(c, c.contains("vocabs: [$dir/srcvocab.spm, $dir/trgvocab.spm]"))
        assertFalse(c, c.contains("shortlist"))
        assertTrue(c, c.contains("gemm-precision: int8shift\n") || c.endsWith("gemm-precision: int8shift"))
        assertFalse(c, c.contains("int8shiftAlphaAll"))
        assertEquals(1, Regex("gemm-precision").findAll(c).count())
    }

    @Test fun aCallNeedsTheDraftTheFinalAndTheRussianModel() {
        assertEquals(listOf("he", "he-big", "ru"), LangPacks.LIVE.map { it.lang })
        assertEquals(listOf("ru"), LangPacks.needed("en", "ru").map { it.lang })
        assertEquals(listOf("he", "he-big"), LangPacks.needed("he", "en").map { it.lang })
    }

    @Test fun translation() =
        assertTrue(BergamotEngine.looksRussian("Здравствуйте, я хочу записаться к стоматологу во вторник в 10:00 утра."))

    @Test fun withLatinName() = assertTrue(BergamotEngine.looksRussian("Я живу в Кармиэле и работаю в Google."))

    @Test fun englishIsNotRussian() = assertFalse(BergamotEngine.looksRussian("Hello, I want to make an appointment"))

    @Test fun hebrewEcho() = assertFalse(BergamotEngine.looksRussian("שלום, אני רוצה לקבוע תור"))

    @Test fun empty() = assertFalse(BergamotEngine.looksRussian("  ... "))
}
