package com.markin.hebrewlive.live

import com.markin.hebrewlive.BergamotEngine
import com.markin.hebrewlive.LangPacks
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * A recorded call through the phone's append-only screen on a computer, in real time: recognizer events
 * (scripts/asr_events.py) -> AppendLive -> Bergamot through a host build of the same JNI bridge (scripts/host_jni.sh).
 * -Preplay.model: a folder with the models' folders as on the phone (heen/, enru/: model.bin, lex.bin, vocab.spm).
 * Runs only when -Preplay.events is given.
 */
class ReplayTest {
    @Test
    fun replay() {
        val events = System.getProperty("replay.events")
        assumeTrue(events != null)
        val folder = File(System.getProperty("replay.model")!!)
        // each direction with its set's engine settings, as ModelStore gives them on the phone: OPUS-MT big has no
        // alphas and needs int8shiftAll (08.12: with the default int8shiftAlphaAll the engine aborted on the first call)
        val engine = LangPacks.ALL.flatMap { p -> p.pairs.map { it to p.engine } }.toMap()
        val translator = BergamotEngine(folder.listFiles()!!.filter { File(it, "model.bin").isFile }.associate { it.name to it }, engine)
        val model = object : RawModel {
            override fun chunk(text: String, forced: String, close: Boolean, upto: Int?, from: String, to: String): String? =
                translator.chunk(text, forced, close, upto, from, to)
            override fun finalChunk(text: String, forced: String, close: Boolean, upto: Int?, from: String, to: String): String? =
                translator.chunk(text, forced, close, upto, from, to, final = true)
            override fun lastCallInfo(): Map<String, Any?> = translator.lastStats.let {
                mapOf("stop" to it.stop, "tokens" to it.tokens, "gen_ms" to it.genMs) + translator.info()
            }
        }
        // the shared dictionary as the phone loads it (Core.kt); -Preplay.terms=off replays without it
        val terms = File("src/main/assets/tirgum-core/terms.tsv")
        if (System.getProperty("replay.terms") != "off" && terms.isFile) SharedTerms.load(terms.readText()) else SharedTerms.unload()
        val out = File(System.getProperty("replay.out") ?: "replay.jsonl").bufferedWriter()
        val t0 = System.nanoTime()
        var audio = 0.0
        fun write(ev: String, fields: Map<String, Any?>) = synchronized(out) {
            out.write(JSONObject(fields + mapOf("ev" to ev, "audio_s" to audio, "wall_s" to (System.nanoTime() - t0) / 1e9)).toString())
            out.write("\n")
            out.flush()
        }
        val mt = ClauseMt(model) { fields -> write(fields["ev"] as String, fields - "ev") }
        // the control panel's switches: -Preplay.settings=deadline=3.0,numbers=false
        System.getProperty("replay.settings")?.split(",")?.filter { it.contains("=") }?.forEach {
            val (name, value) = it.split("=", limit = 2)
            check(LiveSettings.set(name.trim(), value.trim())) { "unknown setting $it" }
        }
        val live = AppendLive(mt, object : AppendLive.Listener {
            override fun onCard(card: Card) {
                if (card.closed) write("card", mapOf("card" to card.id, "he" to card.hebrewText(), "ru" to card.russianText(), "reason" to card.reason))
                else write("screen", mapOf("card" to card.id, "he" to card.hebrewText(), "ru" to card.russianText(), "covered" to card.covered))
            }
            override fun trace(event: String, fields: Map<String, Any?>) = write(event, fields)
        })
        write("settings", LiveSettings.snapshot())
        live.setSource("call")
        for (line in File(events).readLines()) {
            val e = JSONObject(line)
            audio = e.getDouble("audio_s")
            // real time: the audio arrives as fast as it was spoken
            val wait = (t0 + (audio * 1e9).toLong() - System.nanoTime()) / 1_000_000
            if (wait > 0) Thread.sleep(wait)
            live.setClock(audio)
            val tokens = e.getJSONArray("tokens").let { a -> Array(a.length()) { a.getString(it) } }
            val ts = e.getJSONArray("ts").let { a -> FloatArray(a.length()) { a.getDouble(it).toFloat() } }
            val start = e.getDouble("stream_start")
            when {
                e.optBoolean("final") -> live.collect(tokens, ts, start, true, final = true, reason = "pause pressed")
                e.getBoolean("endpoint") -> {
                    live.collect(tokens, ts, start, e.getBoolean("decoded"), final = true, reason = "silence", pause = true)
                    live.streamReset()
                }
                else -> live.collect(tokens, ts, start, e.getBoolean("decoded"))
            }
            live.tick()
        }
        live.finish("pause pressed")
        write("lags", mapOf("lags" to live.lagSnapshot()))
        out.close()
        translator.close()
    }
}
