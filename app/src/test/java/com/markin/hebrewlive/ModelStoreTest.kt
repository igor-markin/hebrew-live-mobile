package com.markin.hebrewlive

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.RandomAccessFile

/** The three translation sets on the phone (0.32.0), the versions «О моделях» shows, and the one-time clean-up. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class ModelStoreTest {
    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val store = ModelStore(context)

    private fun put(p: LangPack) = p.files.forEach { f ->
        store.file(f).apply { parentFile!!.mkdirs() }.let { RandomAccessFile(it, "rw").use { r -> r.setLength(f.size) } }
    }

    private fun ready(p: LangPack) { put(p); File(store.folder, p.lang + ".verified").writeText("ok") }

    @Test fun enruThreeIsTheDesktopBaseOfTheRegistry() {
        val model = LangPacks.RU.files.first { it.name == "model.bin" }
        assertEquals(42_992_955L, model.size)
        assertEquals("0ef9a209c5edc46692750e7505b3695655b1c7c3ec73058b641201ef18c481ce", model.sha256)
        assertTrue(LangPacks.RU.files.all { it.folder == "enru30" && it.pair == "enru" })
        assertEquals("3.0", LangPacks.INFO.first { it.pair == "enru" }.version)
        assertEquals(listOf("heen", "enru"), LangPacks.INFO.map { it.pair })
    }

    /** A set is ready only with its mark and every file at its size; the folder of each direction is the one of its set. */
    @Test fun aSetIsReadyWithMarkAndEveryFile() {
        assertTrue(store.ready().isEmpty())
        put(LangPacks.HE)
        assertFalse("no mark yet", store.isReady(LangPacks.HE))
        File(store.folder, "he.verified").writeText("ok")
        assertTrue(store.isReady(LangPacks.HE))
        assertEquals(mapOf("heen" to store.dir("heen")), store.dirs())
        ready(LangPacks.RU)
        ready(LangPacks.HE_BIG)
        assertEquals(listOf("he", "he-big", "ru"), store.ready().map { it.lang })
        assertEquals(mapOf("heen" to store.dir("heen"), "enru" to store.dir("enru30"), LangPacks.HE_BIG_PAIR to store.dir(LangPacks.HE_BIG_PAIR)), store.dirs())
        assertEquals(LangPacks.ALL.sumOf { it.size }, store.usedBytes())
        // a file cut short makes its set not ready
        store.file(LangPacks.RU.files.first()).let { RandomAccessFile(it, "rw").use { r -> r.setLength(10) } }
        assertFalse(store.isReady(LangPacks.RU))
    }

    @Test fun hebrewRecognizerRevisionIsTheOneDownloaded() {
        val script = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "scripts/fetch-deps.sh") }.first { it.isFile }.readText()
        assertTrue(script.contains("ASR_REPO=${Core.HE_ASR_REPO}\n"))
        assertTrue(script.contains("ASR_REV=${Core.HE_ASR_REV}\n"))
    }

    /** 0.32.0: what the removed features left is deleted; the three sets, the recognizers and the user's files stay. */
    @Test fun cleanUpRemovesOnlyWhatTheAppNoLongerUses() {
        val external = requireNotNull(context.getExternalFilesDir(null))
        val cache = context.cacheDir
        fun file(base: File, name: String, bytes: Int = 100) = File(base, name).apply { parentFile!!.mkdirs(); writeBytes(ByteArray(bytes)) }
        // to go
        for (n in listOf("bergamot/enhe/model.bin", "bergamot/ruen/model.bin", "bergamot/enru/model.bin",
            "models/bluev3/model.onnx", "models/vosk-ru/am/final.mdl", "models/milmmt-old/model.gguf",
            "mt_ab.txt", "mt_marks.txt", "sim/phrases-he.wav")) file(external, n)
        for (n in listOf("call-voice.wav", "sim-phrase.wav", "blue-call.wav", "to-me-3.wav")) file(cache, n)
        // to stay
        for (n in listOf("bergamot/heen/model.bin", "bergamot/enru30/model.bin", "bergamot/heen-big/model.bin", "bergamot/he.verified",
            "models/${SpeechPack.FOLDER}/encoder.onnx", "models/${VoskPack.EN.folder}/tokens.txt", "sim/call.wav", "history/a.json")) file(external, n)
        file(cache, "other.tmp")

        val done = Cleanup.run(external, cache)

        for (n in listOf("bergamot/enhe", "bergamot/ruen", "bergamot/enru", "models/bluev3", "models/vosk-ru", "models/milmmt-old",
            "mt_ab.txt", "mt_marks.txt", "sim/phrases-he.wav")) assertFalse(n, File(external, n).exists())
        for (n in listOf("call-voice.wav", "sim-phrase.wav", "blue-call.wav", "to-me-3.wav")) assertFalse(n, File(cache, n).exists())
        for (n in listOf("bergamot/heen/model.bin", "bergamot/enru30/model.bin", "bergamot/heen-big/model.bin", "bergamot/he.verified",
            "models/${SpeechPack.FOLDER}/encoder.onnx", "models/${VoskPack.EN.folder}/tokens.txt", "sim/call.wav", "history/a.json")) assertTrue(n, File(external, n).exists())
        assertTrue(File(cache, "other.tmp").exists())
        assertEquals(13 * 100L, done.freed)
        assertEquals(13, done.removed.size)
        // again: nothing is left to remove
        assertEquals(0L, Cleanup.run(external, cache).freed)
    }
}
