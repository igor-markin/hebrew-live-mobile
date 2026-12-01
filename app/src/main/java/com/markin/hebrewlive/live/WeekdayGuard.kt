package com.markin.hebrewlive.live

/**
 * Does the Russian name the weekday the Hebrew names? Port of the desktop's weekday_guard.py.
 *
 * MiLMMT confuses Hebrew weekdays («ביום שלישי», Tuesday, came out «четверг»). Hebrew weekdays are
 * ordinals, so a word counts as a day only next to «יום/ימים» or in a range from such a day; «שבת»
 * counts on its own. A replacement is made only when the Hebrew days and the Russian days pair up one
 * to one in order; it keeps the case of the word it replaces. Everything else is only reported.
 */
object WeekdayGuard {
    data class Issue(val kind: String, val he: String, val ru: String, val expected: String)

    private val HE_DAY = mapOf(
        "ראשון" to "sun", "שני" to "mon", "שלישי" to "tue", "רביעי" to "wed", "חמישי" to "thu", "שישי" to "fri",
        "א" to "sun", "ב" to "mon", "ג" to "tue", "ד" to "wed", "ה" to "thu", "ו" to "fri",
    )
    // «ימי» too, which the desktop lacks: «בימי שישי» (on Fridays) was no day, so the one «שבת» after it paired with
    // «в пятницу» and turned it into «в субботу» (Maccabi Dent call replay, 27.11).
    private val HE_DAY_WORD = setOf("יום", "ימים", "ימי")
    private val HE_RANGE = setOf("עד", "ועד", "עד-", "-", "–")
    private const val PREFIXES = "ובלמהכש"
    private val HE_TOKEN = Regex("[א-ת]+['׳’]?|[-–]")

    private val CASES = listOf("nom", "gen", "dat", "acc", "ins", "pre", "pl", "pl_gen", "pl_dat", "pl_ins", "pl_pre")
    private val RU_FORMS: Map<String, Map<String, String>> = mapOf(
        "sun" to "воскресенье воскресенья воскресенью воскресенье воскресеньем воскресенье воскресенья воскресений воскресеньям воскресеньями воскресеньях",
        "mon" to "понедельник понедельника понедельнику понедельник понедельником понедельнике понедельники понедельников понедельникам понедельниками понедельниках",
        "tue" to "вторник вторника вторнику вторник вторником вторнике вторники вторников вторникам вторниками вторниках",
        "wed" to "среда среды среде среду средой среде среды сред средам средами средах",
        "thu" to "четверг четверга четвергу четверг четвергом четверге четверги четвергов четвергам четвергами четвергах",
        "fri" to "пятница пятницы пятнице пятницу пятницей пятнице пятницы пятниц пятницам пятницами пятницах",
        "sat" to "суббота субботы субботе субботу субботой субботе субботы суббот субботам субботами субботах",
    ).mapValues { (_, forms) -> CASES.zip(forms.split(" ")).toMap() }
    private val RU_ADJECTIVES = linkedMapOf("субботн" to "sat", "воскресн" to "sun", "пятничн" to "fri", "понедельничн" to "mon")
    private val RU_SHABBAT = Regex("ша+бб?ат[\\p{L}\\p{N}_]*", RegexOption.IGNORE_CASE)
    /** form -> (day, cases), in the order the desktop builds it. */
    private val RU_LOOKUP: Map<String, Pair<String, List<String>>> = buildMap {
        val cases = LinkedHashMap<String, MutableList<String>>()
        val days = HashMap<String, String>()
        for ((day, forms) in RU_FORMS) for ((case, form) in forms) {
            if (form !in days) days[form] = day
            cases.getOrPut(form) { mutableListOf() }.add(case)
        }
        for ((form, list) in cases) put(form, days.getValue(form) to list)
    }
    private val RU_WORD = Regex("[А-Яа-яЁё]+")
    private val ACCUSATIVE = setOf("в", "во", "на", "про", "через", "за", "по")
    private val WEDNESDAY_AFTER = setOf("в", "на", "по", "до", "с", "со", "к", "от", "про", "за", "следующую", "прошлую", "эту", "каждую")

    /** Relative days: the Russian word and the Hebrew words that can say it. */
    val RELATIVE: Map<String, List<String>> = mapOf(
        "сегодня" to listOf("היום", "הערב", "הלילה", "הבוקר", "הצהריים", "כיום", "בימינו", "עכשיו", "כרגע"),
        "завтра" to listOf("מחר", "למחרת", "מחרת"),
        "послезавтра" to listOf("מחרתיים"),
        "вчера" to listOf("אתמול", "אמש"),
        "позавчера" to listOf("שלשום"),
    )
    private const val RELATIVE_PREFIXES = "ובלמכש"
    private val PREPOSITION_V = Regex("(?<![А-Яа-яЁё])([Вв])(о?)(\\s+)$")

