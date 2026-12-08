package com.markin.hebrewlive

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.RandomAccessFile

/** 0.25.4: en→ru 3.0 in its own folder, 2.1 used until it is here, the versions «О моделях» shows. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class ModelsUpgradeTest {
    private val store = ModelStore(ApplicationProvider.getApplicationContext())

    private fun put(files: List<PackFile>) = files.forEach { f ->
        store.file(f).apply { parentFile!!.mkdirs() }.let { RandomAccessFile(it, "rw").use { r -> r.setLength(f.size) } }
    }

    @Test fun enruThreeIsTheDesktopBaseOfTheRegistry() {
        val model = LangPacks.ENRU_30.first { it.name == "model.bin" }
        assertEquals(42_992_955L, model.size)
        assertEquals("0ef9a209c5edc46692750e7505b3695655b1c7c3ec73058b641201ef18c481ce", model.sha256)
        assertTrue(LangPacks.ENRU_30.all { it.folder == "enru30" && it.pair == "enru" })
        assertTrue(LangPacks.ENRU_21.all { it.folder == "enru" })
        assertEquals(LangPacks.ENRU_30, LangPacks.RU.files.filter { it.pair == "enru" })
        assertEquals("3.0", LangPacks.INFO.first { it.pair == "enru" }.version)
    }

    @Test fun olderRussianKeepsTranslatingUntilThreeIsHere() {
        assertNull(store.enruVersion())
        assertFalse(store.usable(LangPacks.RU))
        // what 0.25.3 left on the phone
        put(LangPacks.ENRU_21 + LangPacks.RU.files.filter { it.pair == "ruen" })
        File(store.folder, "ru.verified").writeText("enru/model.bin old")
        assertFalse(store.isReady(LangPacks.RU))
        assertTrue(store.olderRu())
        assertTrue(store.usable(LangPacks.RU))
        assertEquals("2.1", store.enruVersion())
        assertEquals(store.dir("enru"), store.dirs()["enru"])
        assertNull(store.dirs()[BergamotEngine.ENRU_SPARE])
        // 3.0 downloaded and marked
        put(LangPacks.ENRU_30)
        File(store.folder, "ru.verified").writeText("new")
        assertTrue(store.isReady(LangPacks.RU))
        assertFalse(store.olderRu())
        assertEquals("3.0", store.enruVersion())
        assertEquals(store.dir("enru30"), store.dirs()["enru"])
        assertEquals(store.dir("ruen"), store.dirs()["ruen"])
        // П21 (07.12): 2.1 beside it, the second try when 3.0 loses a digit
        assertEquals(store.dir("enru"), store.dirs()[BergamotEngine.ENRU_SPARE])
        // 2.1 stays on the phone
        assertTrue(LangPacks.ENRU_21.all { store.file(it).isFile })
    }

    @Test fun hebrewRecognizerRevisionIsTheOneDownloaded() {
        val script = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "scripts/fetch-deps.sh") }.first { it.isFile }.readText()
        assertTrue(script.contains("ASR_REPO=${Core.HE_ASR_REPO}\n"))
        assertTrue(script.contains("ASR_REV=${Core.HE_ASR_REV}\n"))
    }
}
