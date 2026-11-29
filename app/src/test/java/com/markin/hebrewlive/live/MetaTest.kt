package com.markin.hebrewlive.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** LiveText.meta on the answers Gemma 4 E2B gave in journal 20261127-195725 instead of a translation. */
class MetaTest {
    private fun w(text: String) = text.split(" ").filter { it.isNotEmpty() }

    @Test fun askingWhatToTranslate() =
        assertEquals(0, LiveText.meta(emptyList(), w("Уточните, пожалуйста, что именно вы хотите перевести.")))

    @Test fun retellingWithHebrew() =
        assertEquals(1, LiveText.meta(w("Уточните, пожалуйста, что именно вы хотите перевести"),
            w(". Фраза \"נפרטים עבור מרפאת חיפה, הקישו 2\" переводится как: \"Уточните")))

    @Test fun noteAfterTranslation() =
        assertEquals(5, LiveText.meta(emptyList(), w("В часы работы центра, позвоните. (Уточнение: … работы центра, наберите 4.)")))

    @Test fun hebrewWordCut() = assertEquals(2, LiveText.meta(w("Для клиники"), w("в Хайфе, הקישו 2")))

    @Test fun translationsKept() {
        assertNull(LiveText.meta(emptyList(), w("Для получения ссылки наберите 5.")))
        assertNull(LiveText.meta(w("Уточните, пожалуйста,"), w("время вашего визита.")))
        assertNull(LiveText.meta(w("Пожалуйста, что именно вы хотите перевести"), w("и куда.")))
    }
}
