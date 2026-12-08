package com.markin.hebrewlive

import com.markin.hebrewlive.live.ClauseMt
import com.markin.hebrewlive.live.LiveSettings
import com.markin.hebrewlive.live.RawModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.25.0: an English call (Igor 06.12: «сделай en->ru ru->en. выбор на экране звонка»). */
class EnglishCallTest {
    @After fun back() { LiveSettings.set("lang", "he") }

    @Test fun languageSetting() {
        assertTrue(LiveSettings.set("lang", "en"))
        assertTrue(LiveSettings.english)
        assertEquals("en", LiveSettings.snapshot()["lang"])
        assertFalse(LiveSettings.set("lang", "ru"))
        assertTrue(LiveSettings.set("lang", "he"))
        assertFalse(LiveSettings.english)
    }

    /** An English card goes straight to Russian, without the Hebrew rules (dictated digits, genders). */
    @Test fun englishGoesEnToRu() {
        val ways = mutableListOf<String>()
        val model = object : RawModel {
            override fun chunk(text: String, forced: String, close: Boolean, upto: Int?, from: String, to: String): String? {
                ways += "$from>$to"
                return "Спасибо за звонок."
            }
            override fun lastCallInfo(): Map<String, Any?> = emptyMap()
        }
        val mt = ClauseMt(model) {}
        val r = mt.generate("Thank you for calling.", "", emptyList(), close = true, from = "en")
        assertEquals(listOf("en>ru"), ways)
        assertEquals("Спасибо за звонок.", r.words.joinToString(" "))
        mt.generate("תודה שהתקשרת.", "", emptyList(), close = true)
        assertEquals("he>ru", ways.last())
    }

    /** The English pack: Kroko en at a fixed revision, every file with its size and SHA-256. */
    @Test fun englishPack() {
        val s = VoskPack.EN
        assertEquals(4, s.parts.size)
        assertTrue(s.parts.all { it.sha256.length == 64 && it.size > 0 })
        assertTrue(s.base.endsWith(s.revision))
        assertEquals(71_053_214L, s.size)
        assertTrue(listOf(s.encoder, s.decoder, s.joiner, "tokens.txt").all { n -> s.parts.any { it.name == n } })
    }

    @Test fun englishVoiceAndIntro() {
        assertEquals("I'm speaking through a translator.", MyVoice.INTRO_EN)
        assertTrue(CallVoice.EN_MALE.all { it.startsWith("en-us-x-") && it.endsWith("-local") })
    }
}
