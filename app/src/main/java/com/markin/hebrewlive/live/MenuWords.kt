package com.markin.hebrewlive.live

/**
 * Phone menus: «… הקישו 2». Port of the desktop's menu_words.py.
 *
 * The telephone band makes the recognizer write «הקישו» (press) and the «אנא» (please) before it as
 * other words; the translator then invents («ответьте на сообщение 2»). [fix] replaces them for the
 * translator only and writes the button's number as a digit, word for word: the count of words stays,
 * the shown Hebrew stays. [button] says that a menu phrase ends here: after the number.
 */
object MenuWords {
    private const val EDGE = ".,?!…:;\""
    private val DIGITS: Map<String, String> = buildMap {
        listOf("אפס", "אחת אחד", "שתיים שתים שניים", "שלוש שלושה", "ארבע ארבעה", "חמש חמישה חמיש", "שש שישה",
            "שבע שבעה", "שמונה", "תשע תשעה").forEachIndexed { digit, words ->
            for (word in words.split(" ")) put(word, digit.toString())
        }
    }
    private val NUMBERS = DIGITS.keys + setOf("כוכבית", "סולמית")
    private val PRESS = setOf("קישו", "כישו", "קיישו", "כיישו", "הקיישו", "הקייסו", "הכישו", "הכיישו")
    // «הקיש», «הקישום»: Maccabi *3555, Pixel 28.11 («אנה הקיש ארבעה» → «Анна нажала четыре»).
    private val NEAR = setOf("הקישור", "הקיישור", "הקישוש", "קישוש", "הקשוש", "קישור", "כישור", "הקיש", "הקישום", "קישום")
    /** «הקישו» and the number heard as one word. */
    private val GLUED = mapOf("הקישוחת" to "אחת", "קישוחת" to "אחת", "הקישותיים" to "שתיים")
    // «ההנאה הקישו 2» (the pleasure, press 2): Maccabi Dent, Pixel 06.12 18:47 (0.25.1)
    private val PLEASE = setOf("אנה", "אנאה", "ענה", "הענה", "אמא", "אימא", "אנהג", "ההנאה")
    private val SPLIT = mapOf(
        "שו" to setOf("כי", "קי", "הקי"),
        // «ההנהג ישו אחת» (the driver Jesus one → «водитель Иисус»): Maccabi Dent, Pixel 06.12 18:47 (0.25.1)
        "ישו" to setOf("הענק", "ענק", "אנהג", "ההנהג", "הנהג"),
        "ישוע" to setOf("הענק", "ענק", "אנהג"),
        // Maccabi Dent, Pixel 29.11: «ה-K שהוא 0», «ענקי שהוא אחת», «אנארקי שהוא שמונה».
        "שהוא" to setOf("ה-K", "ענקי", "הענקי", "אנארקי", "הענק", "ענק"),
    )
    /** «אנא הקישו» and the number heard as two words: «הענק ישועת» (Maccabi Dent, Pixel 29.11). */
    private val SPLIT_GLUED = mapOf("ישועת" to "אחת", "ישוחת" to "אחת")
    // «הקישו» and the other ways menus say it: «לחצו», «בחרו» (Igor 29.11), and the singular («לחץ», «בחר»).
    // Not «הקש»: it also dictates a phone number («הקש אפס חמש ארבע», desktop cases).
    private val VERBS = setOf("הקישו", "להקיש", "הקישי", "לחצו", "לחץ", "לחצי", "בחרו", "בחר", "בחרי")
    private val SIX = Regex("ה?קישוש+י*ש+")
    /**
     * A menu's «ל» («for») heard as another prefix, only before the word that follows it in menus: «בשירות בשפה
     * העברית» for «לשירות בשפה העברית», «כפעולות עצמאיות» for «לפעולות עצמאיות» (Maccabi *3555, Pixel 28–29.11).
     */
    private val FOR = mapOf(
        "בשירות" to ("לשירות" to "בשפה"), "ושירות" to ("לשירות" to "בשפה"),
        "כפעולות" to ("לפעולות" to "עצמאיות"),
    )
    private val JOINED = Regex("(\\S+?)-(\\S+)")
    private val TWO_DIGITS = Regex("[0-9]{1,2}")

    @Volatile var enabled = true

    private val NUMBER_AHEAD = "(?=\\s+(?:[0-9]{1,2}|" + DIGITS.keys.joinToString("|") + ")(?![\\p{L}]))"
    private const val WORD_START = "(?<![\\p{L}\\-])"
    private const val WORD_END = "(?![\\p{L}0-9])"
    /**
     * Whole menu words heard as other words, which the word by word pass does not see (Maccabi Dent, Pixel 06.12;
     * the log review of 07.12, П1–П5, Igor's yes 07.12). Only these exact forms; some change the count of words.
     */
    private val HEARD = listOf(
        // «הענה כי שוש 2» → «есть ответ, что Shosh 2»
        Regex(WORD_START + "הענה כי שוש" + NUMBER_AHEAD) to "אנא הקישו",
        // «אנאקי שושיש» → «Анаки Шошиш»: «please press six»
        Regex(WORD_START + "אנאקי שושיש" + WORD_END) to "אנא הקישו 6",
        // «הקיש הוא אפס» → «0 0»
        Regex(WORD_START + "הקיש הוא" + NUMBER_AHEAD) to "הקישו",
        // «ה-Q0», «ה-Q שהוא 0» → «Q0»
        Regex(WORD_START + "ה-Q0" + WORD_END) to "הקישו 0",
        Regex(WORD_START + "ה-Q שהוא 0" + WORD_END) to "הקישו 0",
        // «הכי שואפס» → «самое скачиваемую приложение»
        Regex(WORD_START + "הכי שואפס" + WORD_END) to "הקישו 0",
    )

