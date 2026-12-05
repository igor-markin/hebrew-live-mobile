package com.markin.hebrewlive.live

/** What the append-only screen needs from the model: one raw greedy call. */
interface RawModel {
    /**
     * `onText` gets the whole generated text after each token, and whether the attention that chose that token
     * reached a Hebrew word the call may not cover; false stops. `bounds`: null, or the UTF-8 byte offsets in
     * the prompt of the Hebrew and its words; `upto`: how many of them the call may cover (-1: no attention
     * stop). Returns the text generated.
     */
    fun generateRaw(prompt: String, maxTokens: Int, bounds: IntArray?, upto: Int, onText: (String, Boolean) -> Boolean): String
    /** One line about the last call for the journal: stop reason, tokens, timings. */
    fun lastCallInfo(): Map<String, Any?>
    /** The language of the next calls' output, "ru", "he" or "en": the model may compute only that language's tokens. */
    fun target(lang: String) {}
    /**
     * A translator that is not a language model (Bergamot, trial 05.12): the new words of the open sentence for this
     * call, given its Hebrew, the translation shown and how many words the call may cover; null: ask [generateRaw].
     */
    fun chunk(text: String, forced: String, close: Boolean, upto: Int?, from: String, to: String): String? = null
}

class ClauseResult(val words: List<String>, val stop: String, val endMark: String? = null, val tokens: Int = 0)

/**
 * Translation of a growing Hebrew sentence that only ever adds to the shown translation. Port of the
 * desktop's clause_mt.py. The stop before the model gets ahead of the Hebrew is AlignAtt, as on the desktop
 * (`upto`: the translator's attention reaches a Hebrew word after the first `upto` words, see translator_jni.cpp),
 * or, with it off on the control panel, a word count (`frontier`): about the Russian words the Hebrew words this
 * call may cover take. Either way the Hebrew after them is in view.
 *
 * The sentence's Hebrew so far is given with the translation already shown as a forced prefix, and the
 * model continues it. A sentence end («.», «?») the Hebrew has not reached stops it (the words before
 * are kept, `endMark` says which end the model wanted); a loop and a word cap stop it too.
 */
class ClauseMt(private val model: RawModel, private val vocabulary: () -> Vocabulary, private val trace: (Map<String, Any?>) -> Unit) {
    @Volatile var cancelled: () -> Boolean = { false }

    /**
     * `text`: the open sentence's Hebrew up to where this call may translate; `forced`: its translation shown so
     * far; `pairs`: earlier (Hebrew, translation) sentences as context; `close`: the sentence is over, translate to
     * the end, no sentence stop; `maxNew`: at most this many new words; `upto`: AlignAtt, the call may cover the
     * first `upto` words of `text`; `frontier`: without it, at most this many new words minus one.
     * Stops: 'end' (the model finished), 'frontier', 'sentence', 'cap', 'repetition', 'meta' (not a translation), 'cancel'.
     */
    fun generate(text: String, forced: String, pairs: List<Pair<String, String>>, close: Boolean = false, maxNew: Int? = null,
                 why: String = "", frontier: Int? = null, upto: Int? = null): ClauseResult {
        // The owner's words as sentences translated before this one: the model follows them best that way. But it
        // may take the same Hebrew in the open sentence for done and add nothing: then the words go once more as
        // a list above the task (desktop cli.clause_generate, Maccabi call replay 26.11).
        // A dictated number (a phone, a card, a code): digits as heard, not the model's guess (Pixel 28.11: the model
        // changed and dropped digits of a dictated number).
        LiveText.dictatedDigits(text)?.let { digits ->
            val shown = words(forced)
            val all = words(digits)
            if (shown.size <= all.size && all.take(shown.size).map(::bare) == shown.map(::bare)) {
                trace(mapOf("ev" to "digits", "he" to text, "out" to digits, "why" to why))
                return ClauseResult(all.drop(shown.size), "end", null, 0)
            }
        }
        val heard = if (LiveSettings.vocabulary) vocabulary().heard(text) else emptyList()
        val terms = heard
        var result = run(text, forced, terms.map { (he, ru) -> "$he." to "$ru." } + pairs, close, maxNew, emptyList(), why, frontier, upto)
        if (result.stop == "meta" && result.words.isEmpty() && pairs.isNotEmpty()) {
            // The model answered about the task, not with a translation; journal 20261127-195725: after a broken
            // word («נפרטים») it followed its own wrong earlier sentence. Once more without the earlier sentences.
            result = run(text, forced, terms.map { (he, ru) -> "$he." to "$ru." }, close, maxNew, emptyList(), why, frontier, upto)
            trace(mapOf("ev" to "append_meta_retry", "words" to result.words.size, "stop" to result.stop))
        }
        if (close && pairs.isNotEmpty() && forced.isEmpty() && runaway(text, result)) {
            // The earlier sentences took over: a short sentence came back as a translation of the one before
            // (second pass 28.11: «לא הוקש מספר» → «В Маккаби Дент нет контактного центра…»). Once more without them.
            val alone = run(text, forced, terms.map { (he, ru) -> "$he." to "$ru." }, close, maxNew, emptyList(), why, frontier, upto)
            trace(mapOf("ev" to "append_runaway_retry", "words" to alone.words.size, "stop" to alone.stop, "was" to result.words.size))
            if (alone.words.isNotEmpty() && !runaway(text, alone)) result = alone
        }
        if (terms.isNotEmpty() && result.words.isEmpty() && result.stop == "end") {
            result = run(text, forced, pairs, close, maxNew, terms, why, frontier, upto)
            trace(mapOf("ev" to "append_terms_listed", "terms" to terms.size, "words" to result.words.size, "stop" to result.stop))
        }
        val greeted = LiveText.greetingWords(text, result.words)
        if (greeted !== result.words) result = ClauseResult(greeted, result.stop, result.endMark, result.tokens)
        return result
    }