    private fun bare(token: String) = token.trimEnd('\'', '׳', '’')

    private fun prefixed(text: String, prefixes: String, i: Int) = text.substring(0, i).all { it in prefixes }

    private fun dayOf(token: String, letters: Boolean): String? {
        val b = bare(token)
        for (i in 0 until minOf(3, b.length)) {
            if (prefixed(b, PREFIXES, i)) {
                val rest = b.substring(i)
                if (rest == "שבת") return "sat"
                // «ה» alone is the article, not Thursday: a letter day needs its geresh, «יום ה'».
                if (rest in HE_DAY && (rest.length > 1 || letters && token != b)) return HE_DAY[rest]
            }
        }
        return null
    }

    /** «בימין» is how the recognizer hears «בימים» («בימין א' עד ה'», Maccabi Dent, 30.11); «ימין» is also «right», so it
     *  counts only before a letter day with its geresh. */
    private fun isMisheardDays(token: String): Boolean {
        val b = bare(token)
        return (0 until minOf(3, b.length)).any { prefixed(b, PREFIXES, it) && b.substring(it) == "ימין" }
    }

    private fun isDayWord(token: String): Boolean {
        val b = bare(token)
        return (0 until minOf(3, b.length)).any { prefixed(b, PREFIXES, it) && b.substring(it) in HE_DAY_WORD }
    }

    /** [(day, word)] the Hebrew names as weekdays, in order. */
    fun hebrewDays(source: String): List<Pair<String, String>> {
        val tokens = HE_TOKEN.findAll(source).map { it.value }.toList()
        val ranged = HashSet<Int>()
        for (i in 0 until tokens.size - 2) {
            if (bare(tokens[i + 1]) in HE_RANGE && dayOf(tokens[i], false) != null && dayOf(tokens[i + 2], false) != null) {
                ranged += i
                ranged += i + 2
            }
        }
        val found = mutableListOf<Pair<String, String>>()
        var expect = false
        var lastDay = false
        for ((i, token) in tokens.withIndex()) {
            if (isDayWord(token) || isMisheardDays(token) && tokens.getOrNull(i + 1)?.let { it != bare(it) && dayOf(it, true) != null } == true) {
                expect = true; lastDay = false
                continue
            }
            if (bare(token) in HE_RANGE) {
                expect = lastDay; lastDay = false
                continue
            }
            var day = dayOf(token, true)
            if (day != "sat" && !(expect || i in ranged)) day = null
            if (day != null) found += day to token
            expect = false
            lastDay = day != null
        }
        return found
    }

    data class RuDay(val day: String, val cases: List<String>, val match: MatchResult)

    fun russianDays(translation: String): List<RuDay> {
        val found = mutableListOf<RuDay>()
        for (match in RU_WORD.findAll(translation)) {
            val word = match.value.lowercase().replace('ё', 'е')
            val known = RU_LOOKUP[word]
            if (known != null) {
                found += RuDay(known.first, known.second, match)
            } else if (RU_SHABBAT.matches(word)) {
                found += RuDay("sat", listOf("shabbat"), match)
            } else {
                val adjective = RU_ADJECTIVES.keys.firstOrNull { word.startsWith(it) }
                if (adjective != null) found += RuDay(RU_ADJECTIVES.getValue(adjective), listOf("adj"), match)
            }
        }
        return found
    }

    private fun words(text: String) = text.split(Regex("\\s+")).filter { it.isNotEmpty() }

    private fun caseOf(translation: String, match: MatchResult, cases: List<String>): String {
        if (cases.size == 1) return cases[0]
        val before = words(translation.substring(0, match.range.first))
        val preposition = before.lastOrNull()?.lowercase() ?: ""
        if ("acc" in cases && preposition in ACCUSATIVE) return "acc"
        if ("nom" in cases) return "nom"
        if ("pre" in cases && preposition in setOf("в", "во", "о", "об")) return "pre"
        return cases[0]
    }

    private fun cased(form: String, like: String) =
        if (like.isNotEmpty() && like[0].isUpperCase()) form.lowercase().replaceFirstChar { it.uppercaseChar() } else form

