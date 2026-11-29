package com.markin.hebrewlive.live

import org.junit.Assert.assertEquals
import org.junit.Test

/** Slips from the Maccabi *3555 call on the Pixel, 28.11. */
class MaccabiMenuTest {
    @Test fun pleasePressHeardAsAnnaPressed() {
        assertEquals("אנא הקישו 4, והזמנת", MenuWords.fix("אנה הקיש ארבעה, והזמנת"))
    }

    @Test fun pressAndOneAsOneWord() {
        assertEquals("אנא הקישו-1, ללכד", MenuWords.fix("אנה הקישוחת, ללכד"))
    }

    @Test fun maccabiPharm() {
        assertEquals("והזמנת תרופות ממכבי פארם, אנא", LiveText.heardFix("והזמנת תרופות ממכבי פעם, אנא"))
        assertEquals("תרופות מכבי פארם אנא", LiveText.heardFix("תרופות מכבי פעם אנא"))
    }

    @Test fun forHeardAsAnotherPrefix() {
        assertEquals("לשירות בשפה העברית, אנא הקישו 1,", MenuWords.fix("בשירות בשפה העברית, אנא קישור אחת,"))
        assertEquals("לשירות בשפה העברית, אנא הקישו-1,", MenuWords.fix("ושירות בשפה העברית, אנא קישוחת,"))
        assertEquals("לפעולות עצמאיות ללא צורך", MenuWords.fix("כפעולות עצמאיות ללא צורך"))
        // only before the menu's next word
        assertEquals("ושירות לקוחות מעולה", MenuWords.fix("ושירות לקוחות מעולה"))
        assertEquals("היה בשירות צבאי", MenuWords.fix("היה בשירות צבאי"))
        assertEquals("כפעולות של", MenuWords.fix("כפעולות של"))
    }

    @Test fun maccabiDent() {
        assertEquals("מכבי דנט שלום, המוקד סגור", LiveText.heardFix("מכבי בן שלום, המוקד סגור"))
        assertEquals("לא הוקש מספר מכבי דנט שלום,", LiveText.heardFix("לא הוקש מספר מכבי בן שלום,"))
        assertEquals("מכבי דנט, שלום, המרפאות", LiveText.heardFix("מכבי בן, שלום, המרפאות"))
        assertEquals("מכבי דנט-שלום, הנרפאות", LiveText.heardFix("מכבי בן-שלום, הנרפאות"))
        assertEquals("אפליקציית מכבי דנט למכשיר", LiveText.heardFix("אפליקציית מכבי דנד למכשיר"))
        // a son, not the name
        assertEquals("מכבי בן שלוש", LiveText.heardFix("מכבי בן שלוש"))
        assertEquals("מכבי בן דוד", LiveText.heardFix("מכבי בן דוד"))
    }

    @Test fun maccabiDentMenu() {
        assertEquals("לקבל את קישור להורדת האפליקציה אנא הקישו 0.", MenuWords.fix("לקבל את קישור להורדת האפליקציה ה-K שהוא 0."))
        assertEquals("אנא הקישו 1 למוקד", MenuWords.fix("ענקי שהוא אחת למוקד"))
        assertEquals("לקבלת שירות בוואטסאפ אנא הקישו-1", MenuWords.fix("לקבלת שירות בוואטסאפ הענק ישועת"))
        // «שהוא» is a word: only after these and before a number
        assertEquals("לחזרה לתסריט שהוא סולמית", MenuWords.fix("לחזרה לתסריט שהוא סולמית"))
        assertEquals("ענקי שהוא גדול", MenuWords.fix("ענקי שהוא גדול"))
        assertEquals("ברוכים הבאים למכבי דנט, רשת", LiveText.heardFix("ברוכים הבאים למכבי בידנט, רשת"))
        assertEquals("תיאום וביטול תור, פנייה למרפאה", LiveText.heardFix("תיאום וביטול תואר, פנייה למרפאה"))
        assertEquals("צפייה בתורים ועוד.", LiveText.heardFix("צפייה בתורין ועוד."))
        assertEquals("לשירותכם, מערכת לניתוב שיחות.", LiveText.heardFix("לשירותכם, מערכת לניתוף שיחות."))
        // a degree stays a degree
        assertEquals("קיבל תואר שני", LiveText.heardFix("קיבל תואר שני"))
    }

    @Test fun greetingIsNotPeace() {
        assertEquals(listOf("Маккаби,", "здравствуйте,", "я", "Ая."),
            LiveText.greetingWords("מכבי, שלום, אני איה.", listOf("Маккаби,", "мир,", "я", "Ая.")))
        assertEquals(listOf("мир"), LiveText.greetingWords("מכבי בן-שלום, המרפאות סגורות", listOf("мир")))
    }
}
