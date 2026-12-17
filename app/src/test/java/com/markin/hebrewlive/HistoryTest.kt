package com.markin.hebrewlive

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.file.Files

class HistoryTest {
    @Test fun roundTrip() {
        val s = History.Session("20261128-105200", "call", 1_000L, 135_000L)
        s.lines += History.Line(1, "other", 16.0, "מכבי דנט שלום", "«Маккаби Дент», здравствуйте.", true)
        s.lines += History.Line(100_000, "me", 80.0, "שלום", "Здравствуйте.", true)
        s.presses += History.Press('5', "Ссылка на приложение", 58.0)
        val back = History.Session.fromJson(JSONObject(s.toJson().toString()))
        assertEquals(s.lines, back.lines)
        assertEquals(s.presses, back.presses)
        assertEquals(134L, back.seconds)
        assertEquals("«Маккаби Дент», здравствуйте.", back.summary)
    }

    @Test fun storeKeepsAndDeletes() {
        val dir = Files.createTempDirectory("history").toFile()
        val h = History(dir)
        val old = History.Session("a", "call", 0L, 60_000L)
        val new = History.Session("b", "mic", System.currentTimeMillis())
        h.save(old)
        h.save(new)
        val again = History(dir)
        assertEquals(listOf("b", "a"), again.all().map { it.id })
        again.delete("a")
        assertEquals(listOf("b"), History(dir).all().map { it.id })
    }

    /** The "my side" line survives a save and is told in the text export. */
    @Test fun mine() {
        val s = History.Session("20261206-170000", "call", 1_000L, 60_000L)
        s.lines += History.Line(1_000_001, "me", 20.0, "1, 2, 3", "Раз-два-три", true, "ru", "Раз-два-три")
        val back = History.Session.fromJson(JSONObject(s.toJson().toString()))
        assertEquals(s.lines, back.lines)
        assertEquals("1, 2, 3", CallText.translation(back, back.lines[0]))
        val txt = CallText.txt("Звонок", "06.12", back)
        org.junit.Assert.assertTrue(txt, txt.contains("Раз-два-три\nПеревод: 1, 2, 3"))
    }

    /** A call saved by an earlier version, with its recording fields, still reads; they are dropped. */
    @Test fun oldJsonReads() {
        val o = JSONObject("""{"id":"x","kind":"call","start_ms":1000,"end_ms":61000,"recording":"content://m/1","sides":"both",
            "peaks_other":"AAEC","loudest_db":-20.0,"sim":true,"lines":[{"id":1,"side":"other","at":1.0,"he":"שלום","ru":"Привет","final":true}]}""")
        val s = History.Session.fromJson(o)
        assertEquals(60L, s.seconds)
        assertEquals("Привет", s.summary)
        org.junit.Assert.assertFalse(s.toJson().has("recording"))
    }
}
