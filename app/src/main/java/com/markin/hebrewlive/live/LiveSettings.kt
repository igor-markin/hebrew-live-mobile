package com.markin.hebrewlive.live

/**
 * The control panel: the switches of the live screen. Every one is read when it is used, so a change takes
 * effect during a call, without stopping the recording; each change goes to the journal ("settings").
 * 0.20.0 (Igor 06.12, «удали все лишние настройки, связанные с ИИ»): the switches of the language models (models per
 * task, context, second translation, shortlist, guessing, AlignAtt, unloading, the word list) are gone with them.
 */
object LiveSettings {
    /**
     * Seconds the first untranslated word may wait before a call covers it. Desktop 4.5; on the phone 3 (replay of
     * call 3, 27.11: lag median 7.8 s at 4.5, 5.7 s at 3).
     */
    @Volatile var deadline = 3.0
    /** Days of the week: a day the Hebrew does not name is replaced or cut. */
    @Volatile var weekdays = true
    /** Numbers: a number the Hebrew has not reached yet is cut. */
    @Volatile var numbers = true
    /** Phone menus («… הקישו 2»): the recognizer's words for «press» are corrected for the translator. */
    var menu: Boolean
        get() = MenuWords.enabled
        set(value) { MenuWords.enabled = value }
    /** Seconds of silence after speech that end a phrase (the recognizer's endpoint); taken at the next start. */
    @Volatile var pause = 0.8

    /**
     * The final pass: a closed card is translated once more as a whole sentence, and that replaces its draft once.
     * Always on since 0.20.0: Bergamot translates the open sentence in pieces, the whole one reads better.
     */
    const val finalPass = true
    /** Earlier sentences given to the translator: none, Bergamot takes no context (kept for the screen's code). */
    const val context = 0

    fun snapshot(): Map<String, Any?> = mapOf("deadline" to deadline, "weekdays" to weekdays, "numbers" to numbers,
        "menu" to menu, "pause" to pause)

    /** Sets one switch by its journal name; false for an unknown name or value (also a switch of 0.19 and before). */
    fun set(name: String, value: String): Boolean {
        when (name) {
            "deadline" -> deadline = value.toDoubleOrNull()?.takeIf { it > 0 } ?: return false
            "weekdays" -> weekdays = value.toBooleanStrictOrNull() ?: return false
            "numbers" -> numbers = value.toBooleanStrictOrNull() ?: return false
            "menu" -> menu = value.toBooleanStrictOrNull() ?: return false
            "pause" -> pause = value.toDoubleOrNull()?.takeIf { it in 0.3..3.0 } ?: return false
            else -> return false
        }
        return true
    }
}
