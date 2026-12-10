package com.markin.hebrewlive

import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** «Пробный звонок» (0.26.0): the other side from a file, read into the live engine. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class SimTest {
    private val ctx: android.content.Context = ApplicationProvider.getApplicationContext()

    @After fun off() = Sim.stop("тест")

    @Test fun resampleKeepsDurationAndShape() {
        val one = ShortArray(24_000) { (10_000 * Math.sin(2 * Math.PI * 440 * it / 24_000.0)).toInt().toShort() }
        val out = Sim.resample(one, 24_000, 16_000)
        assertEquals(16_000, out.size)
        assertTrue(out.maxOf { it.toInt() } in 9_000..10_000)
        assertTrue(Sim.resample(one, 16_000, 16_000) === one)
    }

    @Test fun firstChannelOfStereo() =
        assertEquals(listOf<Short>(1, 3, 5), Sim.firstChannel(shortArrayOf(1, 2, 3, 4, 5, 6), 2).toList())

    @Test fun startAndStopSwitchTheSimCall() {
        Sim.start(File(ctx.cacheDir, "other.wav"))
        assertTrue(Sim.on)
        Sim.stop("тест")
        assertFalse(Sim.on)
    }

    @Test fun theFileIsGivenOnce() {
        Sim.start(File(ctx.cacheDir, "missing.wav"))
        assertNull(Sim.input())   // not decodable: nothing, and not again
        assertNull(Sim.input())
    }

    @Test fun historyKeepsTheSimMark() {
        val s = History.Session("20261207-100000", "call", 1L).apply { sim = true }
        assertTrue(History.Session.fromJson(s.toJson()).sim)
        assertFalse(History.Session.fromJson(History.Session("x", "call", 1L).toJson()).sim)
    }
}
