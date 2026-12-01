package com.markin.hebrewlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PrompterTest {
    @Test fun picksNumbersOfCardsOnly() {
        assertEquals(listOf(4, 7, 1), Prompter.picked("[4, 7, 1]"))
        assertEquals(listOf(13, 2, 26), Prompter.picked("Ответ: [13, 99, 2, 26, 5]"))
        assertEquals(emptyList<Int>(), Prompter.picked("нет"))
    }

    @Test fun scoresOnlyLinesWithAnswers() {
        assertEquals(true, Prompter.hit("I2", listOf(1, 13, 2)))
        assertEquals(false, Prompter.hit("I2", listOf(1, 2, 3)))
        assertEquals(null, Prompter.hit("I4", listOf(1, 2, 3)))   // no card fits
        assertEquals(11, Prompter.LINES.count { Prompter.LABELS[it.first]?.isNotEmpty() == true })
    }

    @Test fun countsWellFormedCards() {
        assertEquals(2, Prompter.cardsIn("```json\n[{\"he\":\"שלום\",\"ru\":\"Здравствуйте\",\"when\":\"в начале\"},{\"he\":\"תודה\",\"ru\":\"Спасибо\",\"when\":\"в конце\"}]\n```"))
        assertEquals(1, Prompter.cardsIn("[{\"he\":\"שלום\",\"ru\":\"Здравствуйте\",\"when\":\"в начале\"},{\"he\":\"\",\"ru\":\"x\",\"when\":\"y\"}]"))
        assertEquals(-1, Prompter.cardsIn("[{\"he\": \"שלום\""))
    }

    @Test fun promptsAreGemmaChatWithPlaceholdersOnly() {
        val p = Prompter.preparePrompt()
        assertTrue(p.startsWith("<bos><|turn>system\n") && p.endsWith("<|turn>model\n"))
        assertTrue("{ТЗ}" in p)
        assertEquals(26, Prompter.CARDS.size)
        // no long digit runs (ID or phone numbers) anywhere in the prompts or cards
        val all = p + Prompter.PICK_SYSTEM + Prompter.LINES.joinToString { it.second + it.third }
        assertTrue(Regex("\\d{5,}").find(all) == null)
    }
}
