package com.markin.hebrewlive

import com.markin.hebrewlive.live.ClauseMt
import com.markin.hebrewlive.live.LiveSettings
import com.markin.hebrewlive.live.LiveText
import com.markin.hebrewlive.live.MenuWords
import com.markin.hebrewlive.live.RawModel

/**
 * The second translation after a call (0.19.1): the «second» model (MiLMMT-4B) translates each Hebrew line of the call
 * again, whole sentence, with the sentences before it on the same side as context, as the pass after the call does
 * with the 1B. The live translation (1B) of the line is given as the guess of the call (Igor 30.11, «угадывать по
 * черновику 1B»): where the 4B writes the same words, it takes several tokens per pass.
 */
object SecondPass {
    /** The lines the second translation is for: Hebrew, with words. */
    fun lines(s: History.Session): List<History.Line> = s.lines.filter { it.lang == "he" && LiveText.hasWords(it.he) }

    /** `s` still wants a second translation by `model`: Russian, with Hebrew lines, not done by that model. */
    fun needed(s: History.Session, model: String): Boolean =
        s.target == "ru" && lines(s).isNotEmpty() && !(s.second == model && s.secondDone)

    /** What a call to [translate] does to `s` first: a translation by another model goes, its lines start again. */
    fun begin(s: History.Session, model: String) {
        if (s.second == model) return
        for (i in s.lines.indices) if (s.lines[i].ru2.isNotEmpty()) s.lines[i] = s.lines[i].copy(ru2 = "")
        s.second = model
        s.secondDone = false
        s.secondSpeed = null
        s.secondSeconds = 0.0
    }

    /** The context of a line: [LiveSettings.window] with `context` sentences. */
    fun windowOf(pairs: List<Pair<String, String>>, context: Int): List<Pair<String, String>> {
        if (!LiveSettings.contextPairs) return pairs.takeLast(context)
        return LiveSettings.window(pairs) { it.first.length + it.second.length }
    }

    /** The draft given to the model before a line: the 1B's words as the model would write them. */
    fun hintOf(draft: String): String = "Russian: $draft"

    /**
     * Translates the lines of `lines` that have no `ru2` yet; `done(line, ru2)` gets each as it is ready. `hint`: null
     * without the 1B's drafts. Returns true when every line was done, false when `stop` cut it short.
     */
    fun translate(lines: List<History.Line>, mt: ClauseMt, hint: ((String) -> Unit)?, context: Int, stop: () -> Boolean,
                  progress: (Int, Int) -> Unit, done: (History.Line, String) -> Unit): Boolean {
        val todo = lines.count { it.ru2.isBlank() }
        var n = 0
        for (side in lines.map { it.side }.distinct()) {
            val pairs = ArrayList<Pair<String, String>>()
            for (l in lines.filter { it.side == side }.sortedBy { it.at }) {
                if (stop()) return false
                var ru = l.ru2
                if (ru.isBlank()) {
                    n++
                    progress(n, todo)
                    val he = LiveText.heardFix(l.he).let { if (MenuWords.enabled) MenuWords.fix(it) else it }
                    if (hint != null && l.ru.isNotBlank()) hint(hintOf(l.ru))
                    val r = mt.generate(he, "", windowOf(pairs, context), close = true, why = "second_4b")
                    if (stop()) return false   // cut by a call: not a translation
                    ru = LiveText.balanceQuotes(r.words).joinToString(" ")
                    // nothing came back: the live translation stays the line's text (an empty ru2 would be tried again)
                    done(l, ru.ifBlank { l.ru.ifBlank { "…" } })
                }
                if (LiveText.saysSomething(ru)) {
                    pairs.add(LiveText.asEnded(l.he) to LiveText.asEnded(ru))
                    while (pairs.size > 64) pairs.removeAt(0)
                }
            }
        }
        return true
    }
}

/**
 * A translator as [ClauseMt] sees it, outside the live engine: the second translation and the speed tests. Every call
 * goes to `calls` (its speed); `stop` ends a call at its next token.
 */
class DirectModel(private val t: Translator, private val modelId: String, private val stop: () -> Boolean,
                  private val calls: (MtStats) -> Unit) : RawModel {
    @Volatile private var info: Map<String, Any?> = mapOf("stop" to "error")

    override fun target(lang: String) {
        t.target(com.markin.hebrewlive.live.LiveSettings.targetFor(modelId, lang))
    }

    override fun generateRaw(prompt: String, maxTokens: Int, bounds: IntArray?, upto: Int, onText: (String, Boolean) -> Boolean): String {
        try {
            return t.generateRaw(prompt, maxTokens, bounds, upto) { text, frontier -> !stop() && onText(text, frontier) }
        } finally {
            val s = t.lastStats
            calls(s)
            info = mapOf("stop" to s.stop, "prompt_tokens" to s.promptTokens, "reused_tokens" to s.reusedTokens, "prompt_ms" to s.promptMs, "tokens" to s.tokens,
                "gen_ms" to s.genMs, "first_token_ms" to s.firstTokenMs, "passes" to s.passes, "taken" to s.taken, "model" to t.modelName) + t.info()
        }
    }

    override fun lastCallInfo(): Map<String, Any?> = info
}
