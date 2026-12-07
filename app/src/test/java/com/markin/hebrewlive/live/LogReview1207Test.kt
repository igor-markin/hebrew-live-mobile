package com.markin.hebrewlive.live

import com.markin.hebrewlive.BergamotEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The log review of 07.12 (log-review-2026-12-07.md), П1–П23 without П12, Igor's yes 07.12: each fix on the exact phrase
 * of the journal, and that the words around it stay.
 */
class LogReview1207Test {
    private fun menu(he: String) = MenuWords.fix(he)
    private fun heard(he: String) = LiveText.heardFix(he)

    // П1–П5: MenuWords
    @Test fun p1() {
        assertEquals("להשמעה וביטול מועד תור קיים אנא הקישו 2, לשירותי עזרה ראשונה אנא הקישו 3,",
            menu("להשמעה וביטול מועד תור קיים הענה כי שוש 2, לשירותי עזרה ראשונה הענה קישו 3,"))
        assertEquals("הענה כי שוש מחר", menu("הענה כי שוש מחר"))
    }

    @Test fun p2() {
        assertEquals("האסתטיקה המובילה מבית מכבי, אנא הקישו 6.", menu("האסתטיקה המובילה מבית מכבי, אנאקי שושיש."))
        assertTrue(MenuWords.button("האסתטיקה המובילה מבית מכבי, אנאקי שושיש.".split(" ")))
    }

    @Test fun p3() {
        assertEquals("לקבל את קישור להורדת האפליקציה הקישו 0.", menu("לקבל את קישור להורדת האפליקציה הקיש הוא אפס."))
        assertEquals("הוא הקיש הוא לא", menu("הוא הקיש הוא לא"))
    }

    @Test fun p4() {
        assertEquals("לקבלת קישור להורדת האפליקציה, הקישו 0.", menu("לקבלת קישור להורדת האפליקציה, ה-Q0."))
        assertEquals("לקבל את קישור להורדת האפליקציה הקישו 0, לשירותכם, מערכת",
            menu("לקבל את קישור להורדת האפליקציה ה-Q שהוא 0, לשירותכם, מערכת"))
    }

    @Test fun p5() {
        assertEquals("לקבל את קישור להורדת האפליקציה הקישו 0.", menu("לקבל את קישור להורדת האפליקציה הכי שואפס."))
        assertEquals("הכי שואף", menu("הכי שואף"))
    }

    // П6–П11, П13–П15: LiveText.heardFix
    @Test fun p6() {
        assertEquals("צפייה בתורים", heard("צפייה בטורין"))
        assertEquals("בטוריני", heard("בטוריני"))
    }

    @Test fun p7() = assertEquals("לניתוב שיחות.", heard("למיתוף שיחות."))

    @Test fun p8() {
        assertEquals("רשת מרפאות השיניים המובילה", heard("רשת מרתעות השיניים המובילה"))
        assertEquals("מרתעות", heard("מרתעות"))
    }

    @Test fun p9() {
        assertEquals("ברוכים הבאים למכבי דנט, רשת", heard("ברוכים הבאים למכבידנט, רשת"))
        assertEquals("ברוכים הבאים למכבי דנט.", heard("ברוכים הבאים למכבי בידיהם."))
        assertEquals("נתתי למכבי בידיהם", heard("נתתי למכבי בידיהם"))
    }

    @Test fun p10() {
        assertEquals("המובילה מבית מכבי שירותי בריאות.", heard("המובילה מבית מכאדי שירותי בריאות."))
        assertEquals("המובילה מבית מכבי שירותי בריאות.", heard("המובילה מבית מכדי שורטי בריאות."))
    }

    @Test fun p11() = assertEquals("פנייה למרפאה, הצטרפות לרשימת המתנה, צפייה בתורים ועוד",
        heard("פנייה למרפאה, הצטרפות ענק, טורים ועוד"))

    @Test fun p13() = assertEquals("רוצים לחסוך זמן בלי להמתין על הקו באפליקציית מכבי דנט",
        heard("רוצים לחנות מענות לי להתנצל באפליקציית מכבי דנט"))

    @Test fun p14() = assertEquals("תוכלו לבצע מגוון פעולות במהירות ובקלות", heard("תוכלו לבצעות במיקוד ובקלות"))

    @Test fun p15() {
        assertEquals("בלי להמתין על הקו באפליקציית", heard("בלי להמתין אל הקו באפליקציית"))
        assertEquals("להמתין אל הקופה", heard("להמתין אל הקופה"))
    }

    // П16, П17, П20: Terms, after TranslatorText.hebrew as the translator gets them
    private fun terms(he: String) = Terms.mark(TranslatorText.hebrew(he))

