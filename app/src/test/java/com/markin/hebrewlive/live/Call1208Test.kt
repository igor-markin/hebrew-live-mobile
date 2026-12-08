package com.markin.hebrewlive.live

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The call of 08.12 15:28 (Maccabi Dent, OPUS-MT big on 4 cores; Igor: «скорость — топ и огонь. качество — надо
 * фиксить»): the draft translated piece by piece, the name, «מועד תואר», «למעבר לנציג», «ты» to a menu.
 */
class Call1208Test {
    // these cases are about the draft: drafts on (off by default since 0.30.0)
    @org.junit.Before fun drafts() { LiveSettings.drafts = true }
    @After fun back() { LiveSettings.draftWhole = true; LiveSettings.drafts = false }

    // ---------- the draft: the whole open sentence each call ----------

    /** Translates word for word and writes each piece with a capital, as the translator does a sentence. */
    private class Pieces : RawModel {
        val forced = mutableListOf<String>()
        private val ru = mapOf("כלב" to "собака", "חתול" to "кошка", "סוס" to "лошадь", "פרה" to "корова", "עז" to "коза")
        override fun chunk(text: String, forced: String, close: Boolean, upto: Int?, from: String, to: String): String {
            this.forced += forced
            val words = text.split(" ").filter { it.isNotEmpty() }
            val n = if (close) words.size else (upto ?: words.size).coerceIn(0, words.size)
            val from0 = forced.split(" ").count { it.isNotEmpty() }.coerceAtMost(n)
            val out = words.subList(from0, n).map { w -> (ru[w.trimEnd(',', '.')] ?: w) + w.dropWhile { it !in ",." } }
            return out.joinToString(" ").replaceFirstChar { it.uppercaseChar() }
        }
        override fun lastCallInfo(): Map<String, Any?> = mapOf("stop" to "eos")
    }

    private fun run(model: Pieces): Card {
        val cards = mutableListOf<Card>()
        var t = 0.0
        val live = AppendLive(ClauseMt(model) {}, object : AppendLive.Listener {
            override fun onCard(card: Card) { synchronized(cards) { if (card !in cards) cards += card } }
            override fun trace(event: String, fields: Map<String, Any?>) {}
        }, now = { t })
        live.setSource("звонок, голос собеседника")
        val words = "כלב, חתול סוס, פרה עז.".split(" ")
        val tokens = words.map { "▁$it" }.toTypedArray()
        val stamps = FloatArray(words.size) { it * .4f }
        // heard in three steps: a clause end and a word after it starts a call each time
        for ((k, last) in listOf(2, 4).withIndex()) {
            t = last * .4 + .1
            live.setClock(t)
            live.collect(tokens.copyOfRange(0, last), stamps.copyOfRange(0, last), 0.0, true)
            Thread.sleep(150 + 50L * k)
        }
        t = words.size * .4 + .5
        live.setClock(t)
        live.collect(tokens, stamps, 0.0, true, final = true, reason = "silence", pause = false)
        live.finish("test", 10_000)
        live.shutdown()
        return synchronized(cards) { cards.single() }
    }

    @Test fun theWholeSentenceTakesThePlaceOfTheDraft() {
        val model = Pieces()
        val card = run(model)
        assertTrue(model.forced.toString(), model.forced.size >= 2 && model.forced.all { it.isEmpty() })
        assertEquals("Собака, кошка лошадь, корова коза.", card.draftText())
    }

    @Test fun piecesAsUpTo028() {
        LiveSettings.draftWhole = false
        val model = Pieces()
        val card = run(model)
        assertTrue(model.forced.toString(), model.forced.any { it.isNotEmpty() })
        // each piece came with a capital of its own: what the call of 08.12 showed («пожалуйста Пресса 2»)
        assertFalse(card.draftText(), card.draftText() == "Собака, кошка лошадь, корова коза.")
    }

    @Test fun theSwitchIsInTheJournal() {
        assertEquals(true, LiveSettings.snapshot()["draft_whole"])
        assertTrue(LiveSettings.set("draft_whole", "false"))
        assertEquals(false, LiveSettings.draftWhole)
        assertFalse(LiveSettings.set("draft_whole", "x"))
    }

    // ---------- the translator's text ----------

    @Test fun aTransferToARepresentativeIsATalkWithOne() {
        assertEquals("לשיחה עם נציג שירות לחצו 4.", TranslatorText.hebrew("למעבר לנציג שירות אנא הקישו 4."))
        assertTrue(TranslatorText.hebrew("למעבר לנציג אסותא, אנא הקישו 5.").startsWith("לשיחה עם נציג אסותא,"))
        // «למעבר» alone, to a place: as it was
        assertTrue(TranslatorText.hebrew("למעבר למכבי אסתטיקה, אנא הקישו 6.").startsWith("למעבר למכבי אסתטיקה,"))
    }

    @Test fun fromTheHouseOfMaccabiIsMaccabis() {
        assertTrue(TranslatorText.hebrew("רשת מרפאות האסתטיקה המובילה מבית מכבי, אנא הקישו 6.").contains("המובילה של מכבי,"))
        assertTrue(TranslatorText.hebrew("המובילה מבית מכבי שירותי בריאות.").contains("מבית מכבי שירותי בריאות"))
    }

