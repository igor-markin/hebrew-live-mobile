package com.markin.hebrewlive.live

import org.junit.Assert.assertEquals
import org.junit.Test

class RuNumbersTest {
    private fun d(s: String) = RuNumbers.digits(s)

    /** The calls of 06.12 16:15 and 16:48. */
    @Test fun countFromTheCalls() {
        assertEquals("1, 2, 3, 4, 5, 6, 7, 8, 9, 10", d("раз-два три-четыре пять-шесть семь восемь девять десять"))
        assertEquals("1, 2, 3, 4, 5, 6, 7, 8, 9, 10 как хорошо меня слышно.",
            d("Раз-два три-четыре пять-шесть семь восемь девять десять как хорошо меня слышно."))
        assertEquals("1, 2, 3, 4, 5, 6, 7, 8, 9, 10.", d("Раз, два, три, четыре, пять, шесть, семь, восемь, девять, десять."))
    }

    @Test fun compounds() {
        assertEquals("25", d("двадцать пять"))
        assertEquals("125 шекелей", d("сто двадцать пять шекелей"))
        assertEquals("в 10 утра", d("в десять утра"))
        assertEquals("2000", d("две тысячи"))
        assertEquals("3450", d("три тысячи четыреста пятьдесят"))
        assertEquals("19", d("девятнадцать"))
        assertEquals("20, 30", d("двадцать тридцать"))
    }

    @Test fun datesOnlyBeforeAMonth() {
        assertEquals("25 мая", d("двадцать пятого мая"))
        assertEquals("на 1 декабря", d("на первое декабря"))
        assertEquals("3 числа", d("третьего числа"))
        assertEquals("первый этаж", d("первый этаж"))
        assertEquals("во второй раз", d("во второй раз"))
    }

    @Test fun wordsThatStay() {
        assertEquals("один из них", d("один из них"))
        assertEquals("ещё раз, 2 раза", d("ещё раз, два раза"))
        assertEquals("Разговор", d("Разговор"))
        assertEquals("пятница", d("пятница"))
        assertEquals("Здравствуйте, я хочу записаться.", d("Здравствуйте, я хочу записаться."))
    }

    @Test fun oneInACompound() = assertEquals("21 день", d("двадцать один день"))
}
