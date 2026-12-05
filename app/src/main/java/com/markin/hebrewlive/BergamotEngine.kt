package com.markin.hebrewlive

import android.content.Context
import java.io.File

/**
 * The translator of Firefox (bergamot-translator, Mozilla's «tiny» Marian models, trial build 05.12.2026): Hebrew to
 * Russian through English, as Firefox does (there is no Hebrew–Russian model): he→en 1.0 and en→ru 2.1 (the Android
 * one). The models are in the APK (assets/bergamot, from scripts/fetch-bergamot.sh) and are copied to the app's folder
 * once, because the engine reads files.
 *
 * It is not a language model: no prompt, no forced prefix, no attention. The live screen asks it through [chunk]: each
 * call translates only the Hebrew words of the open sentence that no earlier call translated, so the screen still only
 * adds words. Not thread safe: one caller at a time (the live engine's call lock).
 */
class BergamotEngine(context: Context) : MtEngine {
    override val modelName: String = "bergamot he→en→ru"
    override val modelId: String = Catalog.BERGAMOT
    override var threads: Int = 1
    override var attention: Boolean = false
        set(_) {}
    override var lastStats: MtStats = MtStats(0, 0.0, 0, 0.0, 0.0)
        private set
    override val lastBudget: Int = 0

    private val dir = File(context.filesDir, "bergamot")
    private val heen: Long
    private val enru: Long

    init {
        copyAssets(context)
        heen = NativeBergamot.load(config("heen"))
        enru = try { NativeBergamot.load(config("enru")) } catch (e: Throwable) { NativeBergamot.free(heen); throw e }
    }

    /** The open sentence as far as the earlier calls translated it. */
    private var covered = 0
    private var produced = ""

    /** `text` from `from` to `to` ("he", "en", "ru"); null where there is no model for that way. */
    fun translateText(text: String, from: String, to: String): String? {
        val (a, b) = when (from to to) {
            "he" to "ru" -> heen to enru
            "he" to "en" -> heen to 0L
            "en" to "ru" -> enru to 0L
            else -> return null
        }
        if (text.isBlank()) return ""
        val t0 = System.nanoTime()
        val out = NativeBergamot.translate(a, b, text).trim()
        val ms = (System.nanoTime() - t0) / 1e6
        lastStats = MtStats(0, 0.0, out.split(' ').count { it.isNotEmpty() }, ms, ms, "eos")
        return out
    }

    /**
     * One call of the live screen ([com.markin.hebrewlive.live.ClauseMt]): `text` the open sentence's Hebrew,
     * `forced` its translation shown so far, `upto` how many of its words this call may cover (null: all). Returns
     * the new words only, or null where there is no model for that way.
     */
    fun chunk(text: String, forced: String, close: Boolean, upto: Int?, from: String, to: String): String? {
        if (from != "he" || to != "ru") {
            if (forced.isNotEmpty()) return ""
            return translateText(text, from, to)
        }
        val words = text.split(' ').filter { it.isNotEmpty() }
        val n = if (close) words.size else (upto ?: words.size).coerceIn(0, words.size)
        if (forced.isEmpty()) { covered = 0; produced = "" }
        else if (forced.trim() != produced.trim()) {
            // a translation this engine did not write (another translator, dictated digits): the rest after its words
            val all = translateText(words.take(n).joinToString(" "), "he", "ru") ?: return null
            val drop = forced.split(' ').count { it.isNotEmpty() }
            val rest = keepOpen(all.split(' ').filter { it.isNotEmpty() }.drop(drop).joinToString(" "), close, words, n)
            covered = n
            produced = "$forced $rest".trim()
            return rest
        }
        if (n <= covered) return ""
        val piece = words.subList(covered, n).joinToString(" ")
        var out = translateText(piece, "he", "ru") ?: return null
        if (covered > 0) out = lowerFirst(out)
        out = keepOpen(out, close, words, n)
        covered = n
        produced = "$forced $out".trim()
        return out
    }

