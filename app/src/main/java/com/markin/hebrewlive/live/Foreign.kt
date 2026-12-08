package com.markin.hebrewlive.live

/**
 * English and Russian in a Hebrew call (Igor 28.11: «У меня либо иврит в трубке, либо английский, либо русский»).
 *
 * Next to the Hebrew recognizer, the phrases where its Hebrew does not look like Hebrew also go to a second
 * recognizer for English and Russian (NeMo Parakeet TDT v3, `ForeignAsr`). On Hebrew audio that one writes the
 * Hebrew down in Latin or Cyrillic letters («Anakishu Ahat», «Шалушарба шеш») or makes up an English phrase, but
 * with little confidence, and most of its words are in no dictionary. A phrase counts as English or Russian when
 * the model was sure of its tokens and its words are real words of that language. Measured on every recorded call
 * and microphone session (28.11, scratchpad evalchunks): every Russian and English phrase of the Maccabi menu
 * found, nothing from the Hebrew taken.
 */

/** What the English/Russian recognizer heard in a stretch of audio: tokens with their times (s) and log-probabilities. */
class Heard(val text: String, val tokens: List<String>, val times: List<Float>, val logProbs: List<Float>) {
    companion object {
        val EMPTY = Heard("", emptyList(), emptyList(), emptyList())
    }
}

/** One English or Russian phrase: `start`, `end` on the session's audio clock. */
data class Speech(val lang: String, val text: String, val start: Double, val end: Double,
                  val logProb: Double = 0.0, val known: Double = 1.0, val words: Int = 0) {
    val seconds: Double get() = end - start
}

/** The most frequent words of each language (assets/lex): what a real word of it is. */
class Lexicon(private val words: Map<String, Set<String>>) {
    fun known(lang: String, word: String): Boolean {
        val w = word.lowercase()
        val set = words[lang] ?: return false
        if (w in set) return true
        // Hebrew sticks ו ה ל ב מ ש כ to the front of a word
        if (lang == "he") for (i in 1..2) {
            if (w.length - i >= 2 && w.take(i).all { it in PREFIXES } && w.substring(i) in set) return true
        }
        return false
    }

    /** Share of the words of `text` that are words of `lang`; numbers count as known. Null: no words. */
    fun share(lang: String, text: String): Double? {
        val ws = WORD.findAll(text).map { it.value }.toList()
        if (ws.isEmpty()) return null
        return ws.count { it.all(Char::isDigit) || known(lang, it) }.toDouble() / ws.size
    }

    /** How much `text` the Hebrew recognizer wrote looks like Hebrew: the share of real Hebrew words (1 with none). */
    fun hebrew(text: String): Double {
        val ws = WORD.findAll(text).map { it.value }.filter { w -> !w.all(Char::isDigit) }.toList()
        if (ws.isEmpty()) return 1.0
        return ws.count { known("he", it) }.toDouble() / ws.size
    }

    val empty: Boolean get() = words.values.all { it.isEmpty() }

    companion object {
        private const val PREFIXES = "ובלמהשכ"
        val WORD = Regex("[\\p{L}\\p{Nd}]+(?:['’][\\p{L}]+)?")
        val EMPTY = Lexicon(emptyMap())

        fun parse(lang: String, text: String): Pair<String, Set<String>> =
            lang to text.lineSequence().map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toHashSet()
    }
}

object Foreign {
    /** A phrase is taken with at least this many words, this mean token log-probability and this share of real words. */
    const val MIN_WORDS = 3
    const val MIN_LOG_PROB = -0.4
    const val MIN_KNOWN = 0.7
    /** A phrase goes to the English/Russian recognizer when its Hebrew has fewer real Hebrew words than this share. */
    const val HEBREW_BELOW = 0.8
    /**
     * A card's translation waits for the check only when its Hebrew scores below this (0.24.7): an answering
     * machine's Hebrew with its names (מכבי, דנט, אסותא) scored 0.67–1.0, Russian heard as Hebrew 0.20–0.33.
     */
    const val WAIT_BELOW = 0.6
    /** A card is English or Russian when phrases in those cover this share of its time. */
    const val CARD_SHARE = 0.5

    private val CYRILLIC = Regex("[а-яёА-ЯЁ]")
    private val LATIN = Regex("[a-zA-Z]")
    private val END = setOf(".", "?", "!")

    fun script(text: String): String? = when {
        CYRILLIC.containsMatchIn(text) -> "ru"
        LATIN.containsMatchIn(text) -> "en"
        else -> null
    }

    /** One piece of what was heard: a sentence, or the part of it in one alphabet. */
    class Chunk(val lang: String?, val text: String, val start: Double, val end: Double, val logProb: Double,
                val known: Double, val words: Int) {
        val ok: Boolean get() = lang != null && words >= MIN_WORDS && logProb >= MIN_LOG_PROB && known >= MIN_KNOWN
        fun speech() = Speech(lang!!, text, start, end, logProb, known, words)
    }

