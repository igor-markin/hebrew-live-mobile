package com.markin.hebrewlive

import java.io.File

data class MtStats(
    val promptTokens: Int,
    val promptMs: Double,
    val tokens: Int,
    val genMs: Double,
    val firstTokenMs: Double,
    val stop: String = "",
    /** Prompt tokens already in the context from the previous call, not read again. */
    val reusedTokens: Int = 0,
    /** AlignAtt of the last check: the aligned Hebrew token, the attention past the frontier, the Hebrew tokens
     * the call may cover and all of them in the prompt, checks made. */
    val aligned: Int = 0,
    val mass: Double = 0.0,
    val accessible: Int = 0,
    val hebrewTokens: Int = 0,
    val checks: Int = 0,
    /** Guessing: forward passes of the generation, tokens guessed, guessed tokens taken (a token taken costs no pass). */
    val passes: Int = 0,
    val guessed: Int = 0,
    val taken: Int = 0,
) {
    /** The model ended the translation itself, so it covers the whole source. */
    val complete: Boolean get() = stop == "eos" || stop == "newline"
    val tokensPerSecond: Double get() = if (genMs > 0) tokens * 1000.0 / genMs else 0.0
    val totalMs: Double get() = promptMs + genMs
}

/**
 * A translation model as the live screen and the bench use it: one raw greedy call at a time
 * (live/ClauseMt), plus the old whole-phrase call for warm-up and the bench.
 */
interface MtEngine : AutoCloseable {
    val modelName: String
    /** The catalog id of the model ([Catalog]), or the file name for a file outside it. */
    val modelId: String get() = Catalog.byFile(modelName)?.id ?: modelName
    /** CPU threads, where the engine has them (0: not a CPU engine). */
    var threads: Int
    /** AlignAtt: false where the engine cannot report its attention; setting it then keeps false. */
    var attention: Boolean
    val lastStats: MtStats
    val lastBudget: Int
    fun translate(text: String, pairs: List<Pair<String, String>> = emptyList(), onText: (String) -> Boolean = { true }): String
    fun generateRaw(prompt: String, maxTokens: Int, bounds: IntArray?, upto: Int, onText: (String, Boolean) -> Boolean): String
    /** The language the next translations are in ("ru", "he", "en"; "" for any): the engine may narrow its output to it. */
    fun target(lang: String) {}
    /** A draft of the next call (its prompt and another model's translation) to guess from; engines without guessing ignore it. */
    fun hint(text: String) {}
    /** Forgets earlier calls: the next call starts as after a load. */
    fun forget() {}
    /** Extra fields for the journal's `mt` line. */
    fun info(): Map<String, Any?> = emptyMap()
}

/**
 * MiLMMT through llama.cpp. Same prompt contract as the desktop app
 * (src/hebrew_live/translation.py): raw text, no chat template, greedy, stop on <eos>/<end_of_turn>.
 * Not thread safe: one caller at a time (TranslationWorker).
 */
class Translator(model: File, threads: Int) : MtEngine {
    override val modelName: String = model.name
    private val handle: Long = NativeTranslator.load(model.absolutePath, threads, 2048)

    init {
        require(handle != 0L) { "Не удалось загрузить модель перевода" }
        OPEN[handle] = model.name
    }

    override var threads: Int = threads
        set(value) {
            field = value
            NativeTranslator.setThreads(handle, value)
        }

    override var lastStats: MtStats = MtStats(0, 0.0, 0, 0.0, 0.0)
        private set
    /** The exact prompt and token budget of the last call, for the journal. */
    var lastPrompt: String = ""
        private set
    override var lastBudget: Int = 0
        private set

    /** AlignAtt: the stop by the model's attention, as on the desktop. Switching builds a new context. */
    override var attention: Boolean = false
        set(value) {
            if (value != field) field = NativeTranslator.setAttention(handle, value)
        }

    fun cancel() = NativeTranslator.cancel(handle)

    /** Tokens guessed from the earlier calls per pass; 0: one token per pass. */
    var guess: Int = GUESS
        set(value) {
            if (value != field) NativeTranslator.setGuess(handle, value)
            field = value
        }

    /** Output rows of the shortlist in use; 0: the whole vocabulary. */
    var outputRows: Int = 0
        private set

    override fun target(lang: String) {
        outputRows = NativeTranslator.setTarget(handle, lang)
    }

