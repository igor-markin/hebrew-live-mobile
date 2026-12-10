package com.markin.hebrewlive.live

import org.junit.Assert.assertEquals
import org.junit.Test

/** Our word list on the live he→ru translation (Igor 10.12): marks the translator keeps, the Russian after it. */
class VocabularyLiveTest {
    @Test fun anEntryBecomesAMark() {
        val (marked, ru) = Terms.mark("אני גר בכרמיאל עם המשפחה")
        assertEquals("אני גר ב-${Terms.markOf(0)} עם המשפחה", marked)
        assertEquals(listOf("Кармиэль"), ru)
        assertEquals("Я живу в Кармиэль с семьёй", Terms.unmark("Я живу в ${Terms.markOf(0)} с семьёй", ru))
    }

    @Test fun theOwnersListFirst() {
        val before = Terms.vocabulary
        try {
            Terms.vocabulary = Vocabulary.parse("""{"entries":[{"he":"מכבי","ru":"Маккаби (больничная касса)"}]}""").withBuiltIn()
            val (_, ru) = Terms.mark("התקשרתי למכבי היום")
            assertEquals(listOf("Маккаби (больничная касса)"), ru)
        } finally {
            Terms.vocabulary = before
        }
    }

    @Test fun everydayWordsAreNotForced() {
        val (marked, ru) = Terms.mark("רפואה כללית")
        assertEquals("רפואה כללית", marked)
        assertEquals(emptyList<String>(), ru)
    }

    @Test fun nothingHeardNothingChanged() {
        assertEquals("שלום מה שלומך" to emptyList<String>(), Terms.mark("שלום מה שלומך"))
    }
}
