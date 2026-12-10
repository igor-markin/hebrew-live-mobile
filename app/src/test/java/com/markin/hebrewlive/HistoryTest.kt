package com.markin.hebrewlive

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.file.Files

class HistoryTest {
    @Test fun roundTrip() {
        val s = History.Session("20261128-105200", "call", 1_000L, 135_000L)
        s.lines += History.Line(1, "other", 16.0, "מכבי דנט שלום", "«Маккаби Дент», здравствуйте.", true)
        s.lines += History.Line(100_000, "me", 80.0, "שלום", "Здравствуйте.", true)
        s.presses += History.Press('5', "Ссылка на приложение", 58.0)
        s.recording = "content://media/external/audio/media/7"
        s.sides = "both"
        s.peaksOther = byteArrayOf(0, 50, 100)
        val back = History.Session.fromJson(JSONObject(s.toJson().toString()))
        assertEquals(s.lines, back.lines)
        assertEquals(s.presses, back.presses)
        assertEquals(s.recording, back.recording)
        assertArrayEquals(s.peaksOther, back.peaksOther)
        assertEquals(134L, back.seconds)
        assertEquals("«Маккаби Дент», здравствуйте.", back.summary)
    }

    @Test fun storeKeepsAndExpires() {
        val dir = Files.createTempDirectory("history").toFile()
        val h = History(dir)
        val old = History.Session("a", "call", 0L, 60_000L).apply { recording = "file:///x.ogg" }
        val new = History.Session("b", "mic", System.currentTimeMillis())
        h.save(old)
        h.save(new)
        val again = History(dir)
        assertEquals(listOf("b", "a"), again.all().map { it.id })
        assertEquals(listOf("a"), again.expired(30).map { it.id })
        assertEquals(emptyList<String>(), again.expired(0).map { it.id })
        again.delete("a")
        assertEquals(listOf("b"), History(dir).all().map { it.id })
    }

    /** The second recording and the "my side" line survive a save and are told in the text export. */
    @Test fun recordingMeAndMine() {
        val s = History.Session("20261206-170000", "call", 1_000L, 60_000L)
        s.lines += History.Line(1_000_001, "me", 20.0, "1, 2, 3", "Раз-два-три", true, "ru", "Раз-два-три")
        s.recordingMe = "content://media/external/audio/media/8"
        val back = History.Session.fromJson(JSONObject(s.toJson().toString()))
        assertEquals(s.lines, back.lines)
        assertEquals(s.recordingMe, back.recordingMe)
        assertEquals("1, 2, 3", CallText.translation(back, back.lines[0]))
        val txt = CallText.txt("Звонок", "06.12", back)
        org.junit.Assert.assertTrue(txt, txt.contains("Раз-два-три\nПеревод: 1, 2, 3"))
    }
}
