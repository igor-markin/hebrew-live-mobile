package com.markin.hebrewlive.live

import org.junit.Assert.assertEquals
import org.junit.Test

class GreetingTest {
    @Test fun nameThenShalom() = assertEquals("מכבי דנט, שלום המרפאות סגורות", LiveText.greetingComma("מכבי דנט שלום המרפאות סגורות"))
    @Test fun alreadyMarked() = assertEquals("מכבי דנט, שלום", LiveText.greetingComma("מכבי דנט, שלום"))
    @Test fun shalomFirst() = assertEquals("שלום מה שלומך", LiveText.greetingComma("שלום מה שלומך"))
    @Test fun farIntoTheSentence() = assertEquals("אני רוצה לדבר איתך על שלום עכשיו",
        LiveText.greetingComma("אני רוצה לדבר איתך על שלום עכשיו"))

    // Issue #6, call 29.11 12:27 on 0.16.2: «מכבי, שלום, אני איה.»
    private fun greeted(he: String, ru: String) = LiveText.greetingWords(he, ru.split(" ")).joinToString(" ")

    @Test fun peaceBecomesHello() = assertEquals("Маккаби, здравствуйте, я Ая.", greeted("מכבי, שלום, אני איה.", "Маккаби, мир, я Ая."))
    @Test fun goodbyeBecomesHello() =
        assertEquals("Маккаби, здравствуйте, я Ая.", greeted("מכבי, שלום, אני איה.", "Маккаби, до свидания, я Ая."))
    @Test fun kazakhBecomesHello() =
        assertEquals("Маккаби, здравствуйте, это Я.", greeted("מכבי, שלום, אני איה.", "Маккаби, Сәлем, это Я."))
    @Test fun capitalGoodbye() = assertEquals("Здравствуйте, это Ая.", greeted("שלום, אני איה.", "До свидания, это Ая."))
    @Test fun realGoodbyeStays() =
        assertEquals("Спасибо, до свидания.", greeted("תודה שלום ולהתראות", "Спасибо, до свидания."))
    @Test fun helloStays() = assertEquals("Маккаби, здравствуйте.", greeted("מכבי שלום", "Маккаби, здравствуйте."))
    @Test fun shalomLateIsNotLookedAt() =
        assertEquals("Я хочу поговорить с тобой о мире, мир.", greeted("אני רוצה לדבר איתך על שלום עכשיו", "Я хочу поговорить с тобой о мире, мир."))
}
