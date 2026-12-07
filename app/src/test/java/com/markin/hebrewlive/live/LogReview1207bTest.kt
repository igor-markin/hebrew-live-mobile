package com.markin.hebrewlive.live

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/** The second round of the log review of 07.12 (0.27.0's mt_ab), П24, П26–П28, Igor's yes 07.12; the kinds of marks. */
class LogReview1207bTest {
    @After fun back() { Terms.markStyle = "num" }

    @Test fun p24() {
        assertEquals("Чтобы прослушать или отменить существующую запись, нажмите 2.",
            TranslatorText.russian("Чтобы прослушать или отменить существующую запись клик 2."))
        assertEquals("клик 2", TranslatorText.russian("клик 2"))
    }

    @Test fun p26() {
        assertEquals("Алло, Оля, как дела у тебя.", MyText.sentence("алло оль как дела у тебя"))
        assertEquals("Привет, Оля, как дела.", MyText.sentence("привет оль как дела"))
        assertEquals("Алло, Оля.", MyText.sentence("алло оль"))
        assertEquals("Оля привет.", MyText.sentence("оля привет"))
    }

    @Test fun p27() {
        assertEquals("обращаться в клинику, войти в медицинскую карту, присоединяться",
            TranslatorText.russian("обращаться в клинику войти в медицинскую карту, присоединяться"))
    }

    @Test fun p28() {
        assertEquals("רוצים לחסוך זמן בלי להמתין", LiveText.heardFix("רוצים לחסות זמן בלי להמתין"))
        assertEquals("Хотите сэкономить время, не дожидаясь на линии",
            TranslatorText.russian("Хотите сэкономить время, не дожим на линии"))
        assertEquals("не дожимаю", TranslatorText.russian("не дожимаю"))
    }

    @Test fun letterMarksComeBack() {
        for (style in Terms.STYLES) {
            Terms.markStyle = style
            val (marked, ru) = Terms.mark("לא הוקש מספר.")
            assertEquals(Terms.markOf(0) + ".", marked)
            assertEquals("Номер не набран.", Terms.unmark(Terms.markOf(0) + ".", ru))
            val (_, names) = MyText.markNames("Я живу в Кармиэле")
            assertEquals("אני גר בכרמיאל", MyText.unmarkNames("אני גר ב-${Terms.markOf(0)}", names))
        }
    }
}
