package com.markin.hebrewlive.live

/**
 * The control panel: the switches of the live screen. Every one is read when it is used, so a change takes
 * effect during a call, without stopping the recording; each change goes to the journal ("settings").
 */
object LiveSettings {
    /** Stop by the model's attention (AlignAtt, as on the desktop); off: by a count of words. */
    @Volatile var alignAtt = true
    /**
     * Seconds the first untranslated word may wait before a call covers it. Desktop 4.5; on the phone's CPU the
     * translator is busy most of a call, so a shorter wait (replay of call 3, 27.11: lag median 7.8 s at 4.5 and
     * 2 sentences, 5.7 s at 3 and 1).
     */
    @Volatile var deadline = 3.0
    /** Previous sentences given to the translator as context: each one is read again with every call. */
    @Volatile var context = 1
    /**
     * The context as pairs, one line each (0.19.2, Igor 30.11 «делай кеш»): «Hebrew: … / Russian: …» per earlier
     * sentence and the open one last, so the start of the prompt stays the same from call to call and the model reads
     * only the new sentence (the KV cache keeps the common start). Off: the earlier sentences and the open one on one
     * Hebrew line and their translations on one Russian line, as before. Off until the Mac measures its quality.
     */
    @Volatile var contextPairs = false

    /** Most characters of context in the pairs format: the model's window is 2048 tokens. */
    const val CONTEXT_CHARS = 2400

    /**
     * The earlier sentences a call gets, of `all` (oldest first). Inline: the last [context]. Pairs: the window
     * moves by half of it at a time, not by one sentence, so the start of the prompt (in the cache) changes only
     * every few sentences; and no more than [CONTEXT_CHARS] characters.
     */
    fun <T> window(all: List<T>, chars: (T) -> Int = { 0 }): List<T> {
        val n = context
        if (n <= 0 || all.isEmpty()) return emptyList()
        if (!contextPairs) return all.takeLast(n)
        val step = maxOf(1, n / 2)
        var start = if (all.size <= n) 0 else ((all.size - n + step - 1) / step) * step
        while (start < all.size && all.subList(start, all.size).sumOf(chars) > CONTEXT_CHARS) start += step
        return all.subList(minOf(start, all.size), all.size).toList()
    }
    /**
     * The final pass: a closed card is translated once more as a whole when the translator is free, and that
     * replaces its draft once (Igor 28.11: the same 1B model, no 4B, no «(Уточнение: …)»).
     */
    @Volatile var finalPass = true
    /** Days of the week: a day the Hebrew does not name is replaced or cut. */
    @Volatile var weekdays = true
    /** Numbers: a number the Hebrew has not reached yet is cut. */
    @Volatile var numbers = true
    /** Phone menus («… הקישו 2»): the recognizer's words for «press» are corrected for the translator. */
    var menu: Boolean
        get() = MenuWords.enabled
        set(value) { MenuWords.enabled = value }
    /** The owner's names and terms given to the translator. */
    @Volatile var vocabulary = true
    /**
     * The translator's output layer only for the tokens of the language it writes (Igor 28.11, «обрезать выходной
     * слой»): 18.6 thousand rows of 262 thousand for Russian; the same translations on 416 prompts of the journals.
     * Per model since 0.19.0 (model id → mode): "off", "ru" (Russian letters, digits, signs) or "ru_en" (and Latin
     * letters: LinkedIn, Zoom, site addresses; about 60 % of the vocabulary, so a smaller gain).
     */
    val shortlists: MutableMap<String, String> = java.util.concurrent.ConcurrentHashMap()
    val SHORTLISTS = listOf("off", "ru", "ru_en")

    fun shortlistOf(model: String): String = shortlists[model] ?: "ru"

    /** The shortlist the native translator takes for a call into `lang` with `model` (a catalog id): "" for none. */
    fun targetFor(model: String, lang: String): String = when {
        lang.isEmpty() -> ""
        shortlistOf(model) == "off" -> ""
        lang == "ru" && shortlistOf(model) == "ru_en" -> "ru+en"
        else -> lang
    }