    /** (translation, issues). Days at or after character [frozen] may be replaced; a wrong day before it is only reported. */
    fun fix(source: String, translation: String, frozen: Int = 0): Pair<String, List<Issue>> {
        val he = hebrewDays(source)
        val ru = russianDays(translation)
        val issues = mutableListOf<Issue>()
        val expected = he.map { it.first }
        val named = ru.map { it.day }
        if (expected.isNotEmpty() && expected.size == named.size) {
            val pieces = StringBuilder()
            var at = 0
            for ((h, r) in he.zip(ru)) {
                val (day, word) = h
                if (r.day == day) continue
                val case = caseOf(translation, r.match, r.cases)
                if (case == "adj") {
                    issues += Issue("wrong", word, r.match.value, RU_FORMS.getValue(day).getValue("nom"))
                    continue
                }
                val wanted = RU_FORMS.getValue(day).getValue(if (case == "shabbat") "nom" else case)
                if (r.match.range.first >= frozen) {
                    var before = translation.substring(at, r.match.range.first)
                    // «в четверг» but «во вторник»
                    val preposition = PREPOSITION_V.find(before)
                    // As the desktop: the position inside `before` is compared with `frozen`.
                    if (preposition != null && preposition.groups[1]!!.range.first >= frozen) {
                        val vo = if (wanted.startsWith("вт")) "о" else ""
                        val start2 = preposition.groups[1]!!.range.last + 1   // where «о» of «во» is or would be
                        before = before.substring(0, start2) + vo + preposition.groupValues[3]
                    }
                    pieces.append(before).append(cased(wanted, r.match.value))
                    at = r.match.range.last + 1
                    issues += Issue("fixed", word, r.match.value, RU_FORMS.getValue(day).getValue("nom"))
                } else {
                    issues += Issue("wrong", word, r.match.value, RU_FORMS.getValue(day).getValue("nom"))
                }
            }
            pieces.append(translation.substring(at))
            return pieces.toString() to issues
        }
        val supported = expected.toSet()
        for ((day, word) in he) if (day !in named) issues += Issue("missing", word, "", RU_FORMS.getValue(day).getValue("nom"))
        for (r in ru) if (r.day !in supported) issues += Issue("extra", "", r.match.value, "")
        return translation to issues
    }

    private fun says(source: String, words: List<String>): Boolean {
        for (m in HE_TOKEN.findAll(source)) {
            val b = bare(m.value)
            for (i in 0 until minOf(3, b.length)) {
                if (prefixed(b, RELATIVE_PREFIXES, i) && b.substring(i) in words) return true
            }
        }
        return false
    }

    /** [(offset, word)] of «сегодня», «завтра» and the like in the translation that the Hebrew does not say. */
    fun relativeDays(source: String, translation: String): List<Pair<Int, String>> {
        val found = mutableListOf<Pair<Int, String>>()
        for (match in RU_WORD.findAll(translation)) {
            val word = match.value.lowercase()
            val hebrew = RELATIVE[word]
            if (hebrew != null && !says(source, hebrew)) found += match.range.first to match.value
        }
        return found
    }

    private fun isWednesday(translation: String, match: MatchResult): Boolean {
        val before = words(translation.substring(0, match.range.first))
        val previous = before.lastOrNull()?.lowercase()?.trim('«', '(', ',') ?: ""
        if (match.value.lowercase() == "среде") return previous in setOf("к", "по")
        return previous in WEDNESDAY_AFTER
    }

    /**
     * Index of the first of the [new] words (a call's output, continuing the [shown] translation of
     * [source]) that names a weekday or a relative day the source has not said yet, or null.
     */
    fun unheard(source: String, shown: String, new: List<String>): Int? {
        if (new.isEmpty()) return null
        val start = if (shown.isNotEmpty()) shown.length + 1 else 0
        val text = if (shown.isNotEmpty()) shown + " " + new.joinToString(" ") else new.joinToString(" ")
        val starts = mutableListOf<Int>()
        var at = start
        for (word in new) {
            starts += at
            at += word.length + 1
        }
        val heard = hebrewDays(source).size
        var named = 0
        val offsets = mutableListOf<Int>()
        for (r in russianDays(text)) {
            if (r.day == "wed" && !isWednesday(text, r.match)) continue
            named++
            if (named > heard && r.match.range.first >= start) offsets += r.match.range.first
        }
        offsets += relativeDays(source, text).map { it.first }.filter { it >= start }
        if (offsets.isEmpty()) return null
        val first = offsets.min()
        return starts.indices.filter { starts[it] <= first }.max()
    }

    /** True when a Russian word names a weekday or a relative day. */
    fun namesDay(word: String): Boolean = word.lowercase() in RELATIVE || russianDays(word).isNotEmpty()
}
