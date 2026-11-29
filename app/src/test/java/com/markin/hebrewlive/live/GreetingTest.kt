package com.markin.hebrewlive.live

import org.junit.Assert.assertEquals
import org.junit.Test

class GreetingTest {
    @Test fun nameThenShalom() = assertEquals("מכבי דנט, שלום המרפאות סגורות", LiveText.greetingComma("מכבי דנט שלום המרפאות סגורות"))
    @Test fun alreadyMarked() = assertEquals("מכבי דנט, שלום", LiveText.greetingComma("מכבי דנט, שלום"))
    @Test fun shalomFirst() = assertEquals("שלום מה שלומך", LiveText.greetingComma("שלום מה שלומך"))
    @Test fun farIntoTheSentence() = assertEquals("אני רוצה לדבר איתך על שלום עכשיו",
        LiveText.greetingComma("אני רוצה לדבר איתך על שלום עכשיו"))
}
