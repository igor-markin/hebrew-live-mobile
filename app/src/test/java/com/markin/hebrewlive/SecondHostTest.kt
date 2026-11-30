package com.markin.hebrewlive

import com.markin.hebrewlive.live.ClauseMt
import com.markin.hebrewlive.live.Vocabulary
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * The second translation of a recorded call on this computer, through a host build of the JNI translator:
 * -Preplay.events=<a session's .jsonl> -Preplay.model=<GGUF, a MiLMMT or Gemma> -Preplay.lib=<dir> -Preplay.out=<file>
 * -Preplay.settings=<catalog id of the model>. Runs only with those.
 */
class SecondHostTest {
    @Test fun second() {
        val events = System.getProperty("replay.events")
        val id = System.getProperty("replay.settings")
        assumeTrue(events != null && id != null && System.getProperty("replay.model") != null)
        val byCard = linkedMapOf<Int, JSONObject>()
        for (line in File(events!!).readLines()) JSONObject(line).let { byCard[it.getInt("card")] = it }
        val s = History.Session("host", "call", 1L)
        for ((card, o) in byCard) s.lines += History.Line(card, "other", o.optDouble("start_audio_s", 0.0), o.getString("he"), o.getString("ru"), true)
        val vocabulary = System.getProperty("replay.vocabulary")?.let { Vocabulary.parse(File(it).readText()) } ?: Vocabulary.EMPTY
        val out = File(System.getProperty("replay.out") ?: "second.jsonl").bufferedWriter()
        Translator(File(System.getProperty("replay.model")!!), 4).use { t ->
            t.guess = Translator.GUESS
            val raw = DirectModel(t, id!!, { false }) { }
            val mt = ClauseMt(raw, { vocabulary }) { f -> synchronized(out) { out.write(JSONObject(f).toString()); out.write("\n"); out.flush() } }
            val t0 = System.nanoTime()
            SecondPass.translate(SecondPass.lines(s), mt, { h -> t.hint(h) }, 0, { false }, { _, _ -> }) { l, ru ->
                synchronized(out) {
                    out.write(JSONObject(mapOf("ev" to "line", "he" to l.he, "draft" to l.ru, "ru2" to ru, "s" to (System.nanoTime() - t0) / 1e9)).toString())
                    out.write("\n"); out.flush()
                }
            }
        }
        out.close()
    }
}
