package com.markin.hebrewlive.blue

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** BlueTTS's text side (0.23), as its Python reads it (`ipa_text.py`, `text_norm.py`; checked on 10 phrases 06.12). */
class BlueTextTest {
    @Test fun hebrewIpaIsNormalised() {
        assertEquals("ʁeɡa.", BlueText.normalizeIpa("rega", "he"))
        assertEquals("ʃaˈlom, ma ˈniʃma?", BlueText.normalizeIpa("  ʃaˈlom ,  ma ˈniʃma ?", "he"))
        // /ts/ stays two letters in Hebrew
        assertEquals("tsaˈχok.", BlueText.normalizeIpa("t͡saˈχok", "he"))
    }

    @Test fun idsAreTaggedWithTheLanguage() {
        val chars = "<>/heabʁɡ.".map { it.toString() }
        val map = chars.withIndex().associate { it.value to it.index + 1 }
        val ids = BlueText.encodeTagged("ab", "he", map, padId = 0)
        val want = listOf("<", "h", "e", ">", "a", "b", ".", "<", "/", "h", "e", ">").map { map.getValue(it) }.toIntArray()
        assertArrayEquals(want, ids)
        assertEquals(ids.size, BlueText.taggedLen("ab", "he"))
        // an unknown symbol is the pad
        assertEquals(0, BlueText.encodeTagged("x", "he", map, padId = 0)[4])
    }

    @Test fun numbersAreWords() {
        assertEquals("עשר", BlueText.number(10))
        assertEquals("מאתיים וחמישים", BlueText.number(250))
        assertEquals("אלפיים", BlueText.number(2000))
        assertEquals("שלושת אלפים וחמש מאות", BlueText.number(3500))
        assertEquals("שבע", BlueText.number(7))
    }

    @Test fun numbersInASentence() {
        assertEquals("נתראה בעשר", BlueText.spellNumbers("נתראה ב-10"))
        assertEquals("בשעה ארבע עשרה ושלושים", BlueText.spellNumbers("בשעה 14:30"))
        assertEquals("מאה שקלים", BlueText.spellNumbers("100 ₪"))
        assertEquals("חמישים שקלים", BlueText.spellNumbers("50 ש\"ח"))
        assertEquals("עשרים אחוז", BlueText.spellNumbers("20%"))
    }
}
