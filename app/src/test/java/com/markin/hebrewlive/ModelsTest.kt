package com.markin.hebrewlive

import com.markin.hebrewlive.live.LiveSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.19.0: the catalog, the per-model shortlist, the speed counter and the speed test's phrases. */
class ModelsTest {
    @After fun reset() {
        LiveSettings.shortlists.clear()
        LiveSettings.models.clear()
        LiveSettings.models.putAll(Catalog.DEFAULTS)
    }

    @Test fun catalogIsConsistent() {
        assertEquals(Catalog.ALL.size, Catalog.ALL.map { it.id }.toSet().size)
        assertEquals(Catalog.ALL.size, Catalog.ALL.map { it.file }.toSet().size)
        for (m in Catalog.ALL) {
            assertTrue(m.id, m.sha256.matches(Regex("[0-9a-f]{64}")))
            assertTrue(m.id, m.revision.matches(Regex("[0-9a-f]{40}")))
            assertTrue(m.id, m.size > 100_000_000L)
            assertTrue(m.id, m.tasks.all { it in Catalog.TASKS })
        }
        for ((task, id) in Catalog.DEFAULTS) assertTrue(task, task in Catalog.byId(id)!!.tasks)
        // the 1B of 0.18 keeps its file, so a phone that has it does not download it again (the Bergamot trial starts with Bergamot)
        if (!BuildConfig.BERGAMOT) assertEquals("MiLMMT-46-1B-v1.0.Q8_0.gguf", Catalog.LIVE_DEFAULT.file)
    }

    @Test fun shortlistPerModel() {
        assertEquals("ru", LiveSettings.targetFor("milmmt-1b-q8", "ru"))   // the default
        assertTrue(LiveSettings.set("shortlist:milmmt-1b-q8", "ru_en"))
        assertEquals("ru+en", LiveSettings.targetFor("milmmt-1b-q8", "ru"))
        assertEquals("he", LiveSettings.targetFor("milmmt-1b-q8", "he"))
        assertEquals("ru", LiveSettings.targetFor("milmmt-4b-q4km", "ru"))
        assertTrue(LiveSettings.set("shortlist:milmmt-4b-q4km", "off"))
        assertEquals("", LiveSettings.targetFor("milmmt-4b-q4km", "ru"))
        assertEquals("", LiveSettings.targetFor("milmmt-1b-q8", ""))
        assertTrue(!LiveSettings.set("shortlist:milmmt-1b-q8", "en"))
        assertTrue(!LiveSettings.set("shortlist:nope", "ru"))
    }

    @Test fun oldShortlistSwitchIsTheLiveModels() {
        org.junit.Assume.assumeFalse("the Bergamot trial's live model has no shortlist", BuildConfig.BERGAMOT)
        assertTrue(LiveSettings.set("shortlist", "false"))
        assertEquals("off", LiveSettings.shortlistOf("milmmt-1b-q8"))
        assertTrue(LiveSettings.set("shortlist", "true"))
        assertEquals("ru", LiveSettings.shortlistOf("milmmt-1b-q8"))
        assertEquals("ru", LiveSettings.snapshot()["shortlist"])
    }

    @Test fun modelOfATask() {
        assertTrue(LiveSettings.set("model:second", "gemma4-e4b-q4km"))
        assertEquals("gemma4-e4b-q4km", LiveSettings.models["second"])
        // 0.19.4: the spare models and «Разбор звонка» are gone from the catalog
        assertTrue(!LiveSettings.set("model:second", "milmmt-4b-q6k"))
        assertTrue(!LiveSettings.set("model:summary", "gemma4-e4b-q4km"))
        assertEquals(listOf("live", "second"), Catalog.TASKS)
        assertEquals(listOf("milmmt-1b-q8", "milmmt-4b-q4km", "gemma4-e4b-q4km"), Catalog.ALL.map { it.id })
        assertTrue(!LiveSettings.set("model:live", "gemma4-e4b-q4km"))   // not a translator
        assertTrue(!LiveSettings.set("model:other", "milmmt-1b-q8"))
    }

    @Test fun speedSums() {
        var s = Speed(model = "milmmt-1b-q8", shortlist = "ru", guess = true)
        s += MtStats(20, 100.0, 30, 900.0, 150.0, passes = 20)
        s += MtStats(20, 100.0, 10, 300.0, 250.0, passes = 10)
        assertEquals(2, s.calls)
        assertEquals(40.0 * 1000 / 1200, s.tokensPerSecond, 1e-9)
        assertEquals(30.0, s.msPerToken, 1e-9)
        assertEquals(40.0 / 30, s.tokensPerPass, 1e-9)
        assertEquals(200.0, s.firstTokenMs, 1e-9)
        assertTrue(s.line(), s.line().contains("ток/с") && s.line().contains("мс/токен") && s.line().contains("ток/проход"))
        assertEquals("шортлист русский, угадывание вкл", s.switches())
        val back = Speed.fromJson(org.json.JSONObject(s.toJson().toString()))
        assertNotNull(back)
        assertEquals(s, back)
    }

    @Test fun speedTestPhrases() {
        assertEquals(20, SpeedTest.PHRASES.size)
        assertEquals(20, SpeedTest.PHRASES.toSet().size)
        assertEquals(40, SpeedTest.TEXTS.size)
        for (i in SpeedTest.PHRASES.indices) {
            assertEquals(SpeedTest.PHRASES[i], SpeedTest.TEXTS[2 * i + 1])
            assertTrue(SpeedTest.PHRASES[i].startsWith(SpeedTest.TEXTS[2 * i]))
        }
    }

    @Test fun historyKeepsTheSpeed() {
        val s = History.Session("20261130-120000", "call", 1L)
        s.speed = Speed(model = "milmmt-1b-q8", calls = 3, tokens = 40, genMs = 1000.0, passes = 25, firstMs = 600.0)
        val back = History.Session.fromJson(org.json.JSONObject(s.toJson().toString()))
        assertEquals(s.speed, back.speed)
        val old = History.Session.fromJson(org.json.JSONObject(History.Session("x", "call", 1L).toJson().toString()))
        assertEquals(null, old.speed)
    }
}
