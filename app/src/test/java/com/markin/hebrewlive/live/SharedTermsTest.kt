package com.markin.hebrewlive.live

import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The dictionary shared with Tirgum for Android and Chrome (assets/tirgum-core), inside [Terms]. */
class SharedTermsTest {
    @Before fun load() = SharedTerms.load(File("src/main/assets/tirgum-core/terms.tsv").readText())

    @After fun back() {
        SharedTerms.unload()
        Terms.markStyle = "num"
    }

    private fun he(text: String) = Terms.mark(text)

    @Test fun termAfterAPrefixKeepsThePrefixApart() {
        val (marked, ru) = he("קיבלתי מכתב ממס הכנסה אתמול")
        assertEquals("קיבלתי מכתב מ ${Terms.markOf(0)} אתמול", marked)
        assertEquals(1, ru.size)
    }

    @Test fun theArticleGoesWithTheTerm() {
        val (marked, _) = he("אני צריך את המרשם היום")
        assertEquals("אני צריך את ${Terms.markOf(0)} היום", marked)
    }

    @Test fun caseFollowsThePrepositionOfTheTranslation() {
        val m = Terms.markOf(0)
        val (_, ru) = he("קיבלתי מכתב ממס הכנסה אתמול")
        assertEquals("Вчера я получил письмо от налоговой.", Terms.unmark("Вчера я получил письмо от $m.", ru))
        val (_, ru2) = he("אני מתקשר למס הכנסה כל יום")
        assertEquals("Я звоню налоговой каждый день.", Terms.unmark("Я звоню $m каждый день.", ru2))
        val (_, ru3) = he("הלכתי לחיפה אתמול")
        assertEquals("Вчера я ходил в Хайфу.", Terms.unmark("Вчера я ходил в $m.", ru3))
        assertEquals("Я живу в Хайфе.", Terms.unmark("Я живу в $m.", ru3))
    }

    @Test fun phrasesOfTheOldListComeFirstAndKeepTheirNumbers() {
        val (marked, ru) = he("לא הוקש מספר ומס הכנסה שלח מכתב")
        assertEquals("${Terms.markOf(0)} ו ${Terms.markOf(1)} שלח מכתב", marked)
        assertEquals("Номер не набран", ru[0])
        assertEquals("Номер не набран и налоговая", Terms.unmark("${Terms.markOf(0)} и ${Terms.markOf(1)}", ru))
    }

    @Test fun aTermAtTheStartOfASentenceGoesInQuotes() {
        val m = Terms.markOf(0)
        val (marked, ru) = he("מס הכנסה שלח הודעה אתמול")
        assertEquals("\"$m\" שלח הודעה אתמול", marked)
        assertEquals("Вчера налоговая отправила письмо.", Terms.unmark("Вчера \"$m\" отправила письмо.", ru))
        assertEquals("налоговая отправила письмо.", Terms.unmark("«$m» отправила письмо.", ru))
        assertEquals("налоговая отправила письмо.", Terms.unmark("$m отправила письмо.", ru))
    }

    /** The interview call of 13.12: hi-tech words the recognizer wrote in Hebrew letters go to the translator in English. */
    @Test fun hiTechWordsInHebrewLettersBecomeEnglish() {
        assertEquals(Pair("אני חלק מהצוות של data engineers, אני מ monday.com", emptyList<String>()),
            he("אני חלק מהצוות של הדאטה אנג'ינירס, אני ממאנדיי"))
        assertEquals("כל העולמות של Kafka, ו microservices, אם זה RAG", he("כל העולמות של קפקא, ומיקרוסרוויסים, אם זה רעג").first)
        assertEquals("כמה של agents, בתוך ה-Weare-houte", he("כמה של agentים, בתוך ה-Weare-houte").first)
        assertEquals("תגיד לי על experience שלך", he("תגיד לי על ההקפיריאנס שלך").first)
    }

    @Test fun lostOrDoubledMarkIsStillNoticed() {
        val (_, ru) = he("ממס הכנסה")
        assertNull(Terms.unmark("письмо от налоговой", ru))
        assertNull(Terms.unmark("${Terms.markOf(0)} и ${Terms.markOf(0)}", ru))
    }

    @Test fun theMarkStyleOfTheMeasurementIsKept() {
        Terms.markStyle = "xq"
        val (marked, ru) = he("קיבלתי מכתב ממס הכנסה אתמול")
        assertEquals("קיבלתי מכתב מ XQA אתמול", marked)
        assertEquals("Я получил письмо от налоговой.", Terms.unmark("Я получил письмо от XQA.", ru))
    }

    @Test fun englishTermIsReplacedInPlace() {
        val (marked, ru) = he("טיילנו בהר המכוש")
        assertEquals("טיילנו ב Mount Pickaxe", marked)
        assertTrue(ru.isEmpty())
    }

    @Test fun theOwnWordListStillWorksWhereTheSharedOneHasNothing() {
        val (marked, ru) = he("אני גר בכרמיאל עם המשפחה")
        assertTrue(marked, marked.contains(Terms.markOf(0)))
        assertEquals(1, ru.size)
    }

    @Test fun textWithHebrewPointsIsLeftAlone() {
        val text = "ממס הכנסה וגם אָזוֹר"
        assertEquals(text, SharedTerms.mark(text, mutableListOf(), 0))
    }

    @Test fun anEmptyDictionaryChangesNothing() {
        SharedTerms.load("he\tru\ten\tscope\tregister\ttopic\tsource\tprefix\tforms\n")
        val (marked, ru) = he("קיבלתי מכתב ממס הכנסה אתמול")
        assertEquals("קיבלתי מכתב ממס הכנסה אתמול", marked)
        assertTrue(ru.isEmpty())
    }

    @Test fun withoutTheDictionaryTheAppWorksAsBefore() {
        SharedTerms.unload()
        val (marked, ru) = he("קיבלתי מכתב ממס הכנסה אתמול")
        assertEquals("קיבלתי מכתב ממס הכנסה אתמול", marked)
        assertTrue(ru.isEmpty())
    }
}
