package com.markin.hebrewlive

import com.markin.hebrewlive.live.LiveSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** «Ядер для перевода» (08.12): 1, 2 or 4, 4 by default, in the journal's settings. */
class ThreadsSettingTest {
    @After fun back() { LiveSettings.set("mt_threads", "4") }

    @Test fun coresChoice() {
        assertEquals(4, LiveSettings.snapshot()["mt_threads"])
        assertTrue(LiveSettings.set("mt_threads", "2"))
        assertEquals(2, LiveSettings.mtThreads)
        assertFalse(LiveSettings.set("mt_threads", "6"))
        assertFalse(LiveSettings.set("mt_threads", "x"))
        assertEquals(2, LiveSettings.mtThreads)
    }
}
