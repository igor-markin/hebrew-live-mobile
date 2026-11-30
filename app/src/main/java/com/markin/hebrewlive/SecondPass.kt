package com.markin.hebrewlive

import com.markin.hebrewlive.live.ClauseMt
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
            val pairs = ArrayDeque<Pair<String, String>>()
            for (l in lines.filter { it.side == side }.sortedBy { it.at }) {
                if (stop()) return false
                var ru = l.ru2
                if (ru.isBlank()) {
                    n++
                    progress(n, todo)
                    val he = LiveText.heardFix(l.he).let { if (MenuWords.enabled) MenuWords.fix(it) else it }
                    if (hint != null && l.ru.isNotBlank()) hint(hintOf(l.ru))
                    val r = mt.generate(he, "", pairs.toList(), close = true, why = "second_4b")
                    if (stop()) return false   // cut by a call: not a translation
                    ru = LiveText.balanceQuotes(r.words).joinToString(" ")
                    // nothing came back: the live translation stays the line's text (an empty ru2 would be tried again)
                    done(l, ru.ifBlank { l.ru.ifBlank { "…" } })
                }
                if (LiveText.saysSomething(ru)) {
                    pairs.addLast(LiveText.asEnded(l.he) to LiveText.asEnded(ru))
                    while (pairs.size > context) pairs.removeFirst()
                }
            }
        }
        return true
    }
}

/**
 * The second translation by an instruction model (0.19.1.3, Igor 30.11 «проверь Gemma вместо 4b»): Gemma 4 E4B
 * translated the Mac set as well as MiLMMT-4B (62.1 against 62.0 chrF++, on the calls' phrases 49.8 against 41.2).
 * Each line alone, in Gemma 4's chat template with the system prompt of that test; the raw prompt below gave the same
 * text as llama-server's chat call on 15 of 15 phrases (Mac, 30.11).
 */
object LlmSecond {
    const val SYSTEM = "You are a professional translator. Translate the user's Hebrew text into Russian. The Hebrew comes " +
        "from automatic speech recognition and may lack punctuation. Keep all numbers, dates, times, prices and names. " +
        "Output only the Russian translation, nothing else."

    /** Where the model's answer starts: the draft given as a guess starts there too. */
    const val ANSWER = "<|turn>model\n"

    /** Gemma 4's template (enable_thinking off) with the BOS written out: the native call adds none. */
    fun prompt(he: String): String = "<bos><|turn>system\n$SYSTEM<turn|>\n<|turn>user\n$he<turn|>\n$ANSWER"

    /** The models this path is for: the Gemma 4 instruction models of the catalog. */
    fun handles(m: ModelSpec): Boolean = m.kind == "llm" && m.id.startsWith("gemma4-")

    /**
     * As [SecondPass.translate], for one line at a time with no context. `call(prompt, budget)` gives the model's text;
     * `hint`: the 1B's line as the guess, null without it.
     */
    fun translate(lines: List<History.Line>, call: (String, Int) -> String, hint: ((String) -> Unit)?, stop: () -> Boolean,
                  progress: (Int, Int) -> Unit, done: (History.Line, String) -> Unit): Boolean {
        val todo = lines.filter { it.ru2.isBlank() }.sortedWith(compareBy({ it.side }, { it.at }))
        for ((n, l) in todo.withIndex()) {
            if (stop()) return false
            progress(n + 1, todo.size)
            val he = LiveText.heardFix(l.he).let { if (MenuWords.enabled) MenuWords.fix(it) else it }
            if (hint != null && l.ru.isNotBlank()) hint(ANSWER + l.ru)
            // the desktop's budget for a phrase: 4 x source tokens + 32 (source tokens ~ chars / 3), within 96..512
            val out = call(prompt(he), (4 * (he.length / 3 + 1) + 32).coerceIn(96, 512))
            if (stop()) return false
            val ru = LiveText.balanceQuotes(Translator.clean(out).split(Regex("\\s+")).filter { it.isNotEmpty() }).joinToString(" ")
            done(l, ru.ifBlank { l.ru.ifBlank { "…" } })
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
            info = mapOf("stop" to s.stop, "prompt_tokens" to s.promptTokens, "prompt_ms" to s.promptMs, "tokens" to s.tokens,
                "gen_ms" to s.genMs, "first_token_ms" to s.firstTokenMs, "passes" to s.passes, "taken" to s.taken, "model" to t.modelName) + t.info()
        }
    }

    override fun lastCallInfo(): Map<String, Any?> = info
}
