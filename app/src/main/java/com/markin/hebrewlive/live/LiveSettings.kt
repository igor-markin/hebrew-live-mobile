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
    /** A closed sentence with a number or a day its Hebrew does not have is translated again: «(Уточнение: …)». */
    @Volatile var recheck = true
    /** The same for a sentence split off inside a card, while the speaker goes on: one more whole call then. */
    @Volatile var recheckSplit = false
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
    /** Which translator: MiLMMT-4B on llama.cpp, or Gemma 4 on LiteRT-LM (see ModelStore.GEMMAS). The screen loads it. */
    @Volatile var translator = "milmmt"
    /** Whether the translator attached now reports its attention; without it AlignAtt falls back to the word count. */
    @Volatile var attentionAvailable = true

    /** AlignAtt as the live screen uses it: switched on, and possible with this translator. */
    val alignAttNow: Boolean get() = alignAtt && attentionAvailable

    val TRANSLATORS = listOf("milmmt", "e2b_npu", "e2b_gpu", "e4b_gpu")

    fun snapshot(): Map<String, Any?> = mapOf("alignatt" to alignAtt, "deadline" to deadline, "context" to context,
        "recheck" to recheck, "recheck_split" to recheckSplit, "weekdays" to weekdays, "numbers" to numbers,
        "menu" to menu, "vocabulary" to vocabulary, "translator" to translator)

    /** Sets one switch by its journal name; false for an unknown name or value. */
    fun set(name: String, value: String): Boolean {
        when (name) {
            "alignatt" -> alignAtt = value.toBooleanStrictOrNull() ?: return false
            "deadline" -> deadline = value.toDoubleOrNull()?.takeIf { it > 0 } ?: return false
            "context" -> context = value.toIntOrNull()?.takeIf { it >= 0 } ?: return false
            "recheck" -> recheck = value.toBooleanStrictOrNull() ?: return false
            "recheck_split" -> recheckSplit = value.toBooleanStrictOrNull() ?: return false
            "weekdays" -> weekdays = value.toBooleanStrictOrNull() ?: return false
            "numbers" -> numbers = value.toBooleanStrictOrNull() ?: return false
            "menu" -> menu = value.toBooleanStrictOrNull() ?: return false
            "vocabulary" -> vocabulary = value.toBooleanStrictOrNull() ?: return false
            "translator" -> translator = value.takeIf { it in TRANSLATORS } ?: return false
            else -> return false
        }
        return true
    }
}
