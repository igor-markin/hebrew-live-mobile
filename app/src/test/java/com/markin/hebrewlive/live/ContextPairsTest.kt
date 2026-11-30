package com.markin.hebrewlive.live

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.19.2: the context as pairs, one line each, and a window that moves by blocks, so the prompt's start stays in the cache. */
class ContextPairsTest {
    private class Fake : RawModel {
        val prompts = mutableListOf<String>()
        override fun generateRaw(prompt: String, maxTokens: Int, bounds: IntArray?, upto: Int, onText: (String, Boolean) -> Boolean): String {
            prompts += prompt
            onText(" Да.", false)
            return " Да."
        }
        override fun lastCallInfo(): Map<String, Any?> = emptyMap()
    }

    @After fun reset() {
        LiveSettings.contextPairs = false
        LiveSettings.context = 1
    }

    @Test fun inlineAsBefore() {
        LiveSettings.context = 2
        assertEquals(listOf(3, 4), LiveSettings.window((0..4).toList()))
        val mt = ClauseMt(Fake(), { Vocabulary.EMPTY }) { }
        assertEquals("Translate this from Hebrew to Russian:\nHebrew: א. ב. new\nRussian: a. b.",
            mt.prompt("new", "", listOf("א." to "a.", "ב." to "b."), emptyList()))
    }

    @Test fun pairsOneLineEach() {
        LiveSettings.contextPairs = true
        val mt = ClauseMt(Fake(), { Vocabulary.EMPTY }) { }
        assertEquals("Translate this from Hebrew to Russian:\nHebrew: א.\nRussian: a.\nHebrew: ב.\nRussian: b.\nHebrew: new\nRussian: Да",
            mt.prompt("new", "Да", listOf("א." to "a.", "ב." to "b."), emptyList()))
    }

    /** The window starts at the same sentence for several calls in a row: the earlier lines stay the prompt's start. */
    @Test fun windowMovesByHalf() {
        LiveSettings.contextPairs = true
        LiveSettings.context = 4
        val starts = (1..12).map { n -> LiveSettings.window((0 until n).toList()).first() }
        assertEquals(listOf(0, 0, 0, 0, 2, 2, 4, 4, 6, 6, 8, 8), starts)
        for (n in 1..12) assertTrue(LiveSettings.window((0 until n).toList()).size <= 4)
        LiveSettings.context = 0
        assertEquals(emptyList<Int>(), LiveSettings.window((0 until 5).toList()))
    }

    @Test fun windowKeepsToTheCharacters() {
        LiveSettings.contextPairs = true
        LiveSettings.context = 64
        val long = (0 until 40).map { "x".repeat(200) }
        val w = LiveSettings.window(long) { it.length }
        assertTrue(w.sumOf { it.length } <= LiveSettings.CONTEXT_CHARS)
        assertTrue(w.isNotEmpty())
    }

    /** Two calls in a row on a growing sentence share the whole context: only the open sentence differs. */
    @Test fun theStartStaysTheSame() {
        LiveSettings.contextPairs = true
        LiveSettings.context = 8
        val fake = Fake()
        val mt = ClauseMt(fake, { Vocabulary.EMPTY }) { }
        val done = listOf("שלום." to "Здравствуйте.", "מה שלומך?" to "Как дела?")
        mt.generate("אני רוצה", "", LiveSettings.window(done), close = false)
        mt.generate("אני רוצה לקבוע תור", "Я хочу", LiveSettings.window(done), close = true)
        val (a, b) = fake.prompts.take(2)
        val common = a.commonPrefixWith(b)
        assertTrue(common, common.endsWith("Russian: Как дела?\nHebrew: אני רוצה"))
    }
}
