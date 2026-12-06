package com.markin.hebrewlive.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Gender and «ты» through English (0.20.0, Igor 06.12). */
class GenderTest {
    private fun fix(ru: String, speaker: String?, addressee: String?, singular: Boolean) =
        Gender.fix(ru.split(" "), speaker, addressee, singular).joinToString(" ")

    @Test fun speakerFromTheHebrew() {
        assertEquals("f", Gender.speaker("אני הולכת לרופא ואני עייפה מאוד"))
        assertEquals("f", Gender.speaker("שלום, אני מתקשרת בקשר לתור"))
        assertEquals("m", Gender.speaker("אני לא יודע"))
        assertEquals("m", Gender.speaker("אני מתקשר מהבית"))
        assertNull(Gender.speaker("שלום, אני מחר בבית"))
        assertNull(Gender.speaker("הלכתי לרופא"))   // the past has no gender in the first person
    }

    @Test fun addresseeFromTheHebrew() {
        assertEquals("m", Gender.addressee("אתה יצאת קודם"))
        assertEquals("f", Gender.addressee("את צריכה להגיע בעשר"))
        assertEquals("p", Gender.addressee("אתם יכולים לבוא"))
        assertNull(Gender.addressee("ראיתי את הספר"))   // the object marker
        assertTrue(Gender.plural("סיימתם את הטופס?"))
        assertFalse(Gender.plural("לכן אני מתקשר"))
    }

    @Test fun speakerInRussian() {
        assertEquals("Я иду к врачу и очень устала", fix("Я иду к врачу и очень устал", "f", null, false))
        assertEquals("Я звоню по поводу записи. Я пришла вчера и была в зале",
            fix("Я звоню по поводу записи. Я пришёл вчера и был в зале", "f", null, false))
        assertEquals("Я видел книгу", fix("Я видела книгу", "m", null, false))
        assertEquals("Я уверена, что смогла", fix("Я уверен, что смогла", "f", null, false))
    }

    @Test fun youOneInsteadOfMany() {
        assertEquals("Не знаю, закончил ли ты свою роль в армии", fix("Не знаю, закончили ли вы свою роль в армии", "f", "m", true))
        assertEquals("Ты должна добраться до десяти", fix("Вы должны добраться до десяти", null, "f", true))
        assertEquals("Ты можешь прислать мне это? Для тебя это удобно, ты уверена?",
            fix("Вы можете прислать мне это? Для вас это удобно, вы уверены?", null, "f", true))
        assertEquals("Ты ушёл первой", fix("Ты ушла первой", null, "m", false))
    }

    @Test fun manyStayMany() = assertEquals("Вы можете прийти", fix("Вы можете прийти", null, "p", false))

    /** A noun after a preposition is not a verb: «в зал». */
    @Test fun nounsStay() = assertEquals("Я пошла в зал", fix("Я пошёл в зал", "f", null, false))
}
