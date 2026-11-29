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
     * Stops: 'end' (the model finished), 'frontier', 'sentence', 'cap', 'repetition', 'cancel'.
     */
    fun generate(text: String, forced: String, pairs: List<Pair<String, String>>, close: Boolean = false, maxNew: Int? = null,
                 why: String = "", frontier: Int? = null, upto: Int? = null): ClauseResult {
        // The owner's words as sentences translated before this one: the model follows them best that way. But it
        // may take the same Hebrew in the open sentence for done and add nothing: then the words go once more as
        // a list above the task (desktop cli.clause_generate, Maccabi call replay 26.11).
        val terms = if (LiveSettings.vocabulary) vocabulary().heard(text) else emptyList()
        var result = run(text, forced, terms.map { (he, ru) -> "$he." to "$ru." } + pairs, close, maxNew, emptyList(), why, frontier, upto)
        if (terms.isNotEmpty() && result.words.isEmpty() && result.stop == "end") {
            result = run(text, forced, pairs, close, maxNew, terms, why, frontier, upto)
            trace(mapOf("ev" to "append_terms_listed", "terms" to terms.size, "words" to result.words.size, "stop" to result.stop))
        }
        return result
    }

    fun prompt(text: String, forced: String, pairs: List<Pair<String, String>>, terms: List<Pair<String, String>>): String =
        parts(text, forced, pairs, terms).let { (head, tail) -> head + text + tail }

    /** The prompt before and after `text`. */
    private fun parts(text: String, forced: String, pairs: List<Pair<String, String>>, terms: List<Pair<String, String>>): Pair<String, String> {
        val before = pairs.joinToString(" ") { it.first }
        val done = pairs.map { it.second }.filter { it.isNotEmpty() }.joinToString(" ")
        // The owner's words as a list above the task, not as sentences translated before this one.
        val glossary = if (terms.isEmpty()) "" else
            "Use these translations of names and terms:\n" + terms.joinToString("") { (he, ru) -> "$he = $ru\n" }
        val head = glossary + "Translate this from Hebrew to Russian:\nHebrew: " + (if (before.isNotEmpty()) "$before " else "")
        return head to "\nRussian:" + (if (done.isNotEmpty()) " $done" else "") + (if (forced.isNotEmpty()) " $forced" else "")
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

    private fun run(text: String, forced: String, pairs: List<Pair<String, String>>, close: Boolean, maxNew: Int?,
                    terms: List<Pair<String, String>>, why: String, frontier: Int? = null, upto: Int? = null): ClauseResult {
        val (head, tail) = parts(text, forced, pairs, terms)
        val prompt = head + text + tail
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
            }
            true
        }
        val info = model.lastCallInfo()
        val result = stopped ?: when (info["stop"]) {
            "eos", "newline" -> ClauseResult(words(raw), "end", null, tokens)
            "cancel" -> ClauseResult(words(raw).dropLast(1), "cancel", null, tokens)
            "budget" -> ClauseResult(words(raw).dropLast(1), "cap", null, tokens)
            else -> ClauseResult(words(raw).dropLast(1), info["stop"]?.toString() ?: "error", null, tokens)
        }
        trace(mapOf("ev" to "mt", "why" to why, "close" to close, "he" to text, "forced" to forced, "out" to raw,
            "words" to result.words.joinToString(" "), "stop" to result.stop, "end_mark" to result.endMark,
            "context_pairs" to pairs.size, "terms" to terms.size, "limit" to limit, "upto" to upto, "word_frontier" to frontier, "prompt" to prompt,
            "ms" to (System.nanoTime() - began) / 1e6) + info)
        return result
    }
}
