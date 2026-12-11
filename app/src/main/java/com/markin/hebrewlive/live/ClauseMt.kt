package com.markin.hebrewlive.live

/** What the append-only screen needs from the translator (Bergamot, [com.markin.hebrewlive.BergamotEngine]). */
interface RawModel {
    /**
     * The new words of the open sentence for this call: `text` its source, `forced` the translation shown so far,
     * `close` the sentence is over, `upto` how many of its words the call may cover (null: all), `from` and `to`
     * "he", "ru" or "en". Null: no translator, or no language set for that way.
     */
    fun chunk(text: String, forced: String, close: Boolean, upto: Int?, from: String, to: String): String?
    /**
     * The same call for the final text of a sentence (Igor 10.12: «Черновик мини модель. Чистовик модель побольше»): the
     * bigger Hebrew model when it is loaded, else the draft's. The default is the draft's.
     */
    fun finalChunk(text: String, forced: String, close: Boolean, upto: Int?, from: String, to: String): String? =
        chunk(text, forced, close, upto, from, to)
    /** The final text comes from another model than the draft: a draft that covered the whole sentence is not the final one. */
    val finalDiffers: Boolean get() = false
    /** One line about the last call for the journal: stop reason, words, time. */
    fun lastCallInfo(): Map<String, Any?>
}

/** Whose speech it is: the speaker's and the addressee's gender ("m", "f"; "p" many), one-to-one (a call). */
class Genders(val speaker: String? = null, val addressee: String? = null, val oneToOne: Boolean = false)

class ClauseResult(val words: List<String>, val stop: String, val endMark: String? = null, val tokens: Int = 0)

/**
 * Translation of a growing sentence that only ever adds to the shown translation. The translator gets the words this
 * call may cover (`upto`) and gives the translation of the words no earlier call covered; the screen adds it.
 * Stops: 'end' (the sentence is translated to its end), 'frontier' (up to `upto`), 'cap' (cut at `maxNew`),
 * 'error' (no translator for that way).
 */
class ClauseMt(private val model: RawModel, private val trace: (Map<String, Any?>) -> Unit) {
    @Volatile var cancelled: () -> Boolean = { false }
    /** The genders of this speech now ([Gender]); `onSpeaker` gets the speaker's gender when a sentence shows it. */
    @Volatile var genders: () -> Genders = { Genders() }
    @Volatile var onSpeaker: (String) -> Unit = {}
    /** The final pass uses another model than the drafts ([RawModel.finalDiffers]); none does since 0.32.2. */
    val finalDiffers: Boolean get() = model.finalDiffers

    /**
     * `text`: the open sentence's Hebrew; `forced`: its translation shown so far; `pairs`: not used (the translator
     * takes no context, kept for the callers); `close`: the sentence is over, translate to the end; `maxNew`: at most
     * this many new words; `upto`: the call may cover the first `upto` words of `text`; `frontier`: not used;
     * `final`: the final text, by the bigger model (the drafts of the live screen come from the small one).
     */
    @Suppress("UNUSED_PARAMETER")
    fun generate(text: String, forced: String, pairs: List<Pair<String, String>>, close: Boolean = false, maxNew: Int? = null,
                 why: String = "", frontier: Int? = null, upto: Int? = null, from: String = "he", final: Boolean = false): ClauseResult {
        // English (0.25.0): straight to Russian; the Hebrew rules (dictated digits, greetings, genders) are Hebrew's
        if (from != "he") return run(text, forced, close, maxNew, why, upto, from, "ru")
        // A dictated number (a phone, a card, a code): digits as heard, not the translator's guess (Pixel 28.11: a model
        // changed and dropped digits of a dictated number).
        LiveText.dictatedDigits(text)?.let { digits ->
            val shown = words(forced)
            val all = words(digits)
            if (shown.size <= all.size && all.take(shown.size).map(::bare) == shown.map(::bare)) {
                trace(mapOf("ev" to "digits", "he" to text, "out" to digits, "why" to why))
                return ClauseResult(all.drop(shown.size), "end", null, 0)
            }
        }
        var result = run(text, forced, close, maxNew, why, upto, "he", "ru", final)
        val greeted = LiveText.greetingWords(text, result.words)
        if (greeted !== result.words) result = ClauseResult(greeted, result.stop, result.endMark, result.tokens)
        return gendered(text, forced, result, why)
    }

    /** The new words with the genders of the Hebrew and of the call ([Gender]); the shown words stay. */
    private fun gendered(text: String, forced: String, result: ClauseResult, why: String): ClauseResult {
        if (!LiveSettings.gender || result.words.isEmpty()) return result
        val heard = Gender.speaker(text)
        heard?.let { onSpeaker(it) }
        val g = genders()
        val toWhom = Gender.addressee(text)
        val speaker = heard ?: g.speaker
        val addressee = toWhom ?: g.addressee
        val singular = toWhom == "m" || toWhom == "f" || g.oneToOne && toWhom == null && !Gender.plural(text)
        val shown = words(forced)
        val fixed = Gender.fix(shown + result.words, speaker, addressee, singular).drop(shown.size)
        if (fixed == result.words) return result
        trace(mapOf("ev" to "gender", "why" to why, "he" to text, "was" to result.words.joinToString(" "),
            "now" to fixed.joinToString(" "), "speaker" to speaker, "addressee" to addressee, "singular" to singular))
        return ClauseResult(fixed, result.stop, result.endMark, result.tokens)
    }

    /** An English phrase of the call in Russian, whole (the live screen shows English the recognizer heard: [Foreign]). */
    fun translateEnglish(text: String, why: String = "english"): ClauseResult =
        run(text, "", close = true, maxNew = null, why = why, upto = null, from = "en", to = "ru")

    /**
     * One whole sentence of a call's transcript from `from` to `to` ("he", "ru", "en"); `pairs` not used. The text of
     * a finished call is a final text: the bigger Hebrew model.
     */
    @Suppress("UNUSED_PARAMETER")
    fun translateSentence(text: String, from: String, to: String, pairs: List<Pair<String, String>>, why: String = "transcript"): ClauseResult {
        if (from == "he" && to == "ru") return generate(text, "", emptyList(), close = true, why = why, final = true)
        return run(text, "", close = true, maxNew = null, why = why, upto = null, from = from, to = to, final = true)
    }

    private fun words(text: String) = text.split(Regex("\\s+")).filter { it.isNotEmpty() }

    private fun bare(word: String) = word.trim { !it.isLetterOrDigit() }

    private fun run(text: String, forced: String, close: Boolean, maxNew: Int?, why: String, upto: Int?,
                    from: String, to: String, final: Boolean = false): ClauseResult {
        val began = System.nanoTime()
        if (cancelled()) return ClauseResult(emptyList(), "cancel")
        val out = if (final) model.finalChunk(text, forced, close, upto, from, to) else model.chunk(text, forced, close, upto, from, to)
        var result = when {
            out == null -> ClauseResult(emptyList(), "error")
            close || upto == null -> ClauseResult(words(out), "end")
            else -> ClauseResult(words(out), "frontier")
        }
        if (maxNew != null && result.words.size > maxNew) result = ClauseResult(result.words.take(maxNew), "cap")
        trace(mapOf("ev" to "mt", "why" to why, "close" to close, "he" to text, "forced" to forced, "out" to out,
            "words" to result.words.joinToString(" "), "stop" to result.stop, "from" to from, "to" to to, "upto" to upto,
            "max_new" to maxNew, "final" to final, "ms" to (System.nanoTime() - began) / 1e6) + model.lastCallInfo())
        return result
    }
}