    /**
     * An English phrase of the call in Russian, whole (the live screen shows English the recognizer heard in a
     * Hebrew call: [Foreign]). Stops: 'end', 'cap', 'repetition', 'meta', 'cancel'.
     */
    fun translateEnglish(text: String, why: String = "english"): ClauseResult =
        run(text, "", emptyList(), close = true, maxNew = null, terms = emptyList(), why = why, from = "English")

    /**
     * One whole sentence of a call's transcript from `from` to `to` ("he", "ru", "en"), with earlier sentences
     * as `pairs` (source, translation). Hebrew to Russian goes the live way, with the owner's words.
     */
    fun translateSentence(text: String, from: String, to: String, pairs: List<Pair<String, String>>, why: String = "transcript"): ClauseResult {
        if (from == "he" && to == "ru") return generate(text, "", pairs, close = true, why = why)
        val first = run(text, "", pairs, close = true, maxNew = null, terms = emptyList(), why = why, from = NAMES[from]!!, to = NAMES[to]!!)
        if (pairs.isEmpty() || (first.words.isNotEmpty() && !runaway(text, first))) return first
        val alone = run(text, "", emptyList(), close = true, maxNew = null, terms = emptyList(), why = why, from = NAMES[from]!!, to = NAMES[to]!!)
        return if (alone.words.isNotEmpty()) alone else first
    }

    fun prompt(text: String, forced: String, pairs: List<Pair<String, String>>, terms: List<Pair<String, String>>): String =
        parts(text, forced, pairs, terms).let { (head, tail) -> head + text + tail }

    /** The prompt before and after `text`. */
    private fun parts(text: String, forced: String, pairs: List<Pair<String, String>>, terms: List<Pair<String, String>>,
                      from: String = "Hebrew", to: String = "Russian"): Pair<String, String> {
        val before = pairs.joinToString(" ") { it.first }
        val done = pairs.map { it.second }.filter { it.isNotEmpty() }.joinToString(" ")
        // The owner's words as a list above the task, not as sentences translated before this one.
        val glossary = if (terms.isEmpty()) "" else
            "Use these translations of names and terms:\n" + terms.joinToString("") { (he, ru) -> "$he = $ru\n" }
        val head = glossary + "Translate this from $from to $to:\n$from: " + (if (before.isNotEmpty()) "$before " else "")
        return head to "\n$to:" + (if (done.isNotEmpty()) " $done" else "") + (if (forced.isNotEmpty()) " $forced" else "")
    }

    /** UTF-8 byte offsets of `text` in the prompt and of each of its words split on ' ', as the JNI takes them. */
    private fun bounds(head: String, text: String): IntArray {
        val start = head.toByteArray(Charsets.UTF_8).size
        val out = mutableListOf(start, start + text.toByteArray(Charsets.UTF_8).size)
        var at = start
        for (word in text.split(" ")) {
            val size = word.toByteArray(Charsets.UTF_8).size
            out += at
            out += at + size
            at += size + 1
        }
        return out.toIntArray()
    }

    private fun words(text: String) = text.split(Regex("\\s+")).filter { it.isNotEmpty() }

    private fun bare(word: String) = word.trim { !it.isLetterOrDigit() }

    /** Far more Russian than the Hebrew can hold, or cut at the word limit: the context, not the sentence, was translated. */
    private fun runaway(text: String, r: ClauseResult): Boolean {
        val he = words(text).size
        return r.stop == "cap" || r.words.size > 2 * he + 4
    }

