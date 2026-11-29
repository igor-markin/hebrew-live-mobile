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
        listOf("אפס", "אחת אחד", "שתיים שתים שניים", "שלוש שלושה", "ארבע ארבעה", "חמש חמישה", "שש שישה",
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
    private val PLEASE = setOf("אנה", "אנאה", "ענה", "הענה", "אמא", "אימא", "אנהג")
    private val SPLIT = mapOf(
        "שו" to setOf("כי", "קי", "הקי"),
        "ישו" to setOf("הענק", "ענק", "אנהג"),
        "ישוע" to setOf("הענק", "ענק", "אנהג"),
    )
    private val VERBS = setOf("הקישו", "להקיש")
    private val SIX = Regex("ה?קישוש+י*ש+")
    private val JOINED = Regex("(\\S+?)-(\\S+)")
    private val TWO_DIGITS = Regex("[0-9]{1,2}")

    @Volatile var enabled = true

    private fun core(word: String) = word.trim { it in EDGE }
    private fun tail(word: String) = word.substring(word.trimEnd { it in EDGE }.length)
    private fun number(word: String) = core(word) in NUMBERS || TWO_DIGITS.matches(core(word))

    fun fix(text: String): String {
        val words = text.split(" ")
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

    /** Whether this Hebrew ends right before a button number («…, אנא הקישו»). */
    fun numberAwaited(text: String): Boolean = core(fix(text).split(" ").last()) in VERBS
}
