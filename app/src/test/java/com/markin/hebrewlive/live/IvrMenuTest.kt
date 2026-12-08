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

    @Test fun pressWithLachatzu() {
        val item = IvrMenu.parse(5, he("לשירות לקוחות לחצו 3"), "Для обслуживания клиентов нажмите 3.", 5.0)!!
        assertEquals('3', item.digit)
        assertEquals("Обслуживания клиентов", item.label)
        assertEquals("לשירות לקוחות", item.hebrew)
    }

    @Test fun chooseWithBachru() {
        val item = IvrMenu.parse(6, he("לבירור חשבון בחרו שתיים"), "Чтобы узнать о счёте, выберите 2.", 6.0)!!
        assertEquals('2', item.digit)
        assertEquals("לבירור חשבון", item.hebrew)
    }

    @Test fun buttonFirst() {
        val item = IvrMenu.parse(7, he("הקישו 1 למוקד המידע"), "Нажмите 1 — информационный центр.", 7.0)!!
        assertEquals('1', item.digit)
        assertEquals("Информационный центр", item.label)
        assertEquals("למוקד המידע", item.hebrew)
    }

    @Test fun buttonFirstAfterPlease() {
        val item = IvrMenu.parse(8, he("אנא לחצו כוכבית לחזרה לתפריט"), "Пожалуйста, нажмите звёздочку, чтобы вернуться в меню.", 8.0)!!
        assertEquals('*', item.digit)
        assertEquals("לחזרה לתפריט", item.hebrew)
    }

    @Test fun pressWithoutSubjectIsNoItem() = assertNull(IvrMenu.parse(9, he("אנא הקישו 1"), "Пожалуйста, нажмите 1.", 9.0))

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

    /** 0.24.2 (Maccabi Dent, 06.12 16:28): the Russian item is said in Russian, the number as a word. */
    @Test fun russianItemWithNumberWord() {
        val spoken = "Для перевода звонка к оператору, говорящему на русском языке, нажмите девять."
        val garbled = he("עוד לי פריבוד הזמן כקפיראטה רוגבריה שמונה, רוסקא מיזיקיה, נזמיתי דירי")
        val item = IvrMenu.parse(13, garbled, spoken, 70.0, spoken)!!
        assertEquals('9', item.digit)
        assertEquals("Перевода звонка к оператору, говорящему на…", item.label)
        assertNull(IvrMenu.parse(13, garbled, spoken, 70.0))
    }

    @Test fun russianNumberWords() {
        val words = listOf("ноль", "один", "два", "три", "четыре", "пять", "шесть", "семь", "восемь", "девять")
        for ((d, w) in words.withIndex()) {
            val item = IvrMenu.parseRussian(1, "Чтобы записаться к врачу, нажмите $w.", 0.0)
            assertEquals(w, ('0' + d), item?.digit)
            assertEquals("Записаться к врачу", item?.label)
        }
        assertEquals('*', IvrMenu.parseRussian(1, "Для возврата в главное меню нажмите звёздочку.", 0.0)?.digit)
        assertEquals('#', IvrMenu.parseRussian(1, "Для повтора нажмите на кнопку решётку", 0.0)?.digit)
        assertEquals('2', IvrMenu.parseRussian(1, "Нажмите двойку, чтобы поговорить с врачом.", 0.0)?.digit)
        assertEquals('3', IvrMenu.parseRussian(1, "Нажмите 3 — часы работы.", 0.0)?.digit)
    }

    @Test fun russianNotAMenu() {
        assertNull(IvrMenu.parseRussian(1, "Здравствуйте, вы позвонили в клинику.", 0.0))
        assertNull(IvrMenu.parseRussian(1, "Нажмите кнопку и ждите ответа.", 0.0))
        assertNull(IvrMenu.parseRussian(1, "Если нажмите девять раз подряд, ничего не будет.", 0.0))
    }

    /** Hebrew number words 0–9 after «הקישו»: an item with the digit. */
    @Test fun hebrewNumberWords() {
        val words = listOf("אפס", "אחת", "שתיים", "שלוש", "ארבע", "חמש", "שש", "שבע", "שמונה", "תשע")
        for ((d, w) in words.withIndex()) {
            val item = IvrMenu.parse(1, he("לשירות בשפה הרוסית הקישו $w"), "Для обслуживания на русском языке нажмите $d.", 0.0)
            assertEquals(w, ('0' + d), item?.digit)
            assertEquals("Обслуживания на русском языке", item?.label)
        }
    }

    /** 0.24.3: a menu item said to Igor, button first, the subject whole. */
    @Test fun spokenItem() {
        val spoken = "Для перевода звонка к оператору, говорящему на русском языке, нажмите девять."
        val item = IvrMenu.parse(13, he("עוד לי"), spoken, 70.0, spoken)!!
        assertEquals("девять — для перевода звонка к оператору, говорящему на русском языке", item.spoken)
        val wa = IvrMenu.parse(6, he("לשירות בוואטסאפ הקישו 1"), "Для обслуживания в WhatsApp нажмите 1.", 0.0)!!
        assertEquals("один — для обслуживания в WhatsApp", wa.spoken)
        assertEquals("Обслуживания в WhatsApp", wa.label)
        val rep = IvrMenu.parse(10, he("למעבר לנציג שירות הקישו 4"), "Чтобы перейти к представителю службы, нажмите 4.", 0.0)!!
        assertEquals("четыре — чтобы перейти к представителю службы", rep.spoken)
    }
    /** 0.24.6: card 21 of the call 06.12 18:25 named four buttons; one item alone is one. */
    @Test fun severalPresses() {
        val he = "לקבלת שירות בוואטסאפ ההנהג ישו אחת, להשמעה וביטול מועד תור קיים ההנהג ישו 2, לשירותי עזרה ראשונה ההנהג ישו 3, למעבר לנציג בנושא אורתודנטיה אנא הקישו 7."
        val ru = "Для обслуживания в WhatsApp нажмите 1, чтобы отменить запись нажмите 2, для первой помощи нажмите 3, для ортодонтии нажмите 7."
        assertEquals(true, IvrMenu.presses(he.split(" "), ru) > 1)
        assertEquals(1, IvrMenu.presses("למעבר לנציג בנושא אורתודנטיה אנא הקישו 7.".split(" "), "Для ортодонтии нажмите 7."))
        assertEquals(1, IvrMenu.presses(emptyList(), "Для перевода звонка к оператору, говорящему на русском языке, нажмите девять."))
    }
}
