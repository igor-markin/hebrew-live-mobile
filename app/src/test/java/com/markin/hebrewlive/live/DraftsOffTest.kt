package com.markin.hebrewlive.live

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Igor 08.12 16:19: «убери черновые переводы. показывай только чистовики». Without drafts a card shows its Hebrew, its
 * Russian comes once, final; a phrase without a sentence end is cut at a comma or a pause after 5 s, at 8 s anyway.
 */
class DraftsOffTest {
    @Before fun off() { LiveSettings.drafts = false }
    @After fun back() { LiveSettings.drafts = false }

    /** Word for word, the whole text each call. */
    private class Words : RawModel {
        var calls = 0
        override fun chunk(text: String, forced: String, close: Boolean, upto: Int?, from: String, to: String): String {
            calls++
            val words = text.split(" ").filter { it.isNotEmpty() }
            val n = if (close) words.size else (upto ?: words.size).coerceIn(0, words.size)
            return words.subList(0, n).joinToString(" ") { "ru" + it }
        }
        override fun lastCallInfo(): Map<String, Any?> = mapOf("stop" to "eos")
    }

    /** What the screen got: (card, closed, final state, Russian shown). */
    private class Shown(val id: Int, val closed: Boolean, val state: String?, val ru: String)

    private fun run(text: String, step: Double, model: Words = Words()): Pair<List<Card>, List<Shown>> {
        val cards = mutableListOf<Card>()
        val shown = mutableListOf<Shown>()
        var t = 0.0
        val live = AppendLive(ClauseMt(model) {}, object : AppendLive.Listener {
            override fun onCard(card: Card) {
                synchronized(cards) {
                    if (card !in cards) cards += card
                    shown += Shown(card.id, card.closed, card.finalState, card.screenRussian())
                }
            }
            override fun trace(event: String, fields: Map<String, Any?>) {}
        }, now = { t })
        live.setSource("звонок, голос собеседника")
        val words = text.split(" ")
        val tokens = words.map { "▁$it" }.toTypedArray()
        val stamps = FloatArray(words.size) { (it * step).toFloat() }
        for (n in 1 until words.size) {
            t = n * step + .1
            live.setClock(t)
            live.collect(tokens.copyOfRange(0, n), stamps.copyOfRange(0, n), 0.0, true)
            live.tick()
            Thread.sleep(30)
        }
        t = words.size * step + 1.0
        live.setClock(t)
        live.collect(tokens, stamps, 0.0, true, final = true, reason = "silence", pause = false)
        live.finish("test", 10_000)
        live.shutdown()
        return synchronized(cards) { cards.toList() to shown.toList() }
    }

    @Test fun onlyTheFinalTranslationIsShown() {
        val model = Words()
        val (cards, shown) = run("כלב, חתול סוס, פרה עז.", .4, model)
        val card = cards.single()
        // no draft calls while the phrase went on: one close call, at most one final pass
        assertTrue("calls ${model.calls}", model.calls in 1..2)
        assertTrue(shown.filter { it.ru.isNotEmpty() }.all { it.closed && it.state != null })
        assertEquals(card.russianText(), shown.last().ru)
        assertTrue(shown.last().ru.isNotEmpty())
    }

    @Test fun aLongPhraseIsCutAtACommaAfterFiveSeconds() {
        val (cards, _) = run("כלב חתול סוס פרה עז גמל, דג ציפור.", 1.0)
        assertEquals(cards.map { it.hebrewText() }.toString(), 2, cards.size)
        assertEquals("clause", cards[0].reason)
        assertTrue(cards[0].hebrewText().endsWith("גמל,"))
    }

    @Test fun aCardCutAtACommaHasNoSecondPass() {
        val model = Words()
        val (cards, _) = run("כלב חתול סוס פרה עז גמל, דג ציפור.", 1.0, model)
        assertEquals(2, cards.size)
        assertTrue(cards.all { it.wholeClose && it.finalState == "same" })
        assertEquals(2, model.calls)   // one call a card, no final pass
    }

    @Test fun aCommaBeforeFiveSecondsDoesNotCut() {
        val (cards, _) = run("לתיאום תור, הקישו אחת.", 1.0)
        assertEquals(1, cards.size)
    }

    @Test fun eightSecondsWithoutACommaCut() {
        val (cards, _) = run("א1 א2 א3 א4 א5 א6 א7 א8 א9 א10 א11", 1.0)
        assertTrue(cards.size >= 2)
        assertEquals("length", cards[0].reason)
    }

    @Test fun withDraftsTheScreenHasThem() {
        LiveSettings.drafts = true
        val (_, shown) = run("כלב, חתול סוס, פרה עז.", .4)
        assertTrue(shown.any { it.ru.isNotEmpty() && !it.closed })
    }

    /** 10.12 13:06: with drafts on, a card grew for 14 s; since 0.31.7 the cut is the same with drafts. */
    @Test fun withDraftsALongPhraseIsCutToo() {
        LiveSettings.drafts = true
        val (cards, _) = run("כלב חתול סוס פרה עז גמל, דג ציפור.", 1.0)
        assertEquals(cards.map { it.hebrewText() }.toString(), 2, cards.size)
        assertEquals("clause", cards[0].reason)
        LiveSettings.drafts = true
        val (long, _) = run("א1 א2 א3 א4 א5 א6 א7 א8 א9 א10 א11", 1.0)
        assertTrue(long.size >= 2)
        assertEquals("length", long[0].reason)
    }

    @Test fun aMenuItemIsNotCutAtItsCommas() {
        val (cards, _) = run("למעבר למכבי אסתטיקה, רשת מרפאות האסתטיקה המובילה מבית מכבי, הקישו שש.", .7)
        assertEquals(cards.map { it.hebrewText() }.toString(), 1, cards.size)
    }

    @Test fun youInsideASentenceIsLowerCase() {
        assertEquals("в приложении Maccabi Dent вы можете", TranslatorText.russian("в приложении Maccabi Dent Вы можете"))
        assertEquals("Спасибо. Вы можете", TranslatorText.russian("Спасибо. Вы можете"))
        assertEquals("Вы можете", TranslatorText.russian("Вы можете"))
    }

    @Test fun theSwitchIsInTheJournal() {
        assertEquals(false, LiveSettings.snapshot()["drafts"])
        assertTrue(LiveSettings.set("drafts", "true"))
        assertEquals(true, LiveSettings.drafts)
        assertFalse(LiveSettings.set("drafts", "x"))
    }
}