    /** Within a sentence the model's own full stop of a piece is not the speaker's: dropped unless the Hebrew has one there. */
    private fun keepOpen(out: String, close: Boolean, words: List<String>, n: Int): String {
        if (close || n == 0) return out
        val heEnds = words[n - 1].lastOrNull()?.let { it in ".?!" } == true
        return if (!heEnds && out.endsWith(".")) out.dropLast(1) else out
    }

    /** A piece after the start of a sentence: «Если» → «если», but not a name («Маккаби»: two capitals or a known one). */
    private fun lowerFirst(s: String): String {
        if (s.length < 2 || !s[0].isUpperCase() || !s[1].isLowerCase()) return s
        val first = s.substringBefore(' ')
        return if (first.trimEnd(',', '.') in COMMON_STARTS) s[0].lowercaseChar() + s.substring(1) else s
    }

    override fun translate(text: String, pairs: List<Pair<String, String>>, onText: (String) -> Boolean): String {
        val out = translateText(text, "he", "ru") ?: ""
        onText(out)
        return out
    }

    /** For a whole-prompt caller (the speed test): the source between «X: » and «\nY:», translated whole. */
    override fun generateRaw(prompt: String, maxTokens: Int, bounds: IntArray?, upto: Int, onText: (String, Boolean) -> Boolean): String {
        val m = PROMPT.find(prompt)
        val out = if (m == null) "" else
            translateText(m.groupValues[3].trim(), CODES[m.groupValues[1]] ?: "", CODES[m.groupValues[2]] ?: "") ?: ""
        if (out.isEmpty()) lastStats = lastStats.copy(stop = "error")
        else onText(out, false)
        return out
    }

    override fun forget() { covered = 0; produced = "" }

    override fun info(): Map<String, Any?> = mapOf("engine" to "bergamot", "models" to "he-en 1.0 tiny, en-ru 2.1")

    override fun close() {
        NativeBergamot.free(heen)
        NativeBergamot.free(enru)
    }

    private fun config(pair: String): String {
        val d = File(dir, pair).absolutePath
        // As Firefox runs these models (toolkit/components/translations, bergamot-translator's tiny settings).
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
            max-length-factor: 2.0
            skip-cost: true
            cpu-threads: 0
            quiet: true
            quiet-translation: true
            gemm-precision: int8shiftAlphaAll
            alignment: soft
        """.trimIndent()
    }

    private fun copyAssets(context: Context) {
        for (pair in listOf("heen", "enru")) for (name in listOf("model.bin", "lex.bin", "vocab.spm")) {
            val asset = "bergamot/$pair/$name"
            val out = File(dir, "$pair/$name")
            val size = context.assets.openFd(asset).use { it.length }
            if (out.isFile && out.length() == size) continue
            out.parentFile!!.mkdirs()
            val tmp = File(out.path + ".part")
            context.assets.open(asset).use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
            if (!tmp.renameTo(out)) error("cannot write $out")
        }
    }

    companion object {
        private val PROMPT = Regex("Translate this from (\\w+) to (\\w+):\\n\\1: (.*)\\n\\2:", RegexOption.DOT_MATCHES_ALL)
        private val CODES = mapOf("Hebrew" to "he", "Russian" to "ru", "English" to "en")
        /** Words a piece of a sentence often starts with, lowercased when they continue it. */
        private val COMMON_STARTS = setOf(
            "Если", "И", "А", "Но", "Что", "Потому", "Когда", "Чтобы", "Или", "Так", "Это", "Как", "Где", "Который",
            "Которая", "Которые", "Которое", "Я", "Мы", "Вы", "Ты", "Он", "Она", "Они", "Там", "Тогда", "Поэтому",
            "Даже", "Только", "Еще", "Ещё", "Уже", "Для", "В", "На", "С", "По", "От", "До", "Из", "К", "У", "О", "За",
            "Не", "Нет", "Да", "Все", "Всё", "Так", "Потом", "После", "Перед", "Между", "Через", "Без", "При",
        ).minus("Я")
    }
}
