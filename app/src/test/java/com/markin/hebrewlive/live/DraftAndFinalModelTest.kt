package com.markin.hebrewlive.live

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 0.32.0 (Igor 10.12: «Черновик мини модель. Чистовик модель побольше»): the draft of a sentence comes from the small
 * model, its final text from the big one. When the final is another model, a sentence the draft translated whole is
 * not final at once (the shortcut of 0.29.2): the big model still translates it.
 */
class DraftAndFinalModelTest {
    @Before fun off() { LiveSettings.drafts = false }
    @After fun back() { LiveSettings.drafts = false }

    /** A small and a big model: both answer word for word, the small one in «ча», «чаа»…, the big one in «ыа», «ыаа»…. */
    private class TwoModels(override val finalDiffers: Boolean) : RawModel {
        val draftCalls = mutableListOf<String>()
        val finalCalls = mutableListOf<String>()

        private fun answer(letter: Char, text: String, forced: String): String {
            val n = text.split(" ").count { it.isNotEmpty() }
            return (1..n).map { "$letter" + "а".repeat(it) }.drop(forced.split(" ").count { it.isNotEmpty() }).joinToString(" ")
        }

        override fun chunk(text: String, forced: String, close: Boolean, upto: Int?, from: String, to: String): String {
            draftCalls += text
            return answer('ч', text, forced)
        }

        override fun finalChunk(text: String, forced: String, close: Boolean, upto: Int?, from: String, to: String): String {
            finalCalls += text
            return answer('ы', text, forced)
        }

        override fun lastCallInfo(): Map<String, Any?> = mapOf("stop" to "eos")
    }

    private fun run(model: RawModel): List<Card> {
        val cards = mutableListOf<Card>()
        var t = 0.0
        val live = AppendLive(ClauseMt(model) {}, object : AppendLive.Listener {
            override fun onCard(card: Card) { synchronized(cards) { if (card !in cards) cards += card } }
            override fun trace(event: String, fields: Map<String, Any?>) {}
        }, now = { t })
        live.setSource("звонок, голос собеседника")
        val words = "כלב חתול סוס פרה עז גמל, דג ציפור.".split(" ")
        val tokens = words.map { "▁$it" }.toTypedArray()
        val stamps = FloatArray(words.size) { it.toFloat() }
        for (n in 1 until words.size) {
            t = n + .1
            live.setClock(t)
            live.collect(tokens.copyOfRange(0, n), stamps.copyOfRange(0, n), 0.0, true)
            live.tick()
            Thread.sleep(30)
        }
        t = words.size + 1.0
        live.setClock(t)
        live.collect(tokens, stamps, 0.0, true, final = true, reason = "silence", pause = false)
        live.finish("test", 10_000)
        live.shutdown()
        return synchronized(cards) { cards.toList() }
    }

    @Test fun theBigModelWritesTheFinalAfterTheSmallOneWroteTheDraft() {
        val model = TwoModels(finalDiffers = true)
        val cards = run(model)
        assertEquals(cards.map { it.hebrewText() }.toString(), 2, cards.size)
        assertTrue(cards.none { it.wholeClose })
        assertTrue(cards.map { it.finalState }.toString(), cards.all { it.finalState == "replaced" })
        // every sentence went through both models, the big one only for the final text
        assertEquals(2, model.finalCalls.size)
        assertTrue(model.draftCalls.size >= 2)
        for (c in cards) {
            assertTrue(c.russianText(), c.russianText().startsWith("ыа"))
            assertTrue(c.draftText(), c.draftText().startsWith("ча"))
        }
    }

    @Test fun withOneModelAWholeDraftIsFinalAtOnce() {
        val model = TwoModels(finalDiffers = false)
        val cards = run(model)
        assertEquals(2, cards.size)
        assertTrue(cards.all { it.wholeClose && it.finalState == "same" })
        assertTrue(model.finalCalls.isEmpty())
        assertFalse(cards.any { it.russianText().startsWith("ыа") })
    }

    /** A model with no final of its own (the default): the final text is the draft's model's. */
    @Test fun theFinalDefaultsToTheDraftModel() {
        val m = object : RawModel {
            override fun chunk(text: String, forced: String, close: Boolean, upto: Int?, from: String, to: String) = "черновик"
            override fun lastCallInfo(): Map<String, Any?> = emptyMap()
        }
        assertEquals("черновик", m.finalChunk("שלום", "", true, null, "he", "ru"))
        assertFalse(m.finalDiffers)
    }
}
