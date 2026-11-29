package com.markin.hebrewlive.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IvrMenuTest {
    private fun he(text: String) = text.split(" ")

    @Test fun labelBeforePress() =
        assertEquals("Получить ссылку на приложение", IvrMenu.label("Чтобы получить ссылку на приложение, нажмите 5.", '5'))

    @Test fun labelWithFor() = assertEquals("Клиники Рамат-Ган", IvrMenu.label("Для клиники Рамат-Ган нажмите 1.", '1'))

    @Test fun labelAfterPress() = assertEquals("Часы работы", IvrMenu.label("Нажмите 4 — часы работы.", '4'))

    @Test fun pressVerbLeftInByTheTranslator() = assertEquals("Информационный центр",
        IvrMenu.label("Пожалуйста, нажмите на информационный центр, затем нажмите на 2.", '2'))

    @Test fun pleaseBeforePressTakesTheSubjectAfter() = assertEquals("Заказа лекарств на доставку",
        IvrMenu.label("Пожалуйста, нажмите 4, для заказа лекарств на доставку.", '4'))

    @Test fun otherDigitGivesNoLabel() = assertEquals("", IvrMenu.label("Для клиники Хайфа нажмите 2.", '3'))

    @Test fun itemFromCard() {
        val item = IvrMenu.parse(3, he("למרפאת רמת גן הקישו 1"), "Для клиники Рамат-Ган нажмите 1.", 12.0)!!
        assertEquals('1', item.digit)
        assertEquals("Клиники Рамат-Ган", item.label)
        assertEquals("למרפאת רמת גן", item.hebrew)
    }

    @Test fun numberWordIsADigit() {
        val item = IvrMenu.parse(4, he("לשעות הפעילות הקישו ארבע"), "Чтобы узнать часы работы, нажмите 4.", 20.0)!!
        assertEquals('4', item.digit)
        assertEquals("Узнать часы работы", item.label)
    }

    @Test fun notAMenu() = assertNull(IvrMenu.parse(1, he("המרפאות סגורות כעת"), "Клиники сейчас закрыты.", 1.0))

    @Test fun repeatedDigitReplacesAndPressResets() {
        val m = IvrMenu()
        m.update(1, he("למרפאת רמת גן הקישו 1"), "Для клиники Рамат-Ган нажмите 1.", 1.0)
        m.update(2, he("למרפאת חיפה הקישו 2"), "Для клиники Хайфа нажмите 2.", 3.0)
        m.update(5, he("למרפאת רמת גן הקישו 1"), "Для клиники в Рамат-Гане нажмите 1.", 9.0)
        assertEquals(listOf('1', '2'), m.list.map { it.digit })
        assertEquals("Клиники в Рамат-Гане", m.list.first().label)
        assertEquals(5, m.lastCard)
        m.reset()
        assertEquals(0, m.list.size)
    }
}
