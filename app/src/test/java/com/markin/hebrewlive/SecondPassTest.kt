package com.markin.hebrewlive

import com.markin.hebrewlive.live.ClauseMt
import com.markin.hebrewlive.live.RawModel
import com.markin.hebrewlive.live.Vocabulary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.19.1: the second translation after a call (4B), its history fields and the «1B + 4B одновременно» line. */
class SecondPassTest {
    /** Answers every call with the same Russian sentence, and counts the calls. */
    private class Fake(val answer: String = " Здравствуйте, это второй перевод.") : RawModel {
        var calls = 0
        override fun generateRaw(prompt: String, maxTokens: Int, bounds: IntArray?, upto: Int, onText: (String, Boolean) -> Boolean): String {
            calls++
            onText(answer, false)
            return answer
        }
        override fun lastCallInfo(): Map<String, Any?> = emptyMap()
    }

    private fun session(): History.Session {
        val s = History.Session("20261130-190000", "call", 1L)
        s.lines += History.Line(1, "other", 1.0, "שלום, אני רוצה לקבוע תור", "Здравствуйте, я хочу записаться", true)
        s.lines += History.Line(2, "other", 4.0, "ביום שלישי בבוקר", "Во вторник утром", true)
        s.lines += History.Line(100_000, "me", 2.0, "", "Да, конечно", true, "ru", "Да, конечно")
        return s
    }

    @Test fun whatNeedsASecondTranslation() {
        val s = session()
        assertEquals(2, SecondPass.lines(s).size)   // Hebrew only: the Russian line stays as it is
        assertTrue(SecondPass.needed(s, "milmmt-4b-q4km"))
        SecondPass.begin(s, "milmmt-4b-q4km")
        s.secondDone = true
        assertFalse(SecondPass.needed(s, "milmmt-4b-q4km"))
        assertTrue(SecondPass.needed(s, "milmmt-4b-q6k"))   // another model: again
        s.target = "en"
        assertFalse(SecondPass.needed(s, "milmmt-4b-q6k"))
    }

    @Test fun translatesWithTheDraftAsAGuessAndStopsForACall() {
        val s = session()
        val fake = Fake()
        val mt = ClauseMt(fake, { Vocabulary.EMPTY }) { }
        val hints = mutableListOf<String>()
        val done = mutableMapOf<Int, String>()
        var stop = false
        val first = SecondPass.translate(SecondPass.lines(s), mt, { hints += it }, 1, { stop }, { _, _ -> }) { l, ru ->
            done[l.id] = ru
            stop = true   // a call began after the first line
        }
        assertFalse(first)
        assertEquals(setOf(1), done.keys)
        assertEquals(listOf("Russian: Здравствуйте, я хочу записаться"), hints)
        // the next time only the line left is translated
        val lines = s.lines.map { l -> done[l.id]?.let { l.copy(ru2 = it) } ?: l }
        s.lines.clear(); s.lines += lines
        stop = false
        val callsBefore = fake.calls
        val second = SecondPass.translate(SecondPass.lines(s), mt, null, 1, { stop }, { _, _ -> }) { l, ru -> done[l.id] = ru }
        assertTrue(second)
        assertEquals(setOf(1, 2), done.keys)
        assertTrue(fake.calls > callsBefore)
        assertTrue(done.getValue(2), done.getValue(2).startsWith("Здравствуйте"))   // ClauseMt may cut a reply too long for the Hebrew
    }

    @Test fun anotherModelStartsAgain() {
        val s = session()
        s.lines[0] = s.lines[0].copy(ru2 = "четыре")
        s.second = "milmmt-4b-q6k"
        s.secondDone = true
        SecondPass.begin(s, "milmmt-4b-q4km")
        assertEquals("milmmt-4b-q4km", s.second)
        assertFalse(s.secondDone)
        assertTrue(s.lines.all { it.ru2.isEmpty() })
    }

    @Test fun theScreenShowsTheSecondAndComparesWithTheFirst() {
        val s = session()
        val l = s.lines[0].copy(ru2 = "Добрый день, я хочу записаться на приём")
        assertEquals(l.ru2, CallText.translation(s, l))
        assertEquals("Здравствуйте, я хочу записаться", CallText.draft(s, l))
        assertNull(CallText.draft(s, l.copy(ru2 = l.ru)))   // the same: nothing to compare
        assertEquals(s.lines[1].ru, CallText.translation(s, s.lines[1]))   // not done yet: the live translation
        s.target = "en"
        assertEquals(l.ru, CallText.translation(s, l))   // English asked: the second translation is Russian
    }

