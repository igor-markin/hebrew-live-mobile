package com.markin.hebrewlive

import com.markin.hebrewlive.live.ClauseMt
import com.markin.hebrewlive.live.LiveText
import com.markin.hebrewlive.live.MenuWords
import com.markin.hebrewlive.live.LiveSettings
import com.markin.hebrewlive.live.RawModel
import com.markin.hebrewlive.live.WeekdayGuard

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

    /**
     * The translator's prompt as Gemma 4's chat (0.19.1.3, Igor 30.11 «проверь Gemma вместо 4b»): the task and the Hebrew
     * in the user's turn, and what the Russian line already holds (the owner's words as earlier sentences) as the start
     * of the model's turn, so the model goes on from it as MiLMMT does. No thinking: the template's default.
     */
    /** The system prompt the Mac measured Gemma 4 E4B with (chrF++ 62.1, 30.11); 0.19.1.4. */
    const val GEMMA_SYSTEM = "You are a professional translator. Translate the user's Hebrew text into Russian. The Hebrew comes " +
        "from automatic speech recognition and may lack punctuation. Keep all numbers, dates, times, prices and names. " +
        "Output only the Russian translation, nothing else."

    fun chatPrompt(prompt: String): String {
        val cut = prompt.lastIndexOf("\nRussian:")
        val task = if (cut >= 0) prompt.substring(0, cut) else prompt
        val start = if (cut >= 0) prompt.substring(cut + "\nRussian:".length).trim() else ""
        val h = task.lastIndexOf("Hebrew: ")
        val he = if (h >= 0) task.substring(h + "Hebrew: ".length).trim() else task.trim()
        return "<bos><|turn>system\n$GEMMA_SYSTEM<turn|>\n<|turn>user\n$he<turn|>\n<|turn>model\n" + start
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
                    // 0.19.1.5 (Igor 01.12): the live translation's weekday check, here too («א' עד ה'» is Sun–Thu)
                    if (LiveSettings.weekdays && ru.isNotBlank()) ru = WeekdayGuard.fix(he, ru).first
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
 * A translator as [ClauseMt] sees it, outside the live engine: the second translation and the speed tests. Every call
 * goes to `calls` (its speed); `stop` ends a call at its next token.
 */
class DirectModel(private val t: Translator, private val modelId: String, private val stop: () -> Boolean,
                  private val calls: (MtStats) -> Unit) : RawModel {
    /** An instruction model (Gemma): the prompt goes as its chat. */
    private val chat = com.markin.hebrewlive.Catalog.byId(modelId)?.kind == "llm"
    @Volatile private var info: Map<String, Any?> = mapOf("stop" to "error")

    override fun target(lang: String) {
        t.target(com.markin.hebrewlive.live.LiveSettings.targetFor(modelId, lang))
    }

    override fun generateRaw(prompt: String, maxTokens: Int, bounds: IntArray?, upto: Int, onText: (String, Boolean) -> Boolean): String {
        try {
            val p = if (chat) SecondPass.chatPrompt(prompt) else prompt
            return t.generateRaw(p, maxTokens, if (chat) null else bounds, upto) { text, frontier -> !stop() && onText(text, frontier) }
        } finally {
            val s = t.lastStats
            calls(s)
            info = mapOf("stop" to s.stop, "prompt_tokens" to s.promptTokens, "reused_tokens" to s.reusedTokens, "prompt_ms" to s.promptMs, "tokens" to s.tokens,
                "gen_ms" to s.genMs, "first_token_ms" to s.firstTokenMs, "passes" to s.passes, "taken" to s.taken, "model" to t.modelName, "chat" to chat) + t.info()
        }
    }

    override fun lastCallInfo(): Map<String, Any?> = info
}