    private fun run(text: String, forced: String, pairs: List<Pair<String, String>>, close: Boolean, maxNew: Int?,
                    terms: List<Pair<String, String>>, why: String, frontier: Int? = null, upto: Int? = null,
                    from: String = "Hebrew", to: String = "Russian"): ClauseResult {
        val began0 = System.nanoTime()
        val code = { name: String -> NAMES.entries.firstOrNull { it.value == name }?.key ?: "" }
        model.chunk(text, forced, close, upto, code(from), code(to))?.let { out ->
            val result = ClauseResult(words(out), if (close || upto == null) "end" else "frontier", null, 0)
            trace(mapOf("ev" to "mt", "why" to why, "close" to close, "he" to text, "forced" to forced, "out" to out,
                "words" to result.words.joinToString(" "), "stop" to result.stop, "from" to from, "to" to to, "upto" to upto,
                "ms" to (System.nanoTime() - began0) / 1e6) + model.lastCallInfo())
            return result
        }
        val (head, tail) = parts(text, forced, pairs, terms, from, to)
        val prompt = head + text + tail
        model.target(NAMES.entries.firstOrNull { it.value == to }?.key ?: "")
        val watch = !close && upto != null
        var limit = 3 * words(text).size + 3 - words(forced).size
        if (maxNew != null) limit = minOf(limit, maxNew)
        // The stand-in for AlignAtt: the Hebrew after the words this call may cover is in view, and at most
        // `frontier` new words are kept, about what those words take in Russian.
        val atFrontier = frontier != null && frontier - 1 < limit
        if (frontier != null) limit = minOf(limit, frontier - 1)
        val tokenLimit = 6 * maxOf(1, limit) + 24   // a «word» without spaces never reaches the word limit
        val hebrewEnded = LiveText.SENTENCE_END.containsMatchIn(text.trim().takeLast(1))
        val shown = words(forced)
        var previous = ""
        var tokens = 0
        var endedOnce = false
        var checked = 0
        var stopped: ClauseResult? = null
        val began = System.nanoTime()
        val raw = model.generateRaw(prompt, tokenLimit + 1, if (watch) bounds(head, text) else null,
            if (watch) upto!! else -1) { whole, atAttention ->
            if (cancelled()) {
                stopped = ClauseResult(words(whole).dropLast(1), "cancel", null, tokens)
                return@generateRaw false
            }
            val piece = if (whole.startsWith(previous)) whole.substring(previous.length) else whole
            if (!close) {
                val end = LiveText.SENTENCE_END.find(piece)
                if (end != null && !hebrewEnded) {
                    if (tokens == 0 && !endedOnce) {
                        endedOnce = true   // ended right after the shown words: let it, once, and go on
                    } else {
                        stopped = ClauseResult(words(previous), "sentence", end.value, tokens)
                        return@generateRaw false
                    }
                }
            }
            if (atAttention) {
                // the token that reached a word not to be covered is not taken, nor a word it would go on
                val kept = words(previous)
                val newWord = previous.isEmpty() || previous.endsWith(" ") || whole.startsWith("$previous ")
                stopped = ClauseResult(if (newWord) kept else kept.dropLast(1), "frontier", null, tokens)
                return@generateRaw false
            }
            tokens++
            previous = whole
            val new = words(whole)
            if (tokens >= tokenLimit || new.size > limit + 1) {
                stopped = ClauseResult(new.dropLast(1), if (atFrontier && tokens < tokenLimit) "frontier" else "cap", null, tokens)
                return@generateRaw false
            }
            if (new.size - 1 > checked) {   // a word was finished: the last one may still grow
                checked = new.size - 1
                val keep = LiveText.runaway(shown, new.dropLast(1), text)
                if (keep != null) {
                    stopped = ClauseResult(new.take(keep), "repetition", null, tokens)
                    return@generateRaw false
                }
                val clean = LiveText.meta(shown, new.dropLast(1), hebrewOk = to == "Hebrew")
                if (clean != null) {
                    stopped = ClauseResult(new.take(clean), "meta", null, tokens)
                    return@generateRaw false
                }
            }
            true
        }
        val info = model.lastCallInfo()
        val ended = stopped ?: when (info["stop"]) {
            "eos", "newline" -> ClauseResult(words(raw), "end", null, tokens)
            "cancel" -> ClauseResult(words(raw).dropLast(1), "cancel", null, tokens)
            "budget" -> ClauseResult(words(raw).dropLast(1), "cap", null, tokens)
            else -> ClauseResult(words(raw).dropLast(1), info["stop"]?.toString() ?: "error", null, tokens)
        }
        // the last word is not looked at while it may still grow
        val result = LiveText.meta(shown, ended.words)?.let { ClauseResult(ended.words.take(it), "meta", null, ended.tokens) } ?: ended
        trace(mapOf("ev" to "mt", "why" to why, "close" to close, "he" to text, "forced" to forced, "out" to raw,
            "words" to result.words.joinToString(" "), "stop" to result.stop, "end_mark" to result.endMark,
            "context_pairs" to pairs.size, "terms" to terms.size, "from" to from, "to" to to, "limit" to limit, "upto" to upto, "word_frontier" to frontier, "prompt" to prompt,
            "ms" to (System.nanoTime() - began) / 1e6) + info)
        return result
    }

    companion object {
        /** The languages of a call's transcript, as the prompt names them. */
        val NAMES = mapOf("he" to "Hebrew", "ru" to "Russian", "en" to "English")
    }
}