    @Test fun historyKeepsTheSecondTranslation() {
        val s = session()
        s.lines[0] = s.lines[0].copy(ru2 = "Добрый день")
        s.second = "milmmt-4b-q4km"
        s.secondDone = true
        s.secondSeconds = 12.5
        s.secondSpeed = Speed(model = "milmmt-4b-q4km", calls = 2, tokens = 30, genMs = 3000.0, passes = 20, firstMs = 500.0, draft = true)
        val back = History.Session.fromJson(org.json.JSONObject(s.toJson().toString()))
        assertEquals("Добрый день", back.lines[0].ru2)
        assertEquals("", back.lines[1].ru2)
        assertEquals("milmmt-4b-q4km", back.second)
        assertTrue(back.secondDone)
        assertEquals(12.5, back.secondSeconds, 1e-9)
        assertEquals(s.secondSpeed, back.secondSpeed)
        val old = History.Session.fromJson(org.json.JSONObject(History.Session("x", "call", 1L).toJson().toString()))
        assertEquals("", old.second)
        assertNull(old.secondSpeed)
    }

    @Test fun parallelLine() {
        val small = Speed(model = "milmmt-1b-q8", calls = 40, tokens = 450, genMs = 18000.0, passes = 380, firstMs = 3200.0, kleidiai = true, shortlist = "ru", guess = true)
        val big = Speed(model = "milmmt-4b-q4km", calls = 10, tokens = 150, genMs = 20000.0, passes = 150, firstMs = 2000.0)
        val line = SpeedTest.parallelLine("MiLMMT-1B 8 бит", small, "MiLMMT-4B 4 бита", big, 10, 21.0, 5200, 2400, false)
        assertTrue(line, line.contains("1B 25,0 ток/с"))
        assertTrue(line, line.contains("4B 7,5 ток/с, 10 фраз по 2,1 с"))
        assertTrue(line, line.contains("свободно 5,1 ГБ, с двумя моделями 2,3 ГБ"))
        assertTrue(line, line.contains("ток/с"))   // kept in «Прошлые замеры»
        assertTrue(SpeedTest.parallelLine("a", small, "b", big, 0, 0.0, 1, 1, true).endsWith("нехватке памяти"))
    }

    /** 0.19.1.3: Gemma 4 gets the translator's prompt as its chat; the Russian already there starts the model's turn. */
    @Test fun gemmaChat() {
        assertEquals("<bos><|turn>system\n${SecondPass.GEMMA_SYSTEM}<turn|>\n<|turn>user\nשלום<turn|>\n<|turn>model\n",
            SecondPass.chatPrompt("Translate this from Hebrew to Russian:\nHebrew: שלום\nRussian:"))
        assertTrue(SecondPass.chatPrompt("Translate this from Hebrew to Russian:\nHebrew: מכבי דנט. שלום\nRussian: Маккабидент.")
            .endsWith("<|turn>model\nМаккабидент."))
        assertTrue(com.markin.hebrewlive.Catalog.forTask("second").any { it.id == "gemma4-e4b-q4km" })
    }

    /** Call *6300, 30.11: «א' עד ה'» is Sunday to Thursday, «ו'» Friday; Gemma and the 1B both said Monday to Friday. */
    @Test fun weekdaysOfTheCall() {
        assertEquals(listOf("sun", "thu", "fri"), com.markin.hebrewlive.live.WeekdayGuard.hebrewDays(
            "מועדי פעילות המוקד הינם בימין א' עד ה' בין השעות שמונה בבוקר לשמונה בערב, ימי ו', בין השעות").map { it.first })
        assertTrue(com.markin.hebrewlive.live.WeekdayGuard.hebrewDays("פנה בימין ראשון").isEmpty())
        val he = "מכבי דנט שלום, המרפאות והמוקד סגורים כעת, מועדי פעילות המוקד הינם בימין א' עד ה' בין השעות שמונה בבוקר לשמונה בערב, ימי ו', בין השעות שמונה בבוקר לאחת בצהריים."
        val gemma = "Маккабидент. Здравствуйте, клиники и центр сейчас закрыты. Время работы центра: с понедельника по пятницу с 8:00 утра до 20:00, в четверг с 8:00 утра до 13:00."
        assertEquals("Маккабидент. Здравствуйте, клиники и центр сейчас закрыты. Время работы центра: с воскресенья по четверг с 8:00 утра до 20:00, в пятницу с 8:00 утра до 13:00.",
            com.markin.hebrewlive.live.WeekdayGuard.fix(he, gemma).first)
        // four Russian days for three Hebrew ones: no one-to-one pairing, so nothing is replaced (only reported)
        val small = "рабочие дни — с понедельника по пятницу с 8:00 до 20:00, суббота и воскресенье — с 8:00 до 14:00."
        assertEquals(small, com.markin.hebrewlive.live.WeekdayGuard.fix(he, small).first)
    }
}
