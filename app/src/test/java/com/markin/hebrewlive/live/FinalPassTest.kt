package com.markin.hebrewlive.live

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The final pass (Igor 28.11): a closed card is translated once more as a whole and replaces its draft once;
 * a final translation with a number the Hebrew does not have, or with Hebrew letters, is not taken.
 */
class FinalPassTest {
    /** Answers the n-th call with `answers[n]` (the last one again after that), word by word. */
    private class Scripted(private val answers: List<String>) : RawModel {
        val prompts = mutableListOf<String>()
        override fun generateRaw(prompt: String, maxTokens: Int, bounds: IntArray?, upto: Int, onText: (String, Boolean) -> Boolean): String {
            prompts += prompt
            val answer = answers[minOf(prompts.size - 1, answers.size - 1)]
            var whole = ""
            for (w in answer.split(" ")) {
                whole = if (whole.isEmpty()) w else "$whole $w"
                if (!onText(whole, false)) return whole
            }
            return whole
        }

        override fun lastCallInfo(): Map<String, Any?> = mapOf("stop" to "eos")
    }

    private val cards = mutableListOf<Card>()
    private val events = mutableListOf<Pair<String, Map<String, Any?>>>()

    @Before fun on() { LiveSettings.finalPass = true }
    @After fun off() { LiveSettings.finalPass = true }

    private fun run(model: Scripted, hebrew: String): Card {
        var t = 0.0
        val live = AppendLive(ClauseMt(model, { Vocabulary.EMPTY }) {}, object : AppendLive.Listener {
            override fun onCard(card: Card) { synchronized(cards) { if (card !in cards) cards += card } }
            override fun trace(event: String, fields: Map<String, Any?>) { synchronized(events) { events += event to fields } }
        }, now = { t })
        live.setSource("звонок, голос собеседника")
        val words = hebrew.split(" ")
        val tokens = words.map { "▁$it" }.toTypedArray()
        val stamps = FloatArray(words.size) { it * .4f }
        t = words.size * .4 + .5
        live.setClock(t)
        live.collect(tokens, stamps, 0.0, true, final = true, reason = "silence", pause = false)
        live.finish("test", 10_000)
        live.shutdown()
        return synchronized(cards) { cards.single() }
    }

    @Test fun finalReplacesTheDraftOnce() {
        val model = Scripted(listOf("Маккаби Дент Шломо, клиники закрыты.", "«Маккаби Дент», здравствуйте. Клиники закрыты."))
        val card = run(model, "מכבי דנט שלום המרפאות סגורות.")
        assertEquals("replaced", card.finalState)
        assertEquals("«Маккаби Дент», здравствуйте. Клиники закрыты.", card.russianText())
        assertEquals("Маккаби Дент Шломо, клиники закрыты.", card.draftText())
        assertEquals(2, model.prompts.size)
        // the translator was told it is a greeting: a comma after the name
        assertTrue(model.prompts.last(), model.prompts.last().contains("מכבי דנט, שלום"))
    }

    @Test fun aNumberTheHebrewDoesNotHaveKeepsTheDraft() {
        val model = Scripted(listOf("Клиники закрыты.", "Клиники закрыты до 8."))
        val card = run(model, "המרפאות סגורות כעת.")
        assertEquals("kept", card.finalState)
        assertEquals("Клиники закрыты.", card.russianText())
    }

    @Test fun hebrewLettersInTheFinalKeepTheDraft() {
        val model = Scripted(listOf("Маккаби Дент, здравствуйте.", "Маккаби דנט, здравствуйте."))
        val card = run(model, "מכבי דנט שלום.")
        assertEquals("kept", card.finalState)
        assertEquals("Маккаби Дент, здравствуйте.", card.russianText())
    }

    @Test fun theSameTextIsNotReplaced() {
        val model = Scripted(listOf("Клиники закрыты.", "клиники закрыты"))
        val card = run(model, "המרפאות סגורות.")
        assertEquals("same", card.finalState)
        assertEquals("Клиники закрыты.", card.russianText())
    }

    @Test fun switchedOffThereIsNoSecondCall() {
        LiveSettings.finalPass = false
        val model = Scripted(listOf("Клиники закрыты.", "Другое."))
        val card = run(model, "המרפאות סגורות.")
        assertEquals("skipped", card.finalState)
        assertEquals(1, model.prompts.size)
    }
}