    @Test fun p16() {
        val (marked, ru) = terms("להשמעה וביטול מועד תור קיים, אנא הקישו 2,")
        assertEquals(listOf("Чтобы прослушать или отменить существующую запись"), ru)
        assertTrue(marked.startsWith(Terms.markOf(0) + ","))
        assertEquals("Чтобы прослушать или отменить существующую запись, нажмите 2.",
            Terms.unmark(Terms.markOf(0) + ", нажмите 2.", ru))
    }

    @Test fun p17() {
        assertEquals(listOf("Номер не набран"), terms("לא הוקש מספר.").second)
        assertTrue(terms("מספר לא הוקש").second.isEmpty())
    }

    @Test fun p20() {
        val (marked, ru) = terms("פנייה למרפאה, כניסה לתיק רפואי, הצטרפות לרשימת המתנה")
        assertEquals(listOf("войти в медицинскую карту"), ru)
        assertEquals("פנייה למרפאה, ${Terms.markOf(0)}, הצטרפות לרשימת המתנה", marked)
    }

    // П18, П19: TranslatorText.russian
    @Test fun p18() {
        assertEquals("Хотите сэкономить время, не дожидаясь на линии, в приложении",
            TranslatorText.russian("Хотите сэкономить время, не дожимая на линии, в приложении"))
        assertEquals("Хотите сэкономить время, не дожидаясь на линии, в приложении",
            TranslatorText.russian("Хотите сэкономить время, не дожидается на линии, в приложении"))
        assertEquals("Он не дожидается ответа", TranslatorText.russian("Он не дожидается ответа"))
    }

    @Test fun p19() {
        assertEquals("Для сервиса в WhatsApp нажмите 1. Чтобы назначить существующую дату назначения, нажмите 2.",
            TranslatorText.russian("Для сервиса в WhatsApp нажмите 1. Чтобы назначить существующую дату назначения, нажмите 2 клики 2."))
        assertEquals("нажмите 2 клики 3", TranslatorText.russian("нажмите 2 клики 3"))
    }

    // П21: the second try through 2.1
    @Test fun p21() {
        val source = "3, 4, 6, 8, 4, 9, 6, 5, 6"
        assertTrue(BergamotEngine.spareBetter(source, "3, 4, 6, 8, 4, 9, 6, 5", "3, 4, 6, 8, 4, 9, 6, 5, 6"))
        assertFalse(BergamotEngine.spareBetter(source, "3, 4, 6, 8, 4, 9, 6, 5, 6", "3, 4, 6, 8, 4, 9, 6, 5, 6"))
        assertFalse(BergamotEngine.spareBetter(source, "3, 4, 6, 8, 4, 9, 6, 5", "3, 4, 6, 8, 4, 9, 6, 5"))
        assertFalse(BergamotEngine.spareBetter(source, "3, 4, 6, 8, 4, 9, 6, 5", null))
    }

    // П22: my Russian
    @Test fun p22Vosk() {
        assertEquals("Я сейчас живу в Кармиэле работаю программистом.", MyText.sentence("я сейчас живу в кормиэле работаю программистом"))
        assertEquals("Ты слышишь то что я говорю на иврите.", MyText.sentence("ты слышишь то что я говорю на ибрите"))
        assertEquals("Почему на иврите?", MyText.sentence("почему на иварите"))
    }

    @Test fun p22Names() {
        val (ru, names) = MyText.markNames("Алло оль как дела. Я живу в Кармиэле.")
        assertEquals(listOf("אוליה"), names)
        assertFalse(ru.contains("оль"))
        // П29: Кармиэль without a mark
        assertTrue(ru.contains("Кармиэле"))
        val (_, one) = MyText.markNames("Оля, привет")
        assertEquals("אוליה, שלום", MyText.unmarkNames("${Terms.markOf(0)}, שלום", one))
        assertEquals("שלום לאוליה", MyText.unmarkNames("שלום ל-${Terms.markOf(0)}", one))
        assertNull(MyText.unmarkNames("שלום", one))
        assertTrue(MyText.markNames("Ольга и ольха").second.isEmpty())
    }

    @Test fun p29() {
        assertEquals("אני גר עכשיו בכרמיאל", MyText.spelling("אני גר עכשיו בקרמיאל"))
        assertEquals("כרמיאל, לכרמיאל, מכרמיאל", MyText.spelling("קרמיאל, לקרמיאל, מקרמיאל"))
        assertEquals("קרמיאלי", MyText.spelling("קרמיאלי"))
    }

    // П23: I am a man
    @Test fun p23() {
        assertEquals("הייתי צריך לומר.", MyText.masculineMe("הייתי צריכה לומר."))
        assertEquals("אני לא יכול, ואת יכולה", MyText.masculineMe("אני לא יכולה, ואת יכולה"))
        assertEquals("את צריכה לומר", MyText.masculineMe("את צריכה לומר"))
    }
}
