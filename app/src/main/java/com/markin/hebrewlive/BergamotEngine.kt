package com.markin.hebrewlive

import com.markin.hebrewlive.live.LiveSettings
import com.markin.hebrewlive.live.TranslatorText
import java.io.File

/** One translation: words written and the time it took. */
data class MtStats(val tokens: Int = 0, val genMs: Double = 0.0, val stop: String = "")

/**
 * The translator (0.20.0, Igor 06.12: «полностью переходим на переводчик от файрфокс»): Firefox's bergamot-translator
 * with Mozilla's «tiny» Marian models. Every language goes through English, as in Firefox (Mozilla trains only pairs with
 * English): Hebrew to Russian is he→en then en→ru. `dirs`: the folder of each direction's model («heen» → its
 * model.bin, lex.bin, vocab.spm), on the phone the downloaded language sets ([ModelStore]). A direction whose set is
 * missing gives null. Hebrew to English has two models (0.32.0, Igor 10.12: «Черновик мини модель. Чистовик модель
 * побольше»): Mozilla's tiny one writes the drafts, OPUS-MT big («heen-big») the final text; without the big one
 * the final text comes from the tiny one too.
 *
 * It is not a language model: no prompt, no forced prefix, no attention, no context of earlier sentences. The live
 * screen asks it through [chunk]: each call translates only the words of the open sentence no earlier call translated,
 * so the screen still only adds words; the final pass translates the whole sentence once more.
 * Not thread safe: one caller at a time (the live engine's call lock).
 */
class BergamotEngine(dirs: Map<String, File>, engine: Map<String, Map<String, String>> = emptyMap()) : AutoCloseable {
    /** The language sets downloaded now, each direction with its set's engine settings. */
    constructor(store: ModelStore) : this(store.dirs(), store.ready().flatMap { p -> p.pairs.map { it to p.engine } }.toMap())

    val modelName: String = "bergamot"
    var lastStats: MtStats = MtStats()
        private set

    /** Loaded models by direction («heen», «enru»…). */
    private val models = HashMap<String, Long>()

