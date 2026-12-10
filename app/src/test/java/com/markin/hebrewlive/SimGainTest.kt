package com.markin.hebrewlive

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** 10.12: a sim call's other side follows the call's loudness while «Сказать» is on. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class SimGainTest {
    @After fun reset() { Sim.otherGain = 1f }

    @Test fun relayGainReachesTheSim() {
        assertEquals(1f, Sim.otherGain)
        val cv = CallVoice(RuntimeEnvironment.getApplication())
        cv.relayGain = 0.2f
        assertEquals(0.2f, Sim.otherGain)
        cv.relayGain = 1f
        assertEquals(1f, Sim.otherGain)
    }
}
