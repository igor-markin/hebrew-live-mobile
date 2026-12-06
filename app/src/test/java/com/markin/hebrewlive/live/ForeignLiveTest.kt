package com.markin.hebrewlive.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The live screen with English and Russian found by the language check ([AppendLive.foreign]). */
class ForeignLiveTest {
    private class Model(private val answer: (String) -> String) : RawModel {
        val prompts = mutableListOf<String>()
        /** Each call as «from <language>», its source and the target, so the tests can tell the calls apart. */
        override fun chunk(text: String, forced: String, close: Boolean, upto: Int?, from: String, to: String): String {
            val names = mapOf("he" to "Hebrew", "ru" to "Russian", "en" to "English")
            val prompt = "Translate this from ${names[from]} to ${names[to]}:\n${names[from]}: $text\n${names[to]}:"
            synchronized(prompts) { prompts += prompt }
            return answer(prompt).split(" ").drop(forced.split(" ").count { it.isNotEmpty() }).joinToString(" ")
        }

        override fun lastCallInfo(): Map<String, Any?> = mapOf("stop" to "eos")
    }

    private val cards = linkedMapOf<Int, Card>()

    private fun live(model: Model, clock: () -> Double): AppendLive {
        val a = AppendLive(ClauseMt(model) {}, object : AppendLive.Listener {
            override fun onCard(card: Card) { synchronized(cards) { cards[card.id] = card } }
            override fun trace(event: String, fields: Map<String, Any?>) {}
        }, now = clock)
        a.setSource("звонок, голос собеседника")
        return a
    }

    private fun say(a: AppendLive, words: List<String>, from: Double) {
        val tokens = words.map { "▁$it" }.toTypedArray()
        val stamps = FloatArray(words.size) { (it * .4).toFloat() }
        a.collect(tokens, stamps, from, true, final = true, reason = "silence", pause = false)
    }

    @Test fun aRussianCardIsShownAsHeardAndNotTranslated() {
        var t = 0.0
        val model = Model { "Перейдите к передаче «Махала»." }
        val a = live(model) { t }
        a.undecidedFrom = { 0.0 }   // the check has not decided anything yet
        a.hebrewScore = { .2 }      // and the Hebrew does not look like Hebrew
        t = 3.0
        a.setClock(3.0)
        say(a, "ללכד מאה בלורת אל-ערבייה יוג'ה".split(" "), 0.5)
        Thread.sleep(300)
        assertTrue("the Hebrew waits for the check", synchronized(model.prompts) { model.prompts.isEmpty() })
        a.foreign(listOf(Speech("ru", "Для обслуживания на русском языке, пожалуйста, нажмите 3.", 0.3, 2.9)))
        a.undecidedFrom = { null }
        a.finish("test", 5_000)
        a.shutdown()
        val c = synchronized(cards) { cards.values.single() }
        assertEquals("ru", c.lang)
        assertEquals("Для обслуживания на русском языке, пожалуйста, нажмите 3.", c.russianText())
        assertEquals("foreign", c.finalState)
        assertTrue(c.settled)
        assertTrue(synchronized(model.prompts) { model.prompts.isEmpty() })
    }

    @Test fun englishIsTranslatedFromEnglish() {
        var t = 0.0
        val model = Model { p -> if (p.contains("from English")) "Для обслуживания на английском нажмите 4." else "Сервис." }
        val a = live(model) { t }
        a.hebrewScore = { .2 }
        t = 3.0
        a.setClock(3.0)
        say(a, "סרוויס באנגלית פרספור פור".split(" "), 0.5)
        a.foreign(listOf(Speech("en", "For service in English, press four.", 0.2, 2.4)))
        a.finish("test", 5_000)
        a.shutdown()
        val c = synchronized(cards) { cards.values.single() }
        assertEquals("en", c.lang)
        assertEquals("Для обслуживания на английском нажмите 4.", c.russianText())
        assertEquals("For service in English, press four.", c.foreignText())
        val english = synchronized(model.prompts) { model.prompts.single { it.contains("from English") } }
        assertTrue(english, english.contains("English: For service in English, press four.\nRussian:"))
    }

    @Test fun aShortPhraseInALongHebrewCardStaysAPartOfIt() {
        var t = 0.0
        val model = Model { "Система ждёт вашего выбора, для иврита нажмите 1, для арабского нажмите 2, для русского нажмите 3." }
        val a = live(model) { t }
        t = 12.0
        a.setClock(12.0)
        say(a, "המערכת ממתינה לבחירתכם ואנחנו נשמח לעזור לכם בכל שאלה בנושא השירותים שלנו ובנושא התורים במרפאה".split(" "), 0.5)
        a.foreign(listOf(Speech("ru", "Для обслуживания на русском языке, пожалуйста.", 4.0, 5.5)))
        a.finish("test", 5_000)
        a.shutdown()
        val c = synchronized(cards) { cards.values.single() }
        assertEquals("he", c.lang)
        assertEquals(1, c.speech.size)
        assertTrue(c.russianText().startsWith("Система"))
    }

    @Test fun speechWithNoHebrewGetsACardOfItsOwn() {
        val model = Model { "—" }
        val a = live(model) { 20.0 }
        a.setClock(20.0)
        a.foreign(listOf(Speech("ru", "Сейчас я думаю, что этот угол.", 10.0, 12.0)))
        a.finish("test", 2_000)
        a.shutdown()
        val c = synchronized(cards) { cards.values.single() }
        assertEquals("ru", c.lang)
        assertTrue(c.closed)
        assertEquals("Сейчас я думаю, что этот угол.", c.russianText())
    }

    @Test fun theOwnerSaysItIsHebrew() {
        var t = 0.0
        val model = Model { p -> if (p.contains("from Hebrew")) "Нажмите 3." else "?" }
        val a = live(model) { t }
        t = 3.0
        a.setClock(3.0)
        say(a, "אנא הקישו שלוש".split(" "), 0.5)
        a.foreign(listOf(Speech("ru", "Анна ки шалош на все.", 0.3, 1.9)))
        Thread.sleep(200)
        val id = synchronized(cards) { cards.keys.single() }
        assertEquals("ru", synchronized(cards) { cards[id]!!.lang })
        a.setLanguage(id, "he", null)
        a.finish("test", 5_000)
        a.shutdown()
        val c = synchronized(cards) { cards[id]!! }
        assertEquals("he", c.lang)
        assertTrue(c.langSet)
        assertTrue(c.speech.isEmpty())
        assertNotNull(c.russianText())
        assertTrue(c.russianText(), c.russianText().contains("Нажмите"))
    }
}
