package com.markin.hebrewlive.live

import com.markin.hebrewlive.Translator
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * A recorded call through the phone's append-only screen on a computer, in real time: recognizer events
 * (scripts/asr_events.py) -> AppendLive -> MiLMMT through a host build of the same JNI translator.
 * Runs only when -Preplay.events is given.
 */
class ReplayTest {
    @Test
    fun replay() {
        val events = System.getProperty("replay.events")
        assumeTrue(events != null)
        val translator = Translator(File(System.getProperty("replay.model")!!), 4)
        val model = object : RawModel {
            override fun generateRaw(prompt: String, maxTokens: Int, bounds: IntArray?, upto: Int, onText: (String, Boolean) -> Boolean) =
                translator.generateRaw(prompt, maxTokens, bounds, upto, onText)
            override fun lastCallInfo(): Map<String, Any?> = translator.lastStats.let {
                mapOf("stop" to it.stop, "prompt_tokens" to it.promptTokens, "reused_tokens" to it.reusedTokens, "prompt_ms" to it.promptMs,
                    "tokens" to it.tokens, "gen_ms" to it.genMs, "tok_per_s" to it.tokensPerSecond, "alignatt" to translator.attention,
                    "aligned" to it.aligned, "mass" to it.mass, "accessible" to it.accessible, "hebrew_tokens" to it.hebrewTokens, "checks" to it.checks)
            }
        }
        val vocabulary = System.getProperty("replay.vocabulary")?.let { Vocabulary.parse(File(it).readText()) } ?: Vocabulary.EMPTY
        val out = File(System.getProperty("replay.out") ?: "replay.jsonl").bufferedWriter()
        val t0 = System.nanoTime()
        var audio = 0.0
        fun write(ev: String, fields: Map<String, Any?>) = synchronized(out) {
            out.write(JSONObject(fields + mapOf("ev" to ev, "audio_s" to audio, "wall_s" to (System.nanoTime() - t0) / 1e9)).toString())
            out.write("\n")
            out.flush()
        }
        val mt = ClauseMt(model, { vocabulary }) { fields -> write(fields["ev"] as String, fields - "ev") }
        // the control panel's switches: -Preplay.settings=alignatt=false,deadline=3.0
        System.getProperty("replay.settings")?.split(",")?.filter { it.contains("=") }?.forEach {
            val (name, value) = it.split("=", limit = 2)
            check(LiveSettings.set(name.trim(), value.trim())) { "unknown setting $it" }
        }
        translator.attention = LiveSettings.alignAtt
        check(translator.attention == LiveSettings.alignAtt) { "no context for AlignAtt" }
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