    /**
     * What `heard` (decoded from audio that starts at `offset` s) says, cut at sentence ends and where the alphabet
     * changes: «Anakishwahat Lil Hidma … Юржат Иснаин для обслуживания на русском языке» is two pieces.
     */
    fun chunks(heard: Heard, offset: Double, lexicon: Lexicon): List<Chunk> {
        class Open(val start: Float) { val tokens = mutableListOf<String>(); val probs = mutableListOf<Float>(); var lang: String? = null; var last = start }
        val pieces = mutableListOf<Open>()
        var open: Open? = null
        for (i in heard.tokens.indices) {
            val token = heard.tokens[i]
            val time = heard.times.getOrElse(i) { heard.times.lastOrNull() ?: 0f }
            val lang = script(token)
            val o = open
            if (o != null && lang != null && o.lang != null && lang != o.lang && token.startsWith(" ")) {
                pieces += o
                open = null
            }
            val cur = open ?: Open(time).also { open = it }
            cur.tokens += token
            cur.probs += heard.logProbs.getOrElse(i) { 0f }
            cur.last = time
            if (lang != null && cur.lang == null) cur.lang = lang
            if (token.trim() in END) {
                pieces += cur
                open = null
            }
        }
        open?.let { pieces += it }
        return pieces.filter { it.tokens.isNotEmpty() }.map { p ->
            val text = p.tokens.joinToString("").trim()
            val words = Lexicon.WORD.findAll(text).count()
            val known = p.lang?.let { lexicon.share(it, text) } ?: 0.0
            Chunk(p.lang, text, offset + p.start, offset + p.last + .3, p.probs.average().takeIf { !it.isNaN() } ?: -9.0, known, words)
        }
    }

    /** The English and Russian phrases in `heard`, neighbours in the same language joined. */
    fun speech(heard: Heard, offset: Double, lexicon: Lexicon): List<Speech> {
        val out = mutableListOf<Speech>()
        for (c in chunks(heard, offset, lexicon)) {
            if (!c.ok) continue
            val s = c.speech()
            val last = out.lastOrNull()
            if (last != null && last.lang == s.lang && s.start - last.end < 1.0) {
                out[out.size - 1] = last.copy(text = last.text + " " + s.text, end = s.end, words = last.words + s.words,
                    logProb = (last.logProb * last.words + s.logProb * s.words) / (last.words + s.words),
                    known = (last.known * last.words + s.known * s.words) / (last.words + s.words))
            } else out += s
        }
        return out
    }

    /** Everything `heard` says as one phrase, without the checks: the owner said what language it is. */
    fun asSaid(heard: Heard, offset: Double, lang: String): Speech? {
        val text = heard.text.trim()
        if (text.isEmpty()) return null
        val start = offset + (heard.times.firstOrNull() ?: 0f)
        val end = offset + (heard.times.lastOrNull() ?: 0f) + .3
        return Speech(lang, text, start, end, heard.logProbs.average().takeIf { !it.isNaN() } ?: 0.0, 1.0, Lexicon.WORD.findAll(text).count())
    }
}

/**
 * Cuts a stream of 16 kHz audio into phrases for the English/Russian recognizer: speech is louder than a tracked
 * noise floor by 12 dB; a phrase ends after 0.6 s of quiet, or 0.3 s once it is 3 s long, 0.1 s once 6 s, and at 9 s.
 * Long enough that the recognizer hears a whole sentence (short pieces of Russian came out as English), short
 * enough that a menu in four languages comes in pieces (a whole one lost its Russian).
 */
class Segmenter(private val rate: Int = 16000) {
    class Piece(val start: Double, val end: Double, val samples: FloatArray)

    private val frame = rate / 50
    private var floor = -60.0
    private var frames = 0L
    private val pending = FloatArray(frame)
    private var filled = 0
    private var open: Pair<Double, Double>? = null
    private var quiet = 0
    /** The samples of the open phrase, with PAD s before it. */
    private val buffer = ArrayList<FloatArray>()
    private val before = ArrayDeque<FloatArray>()
    /** Audio time of buffer[0]. */
    private var bufferStart = 0.0

    /** Start of the phrase being heard now, or null. */
    val openSince: Double? get() = open?.first

    /** Adds samples; returns the phrases that ended in them. */
    fun feed(samples: FloatArray, n: Int = samples.size): List<Piece> {
        val out = mutableListOf<Piece>()
        var i = 0
        while (i < n) {
            val take = minOf(frame - filled, n - i)
            System.arraycopy(samples, i, pending, filled, take)
            filled += take
            i += take
            if (filled == frame) {
                filled = 0
                frameDone(pending.copyOf())?.let { out += it }
            }
        }
        return out
    }

    private fun frameDone(f: FloatArray): Piece? {
        var energy = 0.0
        for (v in f) energy += v * v
        val db = 10 * Math.log10(energy / f.size + 1e-10)
        if (db < floor) floor = db else floor += .02
        floor = maxOf(floor, -90.0)
        val speech = db > maxOf(floor + 12, -62.0)
        val t = frames * 0.02
        frames++
        val o = open
        if (o == null) {
            before.addLast(f)
            while (before.size > PAD_FRAMES) before.removeFirst()
            if (speech) {
                open = t to t + .02
                quiet = 0
                buffer.clear()
                buffer.addAll(before)   // the PAD s before it and this frame
                bufferStart = t - (buffer.size - 1) * .02
                before.clear()
            }
            return null
        }
        buffer += f
        if (speech) {
            open = o.first to t + .02
            quiet = 0
        } else quiet++
        val (a, b) = open!!
        val length = b - a
        val q = quiet * .02
        if (q >= .6 || length >= 3.0 && q >= .3 || length >= 6.0 && q >= .1 || length >= 9.0) {
            open = null
            // the phrase with PAD s on both sides: the quiet frames after it are in the buffer already
            val keep = buffer.size - maxOf(0, quiet - PAD_FRAMES)
            val all = FloatArray(keep * frame)
            for (k in 0 until keep) System.arraycopy(buffer[k], 0, all, k * frame, frame)
            val tail = buffer.subList(keep, buffer.size).toList()
            buffer.clear()
            before.clear()
            for (x in tail.takeLast(PAD_FRAMES)) before.addLast(x)
            if (length < .3) return null
            return Piece(bufferStart, bufferStart + keep * .02, all)
        }
        return null
    }

    companion object {
        const val PAD_FRAMES = 8   // 0.16 s
    }
}
