package com.markin.hebrewlive.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The dictionary of 0.25.1: what the recognizer heard in Maccabi Dent's menu (calls of 06.12), and terms. */
class Fixes0251Test {
    private fun fix(he: String) = MenuWords.fix(LiveText.heardFix(he))

    /** 18:47, card 6, as recognized: «водитель Иисус», «удовольствие». */
    @Test fun driverJesus() {
        assertEquals("לקבלת שירות בוואטסאפ אנא הקישו 1, להשמעה וביטול מועד תור קיים, אנא הקישו 2,",
            fix("לקבלת שירות בוואטסאפ ההנהג ישו אחת, להשמעה וביטול מועד תור קיים, ההנאה קישו 2,"))
        assertEquals("להשמעה וביטול מועד תור קיים, אנא הקישו 2.", fix("להשמעה וביטול מועד תור קיים, ההנאה הקישו 2."))
    }

    /** The other ways of «אנא הקישו» in the same calls (16:46, 18:25 and the replay on the Mac): fixed before 0.25.1. */
    @Test fun pleasePressAsHeard() {
        assertEquals("לשירותי עזרה ראשונה, אנא הקישו 3,", fix("לשירותי עזרה ראשונה, הענה קישו 3,"))
        assertEquals("למעבר לנציג שירות אנא הקישו 4,", fix("למעבר לנציג שירות אנא קישו ארבעה,"))
        assertEquals("לקבלת שירות בוואטסאפ אנא הקישו 1", fix("לקבלת שירות בוואטסאפ הענק ישו אחת"))
        assertEquals("למעבר לנציג אסותא אנא הקישו 5", fix("למעבר לנציג אסותא אנה קישו חמיש"))
    }

    /** Not a menu: the words stay. */
    @Test fun notAMenu() {
        assertEquals("ההנהג ישו נסע", fix("ההנהג ישו נסע"))
        assertEquals("ההנאה הגדולה", fix("ההנאה הגדולה"))
        assertEquals("אנה הלכה הביתה", fix("אנה הלכה הביתה"))
    }

    /** 18:47, card 8: «Orthodox» → «православному»; spelled right the translator says «orthodontic». */
    @Test fun orthodontic() {
        assertEquals("למעבר לנציג בנושא אורתודונטי אנא הקישו 4.", fix("למעבר לנציג בנושא אורתודנטי אנא הקישו 4."))
        assertEquals("האורתודונטי", LiveText.heardFix("האורתודנטי"))
        assertEquals("אורתודנטיה", LiveText.heardFix("אורתודנטיה"))
    }

    @Test fun termsMarkAndUnmark() {
        val terms = listOf(Terms.Term(Regex("מכבי דנט"), "Маккаби Дент"))
        val (marked, ru) = Terms.mark("ברוכים הבאים למכבי דנט", terms)
        assertEquals("ברוכים הבאים ל9301", marked)
        assertEquals("Добро пожаловать в Маккаби Дент", Terms.unmark("Добро пожаловать в 9301", ru))
        assertNull(Terms.unmark("Добро пожаловать", ru))
        assertNull(Terms.unmark("9301 и 9301", ru))
        assertEquals("שלום" to emptyList<String>(), Terms.mark("שלום"))
    }
}
