package com.markin.hebrewlive

import com.markin.hebrewlive.live.Heard
import com.markin.hebrewlive.live.Lexicon
import com.markin.hebrewlive.live.Speech
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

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

    private val lexicon = Lexicon(listOf("he", "en", "ru").associate { lang ->
        Lexicon.parse(lang, File("src/main/assets/lex/$lang.txt").readText())
    })

    @Test fun aPhraseOfARecordingIsRussianWhenTheRussianCoversIt() {
        val he = "לאבסלוז'ורניונרוס כמיזיקיה פאג'לסטה מזמיטי טרי"
        val ru = Speech("ru", "Для обслуживания на русском языке, пожалуйста, нажмите три.", 5.0, 9.0)
        val found = CallText.foreign(he, 4.8, 9.2, listOf(ru), lexicon)
        assertNotNull(found)
        assertEquals("ru", found!!.lang)
        // a short English bit inside long Hebrew stays Hebrew
        val hebrew = "שלום, אני רוצה לקבוע תור לרופא שיניים ביום שלישי בשעה עשר בבוקר"
        assertNull(CallText.foreign(hebrew, 0.0, 6.0, listOf(Speech("en", "OK fine then", 2.0, 2.8)), lexicon))
        assertNull(CallText.foreign(he, 0.0, 6.0, emptyList(), lexicon))
    }

    @Test fun theSessionKeepsItsLanguageAndTranslation() {
        val s = session().apply { lang = "en"; transcript = "recording"; target = "he" }
        val back = History.Session.fromJson(JSONObject(s.toJson().toString()))
        assertEquals(listOf("en", "recording", "he"), listOf(back.lang, back.transcript, back.target))
        val old = History.Session.fromJson(JSONObject("""{"id":"x","start_ms":0,"lines":[]}"""))
        assertEquals(listOf("auto", "live", "ru"), listOf(old.lang, old.transcript, old.target))
        assertFalse(back.lines.isEmpty())
    }

    /** Pixel 28.11, a Russian call: two sentences of one piece got one time; noise came out as English. */
    @Test fun aPieceIsCutIntoSentencesAtTheirOwnTimes() {
        val heard = Heard(" Алло, Игорь. Я не поняла.", listOf(" Алло,", " Игорь.", " Я", " не", " поняла."),
            listOf(0.2f, 0.6f, 2.1f, 2.3f, 2.5f), listOf(-.1f, -.1f, -.2f, -.1f, -.1f))
        assertEquals(listOf(10.2 to "Алло, Игорь.", 12.1 to "Я не поняла."), CallText.sentences(heard, 10.0, "ru"))
        val noise = Heard(" Well she's yeah. Mm.", listOf(" Well", " she's", " yeah.", " Mm."), listOf(0f, .3f, .6f, 1f), listOf(-.5f, -.5f, -.5f, -.5f))
        assertEquals(emptyList<Pair<Double, String>>(), CallText.sentences(noise, 0.0, "ru"))
        val unsure = Heard(" Преполагающие слова.", listOf(" Преполагающие", " слова."), listOf(0f, .5f), listOf(-2.5f, -1.9f))
        assertEquals(emptyList<Pair<Double, String>>(), CallText.sentences(unsure, 0.0, "ru"))
        assertTrue(CallText.fits("For service in English, press four.", "en"))
        assertFalse(CallText.fits("Okay.", "ru"))
    }

    @Test fun myChannelRepeatingTheOtherSideIsEcho() {
        val other = listOf(History.Line(1, "other", 23.0, "", "", true, "ru", "Ну да."), History.Line(2, "other", 5.0, "", "", true, "ru", "Я сделал."))
        assertTrue(CallText.echo(History.Line(100_001, "me", 23.4, "", "", true, "ru", "Ну да."), other))
        assertTrue(CallText.echo(History.Line(100_002, "me", 5.0, "", "", true, "ru", "я сделал"), other))
        assertFalse(CallText.echo(History.Line(100_003, "me", 40.0, "", "", true, "ru", "Ну да."), other))
        assertFalse(CallText.echo(History.Line(100_004, "me", 23.0, "", "", true, "ru", "Нет, не так."), other))
    }
}

