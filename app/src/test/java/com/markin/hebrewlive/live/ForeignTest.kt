package com.markin.hebrewlive.live

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * English and Russian in a Hebrew call (0.13). The fixture is what NeMo Parakeet v3 heard in the phrases of the
 * Maccabi *3555 menu (28.11): Hebrew, Arabic, Russian, English and French, then an agent in Hebrew.
 */
class ForeignTest {
    private val lexicon = Lexicon(listOf("he", "en", "ru").associate { lang ->
        Lexicon.parse(lang, File("src/main/assets/lex/$lang.txt").readText())
    })

    private fun windows(): List<Pair<Double, Heard>> {
        val o = JSONObject(javaClass.getResource("/foreign/ivr3555.json")!!.readText())
        val a = o.getJSONArray("windows")
        return (0 until a.length()).map { i ->
            val w = a.getJSONObject(i)
            fun floats(name: String) = w.getJSONArray(name).let { x -> (0 until x.length()).map { x.getDouble(it).toFloat() } }
            val tokens = w.getJSONArray("tokens").let { x -> (0 until x.length()).map { x.getString(it) } }
            w.getDouble("start") to Heard(w.getString("text"), tokens, floats("timestamps"), floats("ys_log_probs"))
        }
    }

    @Test fun theMenuInRussianAndEnglishIsFoundAndNothingElse() {
        val found = windows().flatMap { (offset, heard) -> Foreign.speech(heard, offset, lexicon) }
        val text = found.joinToString(" | ") { "${it.lang}: ${it.text}" }
        assertEquals(text, 4, found.size)
        assertEquals("ru", found[0].lang)
        assertTrue(text, found[0].text.contains("Для обслуживания на русском языке, пожалуйста, нажмите три"))
        assertEquals("en", found[1].lang)
        assertTrue(text, found[1].text.startsWith("For service in English, press four"))
        assertEquals("ru", found[2].lang)
        assertEquals("ru", found[3].lang)
        assertTrue(text, found[3].text.contains("нажмите три"))
        // on the audio clock: the Russian of the first menu after the Arabic, the English after it
        assertTrue(found[0].start > 4.4 && found[0].end < 14.0)
        assertTrue(found[1].start > found[0].end - .5)
        // the Hebrew written in Latin letters, the agent's «מכבי שלום, אני איה» and «Yeah» are not English
        for (bad in listOf("Ubuhima", "Makabi", "Yeah", "Anakishu", "Nana")) assertFalse(text, text.contains(bad))
    }

    @Test fun theArabicBeforeTheRussianIsCutOff() {
        val (offset, heard) = windows()[1]   // «Ана Ки Швахат … Иснаин. Для обслуживания на русском языке, …»
        val chunks = Foreign.chunks(heard, offset, lexicon)
        assertTrue(chunks.any { !it.ok && it.text.contains("Швахат") })
        assertTrue(chunks.single { it.ok }.text.startsWith("Для обслуживания"))
    }

    @Test fun hebrewLooksLikeHebrew() {
        assertTrue(lexicon.hebrew("למוקד זימון תורים, פריסת שירותים ושעות פעילות, אנא קישור אחת.") >= Foreign.HEBREW_BELOW)
        assertTrue(lexicon.hebrew("מכבי שלום, אני איה.") >= Foreign.HEBREW_BELOW)
        // what the Hebrew recognizer wrote for the Arabic, Russian and English of the menu
        assertTrue(lexicon.hebrew("ללכד מאה בלורת אל-ערבייה יוג'ה באות אסניין, לאבסלוז'ורניונרוס כמיזיקיה פאג'לסטה מזמיטי טרי פור סרוויס באנגלית פרספור.") < .5)
        assertEquals(1.0, lexicon.hebrew("5."), 0.0)
    }

    @Test fun aWordPrefixIsStillHebrew() {
        assertTrue(lexicon.known("he", "ובמשרד"))
        assertTrue(lexicon.known("ru", "Пожалуйста"))
        assertFalse(lexicon.known("en", "Anakishu"))
    }

    @Test fun theOwnersChoiceTakesEverything() {
        val (offset, heard) = windows()[0]
        val s = Foreign.asSaid(heard, offset, "en")!!
        assertEquals("Ubuhima bainli muked makabile loafaka.", s.text)
        assertNull(Foreign.asSaid(Heard.EMPTY, 0.0, "ru"))
    }

    @Test fun theSegmenterCutsAtPauses() {
        val rate = 16000
        fun tone(seconds: Double, amp: Float) = FloatArray((seconds * rate).toInt()) { (amp * Math.sin(it * 0.3)).toFloat() }
        val audio = tone(1.0, 0.0003f) + tone(2.0, 0.05f) + tone(1.0, 0.0003f) + tone(1.5, 0.05f) + tone(1.0, 0.0003f)
        val seg = Segmenter(rate)
        val pieces = mutableListOf<Segmenter.Piece>()
        var at = 0
        while (at < audio.size) {
            val n = minOf(1600, audio.size - at)
            pieces += seg.feed(audio.copyOfRange(at, at + n))
            at += n
        }
        assertEquals(2, pieces.size)
        assertEquals(1.0, pieces[0].start, .25)
        assertEquals(3.0, pieces[0].end, .3)
        assertEquals(4.0, pieces[1].start, .25)
        assertEquals(pieces[0].samples.size.toDouble() / rate, pieces[0].end - pieces[0].start, .03)
    }

    @Test fun aLongPhraseIsCutAtNineSeconds() {
        val rate = 16000
        val audio = FloatArray(12 * rate) { (0.05 * Math.sin(it * 0.3)).toFloat() }
        val seg = Segmenter(rate)
        val pieces = seg.feed(audio)
        assertEquals(1, pieces.size)
        assertEquals(9.0, pieces[0].end - pieces[0].start, .3)
    }

    @Test fun theBridgesJsonIsRead() {
        val heard = com.markin.hebrewlive.ForeignAsr.parse("""{"lang": "", "text": " Для теста.", "timestamps": [0.40, 0.56], "tokens":[" Для", " теста."], "ys_log_probs": [-0.010000, -0.200000]}""")
        assertEquals(" Для теста.", heard.text)
        assertEquals(listOf(" Для", " теста."), heard.tokens)
        assertEquals(-0.2f, heard.logProbs[1], 1e-6f)
    }
}