    init {
        try {
            for ((pair, dir) in dirs) models[pair] = NativeBergamot.load(config(dir, engine[pair].orEmpty()))
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    val pairs: Set<String> get() = models.keys

    /** The big Hebrew to English model is loaded: the final text can differ from the draft. */
    val hasBig: Boolean get() = LangPacks.HE_BIG_PAIR in models

    /** The last translation lost a mark of [com.markin.hebrewlive.live.Terms]: done again without them (for the journal). */
    @Volatile var lastTermsLost: Boolean = false
        private set

    /** `from` → `to` is possible with the sets loaded. */
    fun can(from: String, to: String): Boolean = from == to || route(from, to, false) != null

    /** The one or two models of `from` → `to` (through English), or null where a set is missing; `big`: the final text. */
    private fun route(from: String, to: String, big: Boolean): Pair<Long, Long>? {
        if (from == "en") return models["en$to"]?.let { it to 0L }
        if (to == "en") return model("${from}en", big)?.let { it to 0L }
        val a = model("${from}en", big) ?: return null
        val b = models["en$to"] ?: return null
        return a to b
    }

    /** A direction's model; Hebrew to English is the big one for the final text when it is here, else Mozilla's tiny one. */
    private fun model(pair: String, big: Boolean): Long? {
        if (pair == "heen" && big) models[LangPacks.HE_BIG_PAIR]?.let { return it }
        return models[pair]
    }

    /** Cores as [LiveSettings.mtThreads] says, given to the engine when they change (08.12). */
    private var threadsSet = 0
    private fun threads() {
        val n = LiveSettings.mtThreads
        if (n != threadsSet) { NativeBergamot.setThreads(n); threadsSet = n }
    }

    /** The Hebrew to English model a call uses: "big" for the final text when it is loaded, else "tiny" (for the journal). */
    fun heModel(final: Boolean): String = if (final && hasBig) "big" else "tiny"

    /** `text` from `from` to `to` ("he", "en", "ru"); `final`: the final text, by the big model where there is one. Null where there is no model for that way. */
    fun translateText(text: String, from: String, to: String, final: Boolean = false): String? {
        if (from == to) return text
        val (a, b) = route(from, to, final) ?: return null
        if (text.isBlank()) return ""
        threads()
        val t0 = System.nanoTime()
        // numbers and menus said in words, as the small models understand them (TranslatorText)
        val source = if (from == "he") TranslatorText.hebrew(text, big = final && hasBig) else text
        // the dictionary of terms (0.25.1): marks the translator keeps, the Russian after it
        val (marked, terms) = if (from == "he" && to == "ru") com.markin.hebrewlive.live.Terms.mark(source) else source to emptyList()
        lastTermsLost = false
        fun run(a: Long, b: Long): String {
            val raw = NativeBergamot.translate(a, b, marked).trim()
            return if (terms.isEmpty()) raw else com.markin.hebrewlive.live.Terms.unmark(raw, terms)
                ?: NativeBergamot.translate(a, b, source).trim().also { lastTermsLost = true }
        }
        var out = run(a, b)
        if (to == "ru") out = TranslatorText.russian(out)
        val ms = (System.nanoTime() - t0) / 1e6
        lastStats = MtStats(out.split(' ').count { it.isNotEmpty() }, ms, "eos")
        return out
    }

    /** The open sentence as far as the earlier calls translated it. */
    private var covered = 0
    private var produced = ""

    /**
     * One call of the live screen ([com.markin.hebrewlive.live.ClauseMt]): `text` the open sentence, `forced` its
     * translation shown so far, `upto` how many of its words this call may cover (null: all), `final`: the final text,
     * by the big Hebrew model where it is loaded. Returns the new words only, or null where there is no model for that way.
     */
    fun chunk(text: String, forced: String, close: Boolean, upto: Int?, from: String, to: String, final: Boolean = false): String? {
        val words = text.split(' ').filter { it.isNotEmpty() }
        val n = if (close) words.size else (upto ?: words.size).coerceIn(0, words.size)
        if (forced.isEmpty()) { covered = 0; produced = "" }
        else if (forced.trim() != produced.trim()) {
            // a translation this engine did not write (dictated digits): the rest after its words
            val all = translateText(words.take(n).joinToString(" "), from, to, final) ?: return null
            val drop = forced.split(' ').count { it.isNotEmpty() }
            val rest = keepOpen(all.split(' ').filter { it.isNotEmpty() }.drop(drop).joinToString(" "), close, words, n)
            covered = n
            produced = "$forced $rest".trim()
            return rest
        }
        if (n <= covered) return ""
        val piece = words.subList(covered, n).joinToString(" ")
        var out = translateText(piece, from, to, final) ?: return null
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


    fun info(final: Boolean = false): Map<String, Any?> = mapOf("engine" to "bergamot", "pairs" to models.keys.sorted().joinToString(","),
        "he_model" to heModel(final), "mt_threads" to LiveSettings.mtThreads)

    override fun close() {
        for (m in models.values) NativeBergamot.free(m)
        models.clear()
    }

    companion object {
        /**
         * As Firefox runs these models (toolkit/components/translations, bergamot-translator's tiny settings), but
         * max-length-factor 3: with 2 a one-word source is cut, «שלום» → «Hello» → «Здравству» (Pixel 06.12 10:50;
         * bergamot 0.4.5: 3 and 5 give «Здравствуйте»).
         */
        fun config(dir: File, engine: Map<String, String> = emptyMap()): String {
            val d = dir.absolutePath
            // OPUS-MT big (08.12): a source and a target vocab, and no shortlist
            val vocabs = if (File(dir, "srcvocab.spm").isFile) "[$d/srcvocab.spm, $d/trgvocab.spm]" else "[$d/vocab.spm, $d/vocab.spm]"
            val settings = LinkedHashMap(SETTINGS).apply { putAll(engine) }
            return (listOf("models: [$d/model.bin]", "vocabs: $vocabs") +
                (if (File(dir, "lex.bin").isFile) listOf("shortlist: [$d/lex.bin, false]") else emptyList()) +
                settings.map { (k, v) -> "$k: $v" }).joinToString("\n")
        }

        private val SETTINGS = linkedMapOf(
            "beam-size" to "1", "normalize" to "1.0", "word-penalty" to "0", "max-length-break" to "128",
            "mini-batch-words" to "1024", "workspace" to "128", "max-length-factor" to "3.0", "skip-cost" to "true",
            "cpu-threads" to "0", "quiet" to "true", "quiet-translation" to "true", "gemm-precision" to "int8shiftAlphaAll",
            "alignment" to "soft",
        )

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
