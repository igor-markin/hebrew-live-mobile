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

/** «Пробный звонок» (0.26.0): the other side from a file, what would go into the call to me and the recording. */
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

    @Test fun blocksOfHundredMs() {
        val b = Sim.blocks(ShortArray(4_000), 1_600)
        assertEquals(listOf(1_600, 1_600, 800), b.map { it.size })
    }

    @Test fun wavIsReadBackByTheCallVoice() {
        val f = File(ctx.cacheDir, "sim-test.wav")
        Sim.writeWav(f, ShortArray(16_000) { it.toShort() }, 16_000)
        assertEquals(44 to 16_000, CallVoice.wavHeader(f))
        assertEquals(44L + 32_000, f.length())
    }

    @Test fun whatGoesIntoTheCallReachesTheRecording() {
        val f = File(ctx.cacheDir, "sim-say.wav")
        Sim.writeWav(f, ShortArray(12_000) { 1000 }, 24_000)   // 0.5 s at 24 kHz
        Sim.start(File(ctx.cacheDir, "other.wav"))
        val out = Sim.play(f, 44, 24_000)
        assertTrue(out, out.startsWith("ok: sim"))
        assertFalse(Sim.playing)
        // 0.5 s at 16 kHz in 100 ms blocks, then silence
        val got = generateSequence { Sim.uplink.poll() }.toList()
        assertEquals(8_000, got.sumOf { it.size })
        assertTrue(got.first().all { it in 990..1010 })
        assertEquals(1_600, Sim.nextUplink().size)
    }

    @Test fun simTakesNoCallThroughTheApp() {
        val v = CallVoice(ctx)
        Sim.start(File(ctx.cacheDir, "other.wav"))
        assertTrue(v.redirect(true, 1).startsWith("вкл"))
        Sim.stop("тест")
        assertTrue(v.redirect(false).startsWith("выкл"))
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

    @Test fun simPhrasesAreHebrew() {
        assertEquals(10, Core.SIM_PHRASES.size)
        for (p in Core.SIM_PHRASES) assertTrue(p, p.any { it in '\u05D0'..'\u05EA' } && p.none { it in 'а'..'я' || it in 'А'..'Я' })
    }
}
