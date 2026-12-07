package com.markin.hebrewlive

import com.markin.hebrewlive.live.MyText
import com.markin.hebrewlive.live.TranslatorText
import java.io.File

/** One translation: words written and the time it took. */
data class MtStats(val tokens: Int = 0, val genMs: Double = 0.0, val stop: String = "")

/**
 * The translator (0.20.0, Igor 06.12: «полностью переходим на переводчик от файрфокс»): Firefox's bergamot-translator
 * with Mozilla's «tiny» Marian models. Every language goes through English, as in Firefox (Mozilla trains only pairs with
 * English): Hebrew to Russian is he→en then en→ru. `dirs`: the folder of each direction's model («heen» → its
 * model.bin, lex.bin, vocab.spm), on the phone the downloaded language sets ([ModelStore]). A direction whose set is
 * missing gives null.
 *
 * It is not a language model: no prompt, no forced prefix, no attention, no context of earlier sentences. The live
 * screen asks it through [chunk]: each call translates only the words of the open sentence no earlier call translated,
 * so the screen still only adds words; the final pass translates the whole sentence once more.
 * Not thread safe: one caller at a time (the live engine's call lock).
 */
class BergamotEngine(dirs: Map<String, File>) : AutoCloseable {
    /** The language sets downloaded now. */
    constructor(store: ModelStore) : this(store.dirs())

    val modelName: String = "bergamot"
    var lastStats: MtStats = MtStats()
        private set

    /** Loaded models by direction («heen», «enru»…). */
    private val models = HashMap<String, Long>()

