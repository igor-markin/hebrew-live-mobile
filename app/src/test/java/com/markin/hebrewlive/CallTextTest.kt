package com.markin.hebrewlive

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.14: a recorded call's labels, its .txt and .srt, and the language of a phrase of a recording. */
class CallTextTest {
    private fun session() = History.Session("20261128-134900", "call", 0L, 75_000L).apply {
        lines += History.Line(1, "other", 2.0, "שלום, מה שלומך?", "Здравствуйте, как дела?", true)
        lines += History.Line(2, "other", 9.5, "", "Вот и всё.", true, "ru", "Вот и всё.")
        lines += History.Line(3, "other", 12.0, "", "Для обслуживания на английском нажмите четыре.", true, "en", "For service in English, press four.")
        presses += History.Press('3', "", 11.0)
    }

    @Test fun theLabelsSayWhatTheCallHas() {
        val s = session()
        val (lang, transcript, translation) = CallText.labels(s)
        assertEquals("Языки: иврит, русский, английский · определены сами", lang)
        assertEquals("Расшифровка: есть · во время звонка", transcript)
        assertEquals("Перевод: есть · на русский", translation)
        s.lang = "ru"; s.transcript = "recording"; s.target = ""
        assertEquals(Triple("Язык: русский · выбран тобой", "Расшифровка: есть · по записи целиком", "Перевод: нет"), CallText.labels(s))
        s.lines.clear()
        assertEquals("Расшифровка: нет", CallText.labels(s).second)
    }

    @Test fun aRussianLineIsNotTranslatedIntoRussian() {
        val s = session()
        assertEquals("", CallText.translation(s, s.lines[1]))
        assertEquals("Здравствуйте, как дела?", CallText.translation(s, s.lines[0]))
        assertEquals("Вот и всё.", s.lines[1].original)
        assertEquals("שלום, מה שלומך?", s.lines[0].original)
    }

    @Test fun txtHasTheLabelsTheOriginalAndTheTranslation() {
        val t = CallText.txt("Звонок", "28.11.2026 13:49", session())
        assertTrue(t, t.startsWith("Звонок, 28.11.2026 13:49\n\nЯзыки: иврит, русский, английский"))
        assertTrue(t, t.contains("Собеседник · 0:02 · иврит\nשלום, מה שלומך?\nПеревод: Здравствуйте, как дела?"))
        assertTrue(t, t.contains("Собеседник · 0:09 · русский\nВот и всё.\n\n"))
        assertTrue(t, t.contains("Нажато 3 · 0:11"))
    }

    @Test fun srtCuesRunToTheNextLine() {
        val srt = CallText.srt(session())
        val cues = srt.trim().split("\n\n")
        assertEquals(3, cues.size)
        assertEquals("1\n00:00:02,000 --> 00:00:09,000\nשלום, מה שלומך?\nЗдравствуйте, как дела?", cues[0])
        assertEquals("2\n00:00:09,500 --> 00:00:12,000\nВот и всё.", cues[1])
        assertTrue(cues[2], cues[2].startsWith("3\n00:00:12,000 --> 00:00:19,000\nFor service in English, press four.\n"))
    }

    @Test fun theSessionKeepsItsLanguageAndTranslation() {
        val s = session().apply { lang = "en"; transcript = "recording"; target = "he" }
        val back = History.Session.fromJson(JSONObject(s.toJson().toString()))
        assertEquals(listOf("en", "recording", "he"), listOf(back.lang, back.transcript, back.target))
        val old = History.Session.fromJson(JSONObject("""{"id":"x","start_ms":0,"lines":[]}"""))
        assertEquals(listOf("auto", "live", "ru"), listOf(old.lang, old.transcript, old.target))
        assertFalse(back.lines.isEmpty())
    }
}
