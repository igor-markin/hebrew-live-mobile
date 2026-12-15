package com.markin.hebrewlive.live

import org.junit.Assert.assertEquals
import org.junit.Test

class TermsTest {
    @Test fun linesCommasAndMarksBecomeHotwords() {
        assertEquals(listOf("רובוטיקה", "בית ספר", "טכניון", "AI"),
            LiveSettings.parseTerms("רוֹבּוֹטִיקָה\nבית־ספר, טכניון;\n\n  AI  \nטכניון"))
    }

    @Test fun charactersTheRecognizerLacksAreDropped() {
        assertEquals(listOf("שיבא"), LiveSettings.parseTerms("«שיבא»!\n:1.5\n—"))
        assertEquals(listOf("1 5"), LiveSettings.parseTerms(":1.5"))
    }

    @Test fun hotwordsAreSlashSeparated() {
        val before = LiveSettings.terms
        LiveSettings.terms = "רובוט\nפלטפורמה"
        assertEquals("רובוט/פלטפורמה", LiveSettings.hotwords())
        LiveSettings.terms = before
    }
}
