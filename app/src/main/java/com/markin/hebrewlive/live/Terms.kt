package com.markin.hebrewlive.live

/**
 * Words the translator gets wrong even when they are heard right (0.25.1, Igor 06.12: a dictionary of what is translated
 * wrong). Each one goes to the translator as a mark it keeps as is, and the mark becomes the Russian after it. A mark
 * lost on the way: the phrase is translated as it was, without the terms.
 *
 * The first kind of dictionary, what the recognizer mishears, is [LiveText.heardFix] and [MenuWords]. Entries here only
 * from a mistake seen in a call, with a test on its phrase, and Igor's yes.
 */
object Terms {
    class Term(val he: Regex, val ru: String)

    val ENTRIES: List<Term> = listOf(
        // «בנושא אורתודונטיה» went as «по теме олтодонтия» (the journal's mt_he_check of 0.25.1); Igor's yes 06.12 (0.25.2).
        // Only in a menu's «בנושא …» and «ל…» (0.25.3, Igor's yes): «מרפאת אורתודונטיה» is right without it
        Term(Regex("(?:(?<=(?:^|\\s)ל)|(?<=(?:^|\\s)בנושא\\s))אורתודונטיה(?!\\p{L})"), "ортодонтии"),
        // The log review of 07.12 (Maccabi Dent, Pixel 06.12), Igor's yes 07.12, whole phrases:
        // П16: he→en «To make an existing appointment date» → «Чтобы назначить существующую дату назначения»
        Term(Regex("(?<=(?:^|\\s))להשמעה וביטול מועד תור קיים(?!\\p{L})"), "Чтобы прослушать или отменить существующую запись"),
        // П17: «No number was tremed» → «Никакого количества не было огромно»
        Term(Regex("(?<=(?:^|\\s))לא הוקש מספר(?!\\p{L})"), "Номер не набран"),
        // П20: «enter a medical file» → «ввести медицинский файл», «медицинскую сумку»; he→ru goes through English
        // inside one call of the translator, so the term is on the Hebrew of that English
        Term(Regex("(?<=(?:^|\\s))כניסה לתיק רפואי(?!\\p{L})"), "войти в медицинскую карту"),
    )

    /** The translator keeps a number as it is: the journal's «mt_term_check» measures which marks survive he→en→ru. */
    fun markOf(i: Int): String = when (markStyle) {
        "xq" -> "XQ" + ('A' + i)
        "zxv" -> "ZXV" + ('A' + i)
        "mox" -> "Mox" + ('a' + i)
        else -> (MARK_BASE + i).toString()
    }
    const val MARK_BASE = 9301

    /**
     * The kind of mark: «num» 9301…, or letters (Igor 07.12: is the number mark why «в Кармиэле» became «בשנת כרמיאל»,
     * "in the year Karmiel"? the mt_ab measurement compares them).
     */
    @Volatile var markStyle = "num"
    val STYLES = listOf("num", "xq", "zxv", "mox")

    /** Off: the dictionary is not used (the measurement of marks). */
    @Volatile var enabled = true

    /** `text` with its terms as marks, and the Russian of each mark in order; the same text when there is none. */
    fun mark(text: String, entries: List<Term> = ENTRIES): Pair<String, List<String>> {
        if (entries.isEmpty() || !enabled) return text to emptyList()
        val ru = mutableListOf<String>()
        var out = text
        for (t in entries) out = t.he.replace(out) { ru += t.ru; markOf(ru.size - 1) }
        return out to ru
    }

    /** The translation with each mark as its Russian; null when a mark is missing or doubled. */
    fun unmark(out: String, ru: List<String>): String? {
        var s = out
        for ((i, r) in ru.withIndex()) {
            val m = Regex("(?<![A-Za-z0-9])" + markOf(i) + "(?![A-Za-z0-9])")
            if (m.findAll(s).count() != 1) return null
            s = m.replace(s, Regex.escapeReplacement(r))
        }
        return s
    }
}