    /** The shortlist [translate] uses for its Russian ("ru", "ru+en"; "" for none), as the caller's switches say. */
    var russianTarget: String = "ru"

    override fun hint(text: String) = NativeTranslator.hint(handle, text)

    override fun forget() = NativeTranslator.forget(handle)

    private fun stats(): MtStats {
        val s = NativeTranslator.lastStats(handle)
        return MtStats(s[0].toInt(), s[1], s[2].toInt(), s[3], s[4], STOPS.getOrElse(s[5].toInt()) { "?" }, s[6].toInt(),
            s[7].toInt(), s[8], s[9].toInt(), s[10].toInt(), s[11].toInt(), s[12].toInt(), s[13].toInt(), s[14].toInt())
    }

    /**
     * `pairs`: (Hebrew, Russian) of the sentences right before `text`; they open both sides of the
     * prompt so the model continues its own translation, as the desktop does.
     */
    override fun translate(text: String, pairs: List<Pair<String, String>>, onText: (String) -> Boolean): String {
        val prompt = plainPrompt(text, pairs)
        target(russianTarget)   // this prompt is always Hebrew to Russian; a shortlist left from Hebrew output would garble it
        // Desktop budget: 4 x source tokens + 32, between 96 and 512 (source tokens ~ chars / 3).
        val budget = (4 * (text.length / 3 + 1) + 32).coerceIn(96, 512)
        lastPrompt = prompt
        lastBudget = budget
        val raw = NativeTranslator.generate(handle, prompt, budget, ADD_BOS, null, -1) { text, _ -> onText(clean(text)) }
        lastStats = stats()
        return clean(raw)
    }

    /** One raw call for the append-only screen (live/ClauseMt): the prompt as given, the text as generated. */
    override fun generateRaw(prompt: String, maxTokens: Int, bounds: IntArray?, upto: Int, onText: (String, Boolean) -> Boolean): String {
        lastPrompt = prompt
        lastBudget = maxTokens
        val raw = NativeTranslator.generate(handle, prompt, maxTokens, ADD_BOS, bounds, upto) { text, frontier -> onText(text, frontier) }
        lastStats = stats()
        return raw
    }

    override fun close() {
        if (OPEN.remove(handle) != null) NativeTranslator.free(handle)
    }

    override fun info(): Map<String, Any?> = mapOf("threads" to threads, "output_rows" to outputRows, "guess" to guess)

    companion object {
        /** Every model in memory now, whoever loaded it (live, second translation, benches): handle to file (0.19.2.2). */
        val OPEN: MutableMap<Long, String> = java.util.concurrent.ConcurrentHashMap()

        /** MiLMMT's prompt; earlier (Hebrew, Russian) pairs open both sides, so the model continues its own translation. */
        fun plainPrompt(text: String, pairs: List<Pair<String, String>>): String =
            if (pairs.isEmpty()) "Translate this from Hebrew to Russian:\nHebrew: $text\nRussian:"
            else "Translate this from Hebrew to Russian:\nHebrew: ${pairs.joinToString(" ") { it.first }} $text\nRussian: " +
                pairs.joinToString(" ") { it.second }

        /** No BOS, as the desktop MLX path (add_special_tokens=False); the host check gave the same text either way. */
        const val ADD_BOS = false

        /** Tokens guessed per pass, as translator_jni.cpp starts with. */
        const val GUESS = 8

        /** After a context sentence the model sometimes starts with the punctuation that joins them (", до свидания"). */
        fun clean(text: String): String = text.trim().trimStart(',', ';', ':', '.', '—', '-', ' ')
        /**
         * Whether a translation reads as Russian: most of its letters Cyrillic. The GPU of the Pixel 10 gave
         * «Ин什么是फ्रा设施…» for Gemma on LiteRT (27.11); a load that gives such text keeps the old translator.
         */
        fun looksRussian(text: String): Boolean {
            val letters = text.filter { it.isLetter() }
            val cyrillic = letters.count { it in 'а'..'я' || it in 'А'..'Я' || it == 'ё' || it == 'Ё' }
            return letters.length >= 5 && cyrillic * 10 >= letters.length * 7
        }

        /** Why generation ended, by the native STOP_* code. */
        val STOPS = listOf("eos", "newline", "budget", "cancel", "superseded", "error")
    }
}