    /** The model of each task (catalog ids, [com.markin.hebrewlive.Catalog.TASKS]). */
    val models: MutableMap<String, String> = java.util.concurrent.ConcurrentHashMap(com.markin.hebrewlive.Catalog.DEFAULTS)
    val liveModel: String get() = models["live"] ?: com.markin.hebrewlive.Catalog.DEFAULTS.getValue("live")
    /**
     * The 1B draft as the guess of the 4B (Igor 30.11, «угадывать по черновику 1B»): the second translation decodes the
     * runs of the live translation's text together with its next token and keeps them while greedy picks the same.
     */
    @Volatile var draftGuess = true
    /** The second translation after a call (0.19.1): the «second» model translates the call's Hebrew again. */
    @Volatile var secondPass = true
    /** Models are loaded for a task and closed after it: during a call only the recognizers and the live translator. */
    @Volatile var unload = true
    /**
     * Guessing from earlier calls (Igor 29.11, «угадывать по прошлому переводу»): the live screen translates a sentence
     * several times while it grows; the translator decodes what followed the same tokens in its last calls together
     * with the next token and keeps the guess while it picks the same tokens. Maccabi call on the computer: 60 of 64
     * translations the same, 1.5 tokens per pass.
     */
    @Volatile var guess = true
    /**
     * The translator: MiLMMT-1B Q8_0 on llama.cpp on the CPU, the only one since 0.9.4 (Igor, 27.11). The GPU (llama.cpp
     * Vulkan on the Pixel 10's PowerVR) was dropped: right only with every step in turn, 3.3 tokens/s against 36 on
     * the CPU; Q4_0 too: worse names, 15 % faster.
     */
    @Volatile var translator = "q8_cpu"
    /** CPU threads of MiLMMT; 0: the count the last speed test (Замер перевода) chose. */
    @Volatile var threads = 0
    /** The count the last speed test chose for the MiLMMT file in use (the app's saved value). */
    @Volatile var benchThreads = 4
    /** Seconds of silence after speech that end a phrase (the recognizer's endpoint); taken at the next start. */
    @Volatile var pause = 0.8
    /** Whether the translator attached now reports its attention; without it AlignAtt falls back to the word count. */
    @Volatile var attentionAvailable = true

    /** AlignAtt as the live screen uses it: switched on, and possible with this translator. */
    val alignAttNow: Boolean get() = alignAtt && attentionAvailable

    val TRANSLATORS = listOf("q8_cpu")

    fun snapshot(): Map<String, Any?> = mapOf("alignatt" to alignAtt, "deadline" to deadline, "context" to context,
        "final_pass" to finalPass, "weekdays" to weekdays, "numbers" to numbers,
        "menu" to menu, "vocabulary" to vocabulary, "shortlist" to shortlistOf(liveModel), "guess" to guess, "translator" to translator,
        "threads" to threads, "pause" to pause, "draft_guess" to draftGuess, "unload" to unload, "second_pass" to secondPass,
        "context_pairs" to contextPairs) +
        com.markin.hebrewlive.Catalog.ALL.filter { it.isTranslator }.associate { "shortlist:${it.id}" to shortlistOf(it.id) } +
        com.markin.hebrewlive.Catalog.TASKS.associate { "model:$it" to models[it] }

    /** Sets one switch by its journal name; false for an unknown name or value. */
    fun set(name: String, value: String): Boolean {
        when (name) {
            "alignatt" -> alignAtt = value.toBooleanStrictOrNull() ?: return false
            "deadline" -> deadline = value.toDoubleOrNull()?.takeIf { it > 0 } ?: return false
            "context" -> context = value.toIntOrNull()?.takeIf { it >= 0 } ?: return false
            "final_pass" -> finalPass = value.toBooleanStrictOrNull() ?: return false
            "weekdays" -> weekdays = value.toBooleanStrictOrNull() ?: return false
            "numbers" -> numbers = value.toBooleanStrictOrNull() ?: return false
            "menu" -> menu = value.toBooleanStrictOrNull() ?: return false
            "vocabulary" -> vocabulary = value.toBooleanStrictOrNull() ?: return false
            // before 0.19.0 one switch for the one translator: on is "ru"
            "shortlist" -> shortlists[liveModel] = when (value) { "true" -> "ru"; "false" -> "off"; in SHORTLISTS -> value; else -> return false }
            "draft_guess" -> draftGuess = value.toBooleanStrictOrNull() ?: return false
            "unload" -> unload = value.toBooleanStrictOrNull() ?: return false
            "second_pass" -> secondPass = value.toBooleanStrictOrNull() ?: return false
            "context_pairs" -> contextPairs = value.toBooleanStrictOrNull() ?: return false
            "guess" -> guess = value.toBooleanStrictOrNull() ?: return false
            "translator" -> translator = value.takeIf { it in TRANSLATORS } ?: return false
            "threads" -> threads = value.toIntOrNull()?.takeIf { it in 0..8 } ?: return false
            "pause" -> pause = value.toDoubleOrNull()?.takeIf { it in 0.3..3.0 } ?: return false
            else -> when {
                name.startsWith("shortlist:") && com.markin.hebrewlive.Catalog.byId(name.substringAfter(':')) != null && value in SHORTLISTS ->
                    shortlists[name.substringAfter(':')] = value
                name.startsWith("model:") && name.substringAfter(':') in com.markin.hebrewlive.Catalog.TASKS &&
                    com.markin.hebrewlive.Catalog.byId(value)?.tasks?.contains(name.substringAfter(':')) == true ->
                    models[name.substringAfter(':')] = value
                else -> return false
            }
        }
        return true
    }
}