    @Test fun pressIsAVerb() {
        assertEquals("Чтобы прослушать или отменить существующую запись нажмите 2.",
            TranslatorText.russian("Чтобы прослушать или отменить существующую запись Пресс 2."))
        assertEquals("Пройти к представителю, пожалуйста, нажмите 5.", TranslatorText.russian("Пройти к представителю, пожалуйста, Пресса 5."))
        assertEquals("Нажмите 4.", TranslatorText.russian("Пресс 4."))
        // the replay of 0.29.0: the term of П16 then «pressed 2»
        assertEquals("Чтобы прослушать или отменить существующую запись нажмите 2.",
            TranslatorText.russian("Чтобы прослушать или отменить существующую запись нажато 2."))
        assertEquals("Для оказания помощи Первый нажмите 3.", TranslatorText.russian("Для оказания помощи Первый нажат 3."))
        assertEquals("Он был нажат 3 раза.", TranslatorText.russian("Он был нажат 3 раза."))
        assertEquals("К вашим услугам - система маршрутизации вызовов.", TranslatorText.russian("На вашем сервисе - система маршрутизации вызовов."))
        // the press without a key is a press
        assertEquals("Свобода прессы.", TranslatorText.russian("Свобода прессы."))
    }

    @Test fun theNameMaccabiDent() {
        assertEquals("Здравствуйте и добро пожаловать в Maccabi Dent, мы будем доступны.",
            TranslatorText.russian("Здравствуйте и добро пожаловать в Dant Maccabi, мы будем доступны."))
        assertEquals("в Maccabi Dent", TranslatorText.russian("в Dennet Maccabi"))
        assertEquals("в приложении Maccabi Dent", TranslatorText.russian("в приложении Maccabee Dent"))
        assertEquals("добро пожаловать для Maccabi Dent", TranslatorText.russian("добро пожаловать для Деннета Маккаби"))
        assertEquals("Maccabi Aesthetics", TranslatorText.russian("Maccabi Aesthetics"))
    }

    // ---------- the call of 08.12 16:05 (0.29.1) ----------

    @Test fun aCommaBeforePressForTheBigModel() {
        LiveSettings.heModel = "big"
        try {
            assertEquals("לקבלת שירות בוואטסאפ, לחצו 1.", TranslatorText.hebrew("לקבלת שירות בוואטסאפ אנא הקישו 1."))
            assertEquals("לשיחה עם נציג אסותא, לחצו 5.", TranslatorText.hebrew("למעבר לנציג אסותא, אנא הקישו 5."))
            assertEquals("לחצו 4 לשירות", TranslatorText.hebrew("הקישו-4 לשירות"))
        } finally { LiveSettings.heModel = "tiny" }
        // the small model as it was measured
        assertEquals("לקבלת שירות בוואטסאפ לחצו 1.", TranslatorText.hebrew("לקבלת שירות בוואטסאפ אנא הקישו 1."))
    }

    @Test fun pressLeftInEnglish() =
        assertEquals("За услуга в WhatsApp нажмите 1.", TranslatorText.russian("За услуга в WhatsApp press 1."))

    @Test fun callRoutingHeardAsPassover() =
        assertEquals("לשירותכם, מערכת לניתוב שיחות.", LiveText.heardFix("לשירותכם, מערכת לניתוף פסיחות."))

    // ---------- what the recognizer hears ----------

    @Test fun anAppointmentNotADegree() {
        assertEquals("להשמעה וביטול מועד תור קיים אנא הקישו 2.", LiveText.heardFix("להשמעה וביטול מועד תואר קיים אנא הקישו 2."))
        // the term of П16 then takes the whole phrase
        val (marked, ru) = Terms.mark(TranslatorText.hebrew(LiveText.heardFix("להשמעה וביטול מועד תואר קיים אנא הקישו 2.")))
        assertEquals(listOf("Чтобы прослушать или отменить существующую запись"), ru)
        assertTrue(marked, marked.startsWith(Terms.markOf(0)))
        // a degree is a degree
        assertEquals("תואר ראשון", LiveText.heardFix("תואר ראשון"))
    }

    // ---------- «вы» to a menu ----------

    @Test fun aMenuSpeaksToMany() {
        assertTrue(Gender.plural("באפליקציית מכבי דנט תוכלו לבצע מגוון פעולות"))
        assertTrue(Gender.plural("לשירותי עזרה ראשונה אנא הקישו 3."))
        assertFalse(Gender.plural("את תשובתו קיבלתי"))
        assertFalse(Gender.plural("הוא שכח את תיקו"))
        assertFalse(Gender.plural("אני יודע"))
        val ru = "Хотите сэкономить время, не ожидая на линии в приложении Maccabi Dent, вы можете выполнять различные действия быстро и легко."
        val he = "רוצים לחסוך זמן בלי להמתין על הקו באפליקציית מכבי דנט תוכלו לבצע מגוון פעולות במהירות ובקלות."
        val singular = !Gender.plural(he)
        assertEquals(ru, Gender.fix(ru.split(" "), "f", "m", singular).joinToString(" "))
    }
}