    init {
        try {
            for ((pair, dir) in dirs) models[pair] = NativeBergamot.load(config(dir))
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    val pairs: Set<String> get() = models.keys - ENRU_SPARE

    /** The last translation lost a mark of [com.markin.hebrewlive.live.Terms]: done again without them (for the journal). */
    @Volatile var lastTermsLost: Boolean = false
        private set
    /** The last [addressed] lost a mark of a name: done again without them. */
    @Volatile var lastNamesLost: Boolean = false
        private set

    /** The last translation into Russian came from en→ru 2.1, since 3.0 lost a digit (for the journal). */
    @Volatile var lastSpare: Boolean = false
        private set

    /** `from` → `to` is possible with the sets loaded. */
    fun can(from: String, to: String): Boolean = from == to || route(from, to) != null

    /** The one or two models of `from` → `to` (through English), or null where a set is missing. */
    private fun route(from: String, to: String): Pair<Long, Long>? {
        if (from == "en") return models["en$to"]?.let { it to 0L }
        if (to == "en") return models["${from}en"]?.let { it to 0L }
        val a = models["${from}en"] ?: return null
        val b = models["en$to"] ?: return null
        return a to b
    }

    /** `text` from `from` to `to` ("he", "en", "ru"); null where there is no model for that way. */
    fun translateText(text: String, from: String, to: String): String? {
        if (from == to) return text
        val (a, b) = route(from, to) ?: return null
        if (text.isBlank()) return ""
        val t0 = System.nanoTime()
        // numbers and menus said in words, as the small models understand them (TranslatorText)
        val source = if (from == "he") TranslatorText.hebrew(text) else text
        // the dictionary of terms (0.25.1): marks the translator keeps, the Russian after it
        val (marked, terms) = if (from == "he" && to == "ru") com.markin.hebrewlive.live.Terms.mark(source) else source to emptyList()
        lastTermsLost = false
        fun run(a: Long, b: Long): String {
            val raw = NativeBergamot.translate(a, b, marked).trim()
            return if (terms.isEmpty()) raw else com.markin.hebrewlive.live.Terms.unmark(raw, terms)
                ?: NativeBergamot.translate(a, b, source).trim().also { lastTermsLost = true }
        }
        var out = run(a, b)
        lastSpare = false
        // П21 (Igor's yes 07.12): 3.0 dropped the last of «…5, 6» (mt_ab 07.12); with fewer digits than the source,
        // the phrase again through 2.1, taken when it keeps more of them
        val spare = models[ENRU_SPARE]
        if (to == "ru" && spare != null && digits(out) < digits(source)) {
            val again = if (from == "en") run(spare, 0L) else models["${from}en"]?.let { run(it, spare) }
            if (spareBetter(source, out, again)) { out = again!!; lastSpare = true }
        }
        if (to == "ru") out = TranslatorText.russian(out)
        val ms = (System.nanoTime() - t0) / 1e6
        lastStats = MtStats(out.split(' ').count { it.isNotEmpty() }, ms, "eos")
        return out
    }

    /**
     * My own phrase in `from`, said to one person of `gender` ("f"; else a man) in Hebrew (0.22, [MyText]): through
     * English with «Madam,» or «Sir,» in front, cut off after; without it when its Hebrew is not found. Null where a
     * set is missing.
     */
    fun addressed(text: String, from: String, gender: String?): String? {
        lastAddressed = null
        lastNamesLost = false
        // names as marks (П22): a lost mark, the phrase once more without them
        val (marked, names) = if (from == "ru") MyText.markNames(text) else text to emptyList()
        if (names.isNotEmpty()) addressedOnce(marked, from, gender)?.let { he -> MyText.unmarkNames(he, names)?.let { return MyText.spelling(it) } }
        if (names.isNotEmpty()) lastNamesLost = true
        return addressedOnce(text, from, gender)?.let { if (from == "ru") MyText.spelling(it) else it }
    }

    private fun addressedOnce(text: String, from: String, gender: String?): String? {
        val en = translateText(text, from, "en") ?: return null
        val b = models["enhe"] ?: return null
        val t0 = System.nanoTime()
        val labelled = NativeBergamot.translate(b, 0L, MyText.label(gender) + en).trim()
        val cut = MyText.cutLabel(labelled)
        lastAddressed = Addressed(en, labelled, cut != null, (System.nanoTime() - t0) / 1_000_000)
        val he = cut ?: translateText(en, "en", "he") ?: return null
        // I am a man whoever I speak to (П23)
        return MyText.masculineMe(if (gender == "f") MyText.feminine(he) else he)
    }

    /** The last [addressed] call, for the journal. */
    data class Addressed(val english: String, val labelled: String, val cut: Boolean, val ms: Long)
    @Volatile var lastAddressed: Addressed? = null
        private set

    /** The open sentence as far as the earlier calls translated it. */
    private var covered = 0
    private var produced = ""

    /**
     * One call of the live screen ([com.markin.hebrewlive.live.ClauseMt]): `text` the open sentence, `forced` its
     * translation shown so far, `upto` how many of its words this call may cover (null: all). Returns the new words
     * only, or null where there is no model for that way.
     */
    fun chunk(text: String, forced: String, close: Boolean, upto: Int?, from: String, to: String): String? {
        val words = text.split(' ').filter { it.isNotEmpty() }
        val n = if (close) words.size else (upto ?: words.size).coerceIn(0, words.size)
        if (forced.isEmpty()) { covered = 0; produced = "" }
        else if (forced.trim() != produced.trim()) {
            // a translation this engine did not write (dictated digits): the rest after its words
            val all = translateText(words.take(n).joinToString(" "), from, to) ?: return null
            val drop = forced.split(' ').count { it.isNotEmpty() }
            val rest = keepOpen(all.split(' ').filter { it.isNotEmpty() }.drop(drop).joinToString(" "), close, words, n)
            covered = n
            produced = "$forced $rest".trim()
            return rest
        }
        if (n <= covered) return ""
        val piece = words.subList(covered, n).joinToString(" ")
        var out = translateText(piece, from, to) ?: return null
        if (covered > 0) out = lowerFirst(out)
        out = keepOpen(out, close, words, n)
        covered = n
        produced = "$forced $out".trim()
        return out
    }

    /** Within a sentence the model's own full stop of a piece is not the speaker's: dropped unless the source has one there. */
    private fun keepOpen(out: String, close: Boolean, words: List<String>, n: Int): String {
        if (close || n == 0) return out
        val ends = words[n - 1].lastOrNull()?.let { it in ".?!" } == true
        return if (!ends && out.endsWith(".")) out.dropLast(1) else out
    }

    /** A piece after the start of a sentence: «Если» → «если», but not a name («Маккаби»: not a common start). */
    private fun lowerFirst(s: String): String {
        if (s.length < 2 || !s[0].isUpperCase() || !s[1].isLowerCase()) return s
        val first = s.substringBefore(' ')
        return if (first.trimEnd(',', '.') in COMMON_STARTS) s[0].lowercaseChar() + s.substring(1) else s
    }

    /** Forgets the open sentence: the next call starts as after a load. */
    fun forget() { covered = 0; produced = "" }

    fun info(): Map<String, Any?> = mapOf("engine" to "bergamot", "pairs" to models.keys.sorted().joinToString(","))

    override fun close() {
        for (m in models.values) NativeBergamot.free(m)
        models.clear()
    }

    companion object {
        /** The key of en→ru 2.1 when 3.0 is loaded: only the second try of [translateText], not a direction. */
        const val ENRU_SPARE = "enru_spare"

        /** How many digits a text has (a term's mark is replaced before this is counted). */
        fun digits(text: String): Int = text.count { it in '0'..'9' }

        /** 3.0's `first` lost digits of `source` and 2.1's `again` keeps more of them. */
        fun spareBetter(source: String, first: String, again: String?): Boolean =
            again != null && digits(first) < digits(source) && digits(again) > digits(first)

        /**
         * As Firefox runs these models (toolkit/components/translations, bergamot-translator's tiny settings), but
         * max-length-factor 3: with 2 a one-word source is cut, «שלום» → «Hello» → «Здравству» (Pixel 06.12 10:50;
         * bergamot 0.4.5: 3 and 5 give «Здравствуйте»).
         */
        fun config(dir: File): String {
            val d = dir.absolutePath
            return """
                models: [$d/model.bin]
                vocabs: [$d/vocab.spm, $d/vocab.spm]
                shortlist: [$d/lex.bin, false]
                beam-size: 1
                normalize: 1.0
                word-penalty: 0
                max-length-break: 128
                mini-batch-words: 1024
                workspace: 128
                max-length-factor: 3.0
                skip-cost: true
                cpu-threads: 0
                quiet: true
                quiet-translation: true
                gemm-precision: int8shiftAlphaAll
                alignment: soft
            """.trimIndent()
        }

        /** Mostly Cyrillic letters, no Hebrew: the check phrase of a load came back as Russian. */
        fun looksRussian(text: String): Boolean {
            val letters = text.filter { it.isLetter() }
            if (letters.isEmpty() || text.any { it in '֐'..'׿' }) return false
            return letters.count { it in 'Ѐ'..'ӿ' } >= letters.length * 0.6
        }

        /** Words a piece of a sentence often starts with, lowercased when they continue it. */
        private val COMMON_STARTS = setOf(
            "Если", "И", "А", "Но", "Что", "Потому", "Когда", "Чтобы", "Или", "Так", "Это", "Как", "Где", "Который",
            "Которая", "Которые", "Которое", "Мы", "Вы", "Ты", "Он", "Она", "Они", "Там", "Тогда", "Поэтому",
            "Даже", "Только", "Еще", "Ещё", "Уже", "Для", "В", "На", "С", "По", "От", "До", "Из", "К", "У", "О", "За",
            "Не", "Нет", "Да", "Все", "Всё", "Потом", "После", "Перед", "Между", "Через", "Без", "При",
        )
    }
}