    private fun core(word: String) = word.trim { it in EDGE }
    private fun tail(word: String) = word.substring(word.trimEnd { it in EDGE }.length)
    private fun number(word: String) = core(word) in NUMBERS || TWO_DIGITS.matches(core(word))

    fun fix(text: String): String {
        val words = HEARD.fold(text) { t, (re, to) -> re.replace(t, to) }.split(" ")
        val out = words.toMutableList()
        for ((i, word) in words.withIndex()) {
            val core = core(word)
            val beforeNumber = i + 1 < words.size && number(words[i + 1])
            val joined = JOINED.matchEntire(core)
            var press = core == "הקישו"
            if (core in PRESS || core in NEAR && beforeNumber) {
                out[i] = "הקישו" + if (beforeNumber) "" else tail(word)
                press = true
            } else if (joined != null && joined.groupValues[1].let { it in PRESS || it in NEAR } && number(joined.groupValues[2])) {
                out[i] = "הקישו-${joined.groupValues[2]}" + tail(word)
                press = true
            } else if (core in GLUED) {
                out[i] = "הקישו-" + GLUED.getValue(core) + tail(word)
                press = true
            } else if (SIX.matches(core)) {
                out[i] = "הקישו-שש" + tail(word)
                press = true
            } else if (core == "להקי" && beforeNumber) {
                out[i] = "להקיש"
            } else if (beforeNumber && i > 0 && core(words[i - 1]) in (SPLIT[core] ?: emptySet())) {
                out[i - 1] = "אנא"
                out[i] = "הקישו"
            } else if (core in SPLIT_GLUED && i > 0 && core(words[i - 1]) in SPLIT.getValue("ישו")) {
                out[i - 1] = "אנא"
                out[i] = "הקישו-" + SPLIT_GLUED.getValue(core) + tail(word)
            }
            FOR[core]?.let { (to, next) ->
                if (i + 1 < words.size && core(words[i + 1]) == next) out[i] = word.replace(core, to)
            }
            if (press && i > 0 && core(words[i - 1]) in PLEASE && out[i - 1] == words[i - 1]) {
                out[i - 1] = "אנא" + tail(words[i - 1])
            }
        }
        for (i in out.indices) {
            val word = out[i]
            val core = core(word)
            if (i > 0 && core in DIGITS && core(out[i - 1]) in VERBS) {
                out[i] = word.replace(core, DIGITS.getValue(core))
            } else if (core.startsWith("הקישו-") && core.substring(6) in DIGITS) {
                out[i] = word.replace(core, "הקישו-" + DIGITS.getValue(core.substring(6)))
            }
        }
        return out.joinToString(" ")
    }

    /** Whether the last of these words is the number of a menu button, with its subject before it. */
    fun button(words: List<String>): Boolean {
        val said = fix(words.joinToString(" ")).split(" ")
        if (said.size >= 3 && number(said.last()) && core(said[said.size - 2]) in VERBS) {
            return said.subList(0, said.size - 2).any { core(it) !in setOf("אנא", "יש", "נא") }
        }
        val joined = Regex("הקישו-(\\S+)").matchEntire(core(said.last()))
        return joined != null && number(joined.groupValues[1]) && said.size >= 2
    }

    /** Whether this word (after [fix]) says «press»: «הקישו», «לחצו», «בחרו»… */
    fun isVerb(word: String): Boolean = core(word) in VERBS

    /** The button of a number word after [fix]: '0'..'9', '*', '#', or null. */
    fun digit(word: String): Char? {
        val w = core(word).substringAfter("הקישו-")
        if (TWO_DIGITS.matches(w)) return w.first()
        return when (w) {
            "כוכבית" -> '*'
            "סולמית" -> '#'
            else -> DIGITS[w]?.first()
        }
    }

    /**
     * The button said first, its subject after: «הקישו 1 למוקד המידע». The index of the number word after [fix],
     * or -1. Only at the start (after «אנא»), with at least one word of subject after it.
     */
    fun buttonFirst(words: List<String>): Int {
        val said = fix(words.joinToString(" ")).split(" ")
        var i = 0
        while (i < said.size && core(said[i]) in setOf("אנא", "נא", "ו", "או")) i++
        if (i < said.size && core(said[i]).startsWith("הקישו-") && digit(said[i]) != null) return if (i + 1 < said.size) i else -1
        if (i + 2 < said.size && core(said[i]) in VERBS && digit(said[i + 1]) != null) return i + 1
        return -1
    }

    /** Whether this Hebrew ends right before a button number («…, אנא הקישו»). */
    fun numberAwaited(text: String): Boolean = core(fix(text).split(" ").last()) in VERBS
}
