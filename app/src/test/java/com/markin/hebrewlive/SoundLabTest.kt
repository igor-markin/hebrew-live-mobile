package com.markin.hebrewlive

import org.junit.Assert.assertEquals
import org.junit.Test

/** The sound lab (0.52.0): a preset comes back as it was saved; a probe's file name says its settings. */
class SoundLabTest {
    @Test fun presetRoundTrip() {
        val c = SoundLab.Config(src = SoundLab.Src.CAMCORDER, direction = true, zoom = true, ns = true, gainDb = 12,
            rnnoise = true, aec = true, pause = 0.6, join = 1.5)
        assertEquals(c, SoundLab.Config.fromJson(c.toJson()))
        assertEquals(SoundLab.Config(), SoundLab.Config.fromJson(SoundLab.Config().toJson()))
    }

    @Test fun probeNameSaysTheSettings() {
        val c = SoundLab.Config(src = SoundLab.Src.CAMCORDER, direction = true, zoom = true, rnnoise = true, pause = 0.8, join = 2.0)
        assertEquals("camcorder-dir1-zoom1_ns0-agc0-g20_rn1-dfn0-aec0_p0.8-j2.0", c.tag())
        assertEquals("voice_rec_ns0-agc0-g20_rn0-dfn0-aec0_pdef-jdef", SoundLab.Config().tag())
    }

    @Test fun oneChannelOfThree() {
        // frames of (c0, c1, c2) at 48 kHz: three frames make one 16 kHz sample
        val buf = shortArrayOf(1, 10, 100, 2, 20, 200, 3, 30, 300)
        assertEquals(2.toShort(), MultiMicInput.one(buf, 0, 0))
        assertEquals(200.toShort(), MultiMicInput.one(buf, 0, 2))
        assertEquals(74.toShort(), MultiMicInput.mix(buf, 0))
    }
}
