package com.markin.hebrewlive.live

/**
 * Do the figures in a translation match the figures in its source? Port of the desktop's number_guard.py.
 *
 * Only disagreements that involve digits are reported. Number words alone are too ambiguous to raise an
 * alarm on, so they are parsed generously and only ever used to explain a digit on the other side.
 */
object NumberGuard {
    data class Issue(val kind: String, val number: String)

    private val TOKEN = Regex("\\p{Nd}+|[\\p{L}\\p{Nl}\\p{No}]+")
    /** "10 000" and "10,000" are one number; a dot is left alone because it also separates dates. */
    private val THOUSANDS = Regex("(?<=\\p{Nd})[  ,](?=\\p{Nd}{3}(?!\\p{Nd}))")

    private class Item(val role: Char, val value: Int)

    private val HE = HashMap<String, Item>()
    private val EN = HashMap<String, Item>()
    private val RU = HashMap<String, Item>()
    private val RU_STEMS: List<Triple<String, Char, Int>>
    private const val HE_PREFIXES = "ובלהמכש"
    private val HE_TWELVE = Regex("(שת|שנ)ם(?=\\s+עשרה?(?![\\p{L}\\p{N}_]))")
    private val HALF = mapOf("he" to listOf("חצי", "מחצית"), "ru" to listOf("половин", "полчаса", "полови"), "en" to listOf("half"))
    private val QUARTER = mapOf("he" to listOf("רבע"), "ru" to listOf("четверть", "четверти"), "en" to listOf("quarter"))

    init {
        listOf("אפס", "אחד אחת", "שניים שתיים שנים שתים שני שתי", "שלוש שלושה שלושת", "ארבע ארבעה ארבעת",
            "חמש חמישה חמשה חמשת חמישת חמיש", "שש שישה ששה ששת", "שבע שבעה שבעת", "שמונה שמונת", "תשע תשעה תשעת")
            .forEachIndexed { v, words -> for (w in words.split(" ")) HE[w] = Item('u', v) }
        listOf("ראשון ראשונה", "שנייה שניה", "שלישי שלישית", "רביעי רביעית", "חמישי חמישית", "שישי שישית",
            "שביעי שביעית", "שמיני שמינית", "תשיעי תשיעית")
            .forEachIndexed { i, words -> for (w in words.split(" ")) HE[w] = Item('u', i + 1) }
        for (w in listOf("עשר", "עשרה", "עשרת")) HE[w] = Item('x', 10)
        for ((v, w) in listOf(20 to "עשרים", 30 to "שלושים", 40 to "ארבעים", 50 to "חמישים", 60 to "שישים", 60 to "ששים",
            70 to "שבעים", 80 to "שמונים", 90 to "תשעים", 10 to "עשירי", 10 to "עשירית")) HE[w] = Item('t', v)
        HE["מאה"] = Item('h', 100); HE["מאתיים"] = Item('h', 200); HE["מאות"] = Item('H', 100)
        HE["אלף"] = Item('T', 1000); HE["אלפים"] = Item('T', 1000); HE["אלפיים"] = Item('A', 2000)
        for ((w, v) in listOf("שעתיים" to 2, "יומיים" to 2, "שבועיים" to 2, "חודשיים" to 2, "שנתיים" to 2, "פעמיים" to 2,
            "פעם" to 1, "זוג" to 2, "תריסר" to 12, "עשור" to 10)) HE[w] = Item('f', v)

        "zero one two three four five six seven eight nine".split(" ").forEachIndexed { v, w -> EN[w] = Item('u', v) }
        "first second third fourth fifth sixth seventh eighth ninth".split(" ").forEachIndexed { i, w -> EN[w] = Item('u', i + 1) }
        "ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen".split(" ").forEachIndexed { i, w -> EN[w] = Item('t', i + 10) }
        "tenth eleventh twelfth thirteenth fourteenth fifteenth sixteenth seventeenth eighteenth nineteenth".split(" ").forEachIndexed { i, w -> EN[w] = Item('t', i + 10) }
        "twenty thirty forty fifty sixty seventy eighty ninety".split(" ").forEachIndexed { i, w -> EN[w] = Item('t', (i + 2) * 10) }
        "twentieth thirtieth fortieth fiftieth sixtieth seventieth eightieth ninetieth".split(" ").forEachIndexed { i, w -> EN[w] = Item('t', (i + 2) * 10) }
        for ((w, it) in listOf("hundred" to Item('H', 100), "hundredth" to Item('H', 100), "thousand" to Item('T', 1000), "k" to Item('T', 1000),
            "once" to Item('f', 1), "twice" to Item('f', 2), "couple" to Item('f', 2), "pair" to Item('f', 2), "both" to Item('f', 2),
            "dozen" to Item('f', 12))) EN[w] = it

        listOf("ноль нуль нуля", "один одна одно одного одной одному одним одну одном", "два две двух двум двумя",
            "три трех трем тремя", "четыре четырех четырем четырьмя", "пять пяти пятью", "шесть шести шестью",
            "семь семи семью", "восемь восьми восемью восьмью", "девять девяти девятью")
            .forEachIndexed { v, words -> for (w in words.split(" ")) RU[w] = Item('u', v) }
        for (w in "десять десяти десятью".split(" ")) RU[w] = Item('t', 10)
        for (w in "сто ста".split(" ")) RU[w] = Item('h', 100)
        for (w in "оба обе обоих пара пару пары дважды".split(" ")) RU[w] = Item('f', 2)
        RU["однажды"] = Item('f', 1); RU["трижды"] = Item('f', 3); RU["дюжина"] = Item('f', 12); RU["дюжину"] = Item('f', 12)
        val endings = "ый ой ий ого ому ым ом ая ую ое ые ых ыми ье ья ьего ьему ьим ьем ью ьей ьи ьих ьими".split(" ")
        for ((stem, role, v) in listOf(Triple("перв", 'u', 1), Triple("втор", 'u', 2), Triple("трет", 'u', 3), Triple("четверт", 'u', 4),
            Triple("пят", 'u', 5), Triple("шест", 'u', 6), Triple("седьм", 'u', 7), Triple("восьм", 'u', 8), Triple("девят", 'u', 9),
            Triple("десят", 't', 10), Triple("сороков", 't', 40), Triple("сот", 'h', 100))) {
            for (e in endings) RU[stem + e] = Item(role, v)
        }
        RU_STEMS = listOf(
            Triple("одиннадцат", 't', 11), Triple("двенадцат", 't', 12), Triple("тринадцат", 't', 13), Triple("четырнадцат", 't', 14),
            Triple("пятнадцат", 't', 15), Triple("шестнадцат", 't', 16), Triple("семнадцат", 't', 17), Triple("восемнадцат", 't', 18),
            Triple("девятнадцат", 't', 19), Triple("двадцат", 't', 20), Triple("тридцат", 't', 30), Triple("сорок", 't', 40),
            Triple("пятьдесят", 't', 50), Triple("пятидесят", 't', 50), Triple("шестьдесят", 't', 60), Triple("шестидесят", 't', 60),
            Triple("семьдесят", 't', 70), Triple("семидесят", 't', 70), Triple("восемьдесят", 't', 80), Triple("восьмидесят", 't', 80),
            Triple("девяност", 't', 90), Triple("двест", 'h', 200), Triple("двухсот", 'h', 200), Triple("трист", 'h', 300), Triple("трехсот", 'h', 300),
            Triple("четырест", 'h', 400), Triple("четырехсот", 'h', 400), Triple("пятьсот", 'h', 500), Triple("пятисот", 'h', 500),
            Triple("шестьсот", 'h', 600), Triple("шестисот", 'h', 600), Triple("семьсот", 'h', 700), Triple("семисот", 'h', 700),
            Triple("восемьсот", 'h', 800), Triple("восьмисот", 'h', 800), Triple("девятьсот", 'h', 900), Triple("девятисот", 'h', 900),
            Triple("тысяч", 'T', 1000),
            Triple("единиц", 'f', 1), Triple("двойк", 'f', 2), Triple("тройк", 'f', 3), Triple("четверк", 'f', 4), Triple("пятерк", 'f', 5),
            Triple("шестерк", 'f', 6), Triple("семерк", 'f', 7), Triple("восьмерк", 'f', 8), Triple("девятк", 'f', 9), Triple("десятк", 'f', 10),
        ).sortedBy { -it.first.length }   // stable, as Python's sorted
    }

    /** (role, value) of a number word, or null. Public for the close recheck's facts. */
    fun classify(word: String, language: String): Pair<Char, Int>? {
        val item: Item? = when (language) {
            "he" -> {
                var found: Item? = null
                for (strip in 0 until 3) {
                    if (strip > word.length) break
                    val rest = word.substring(strip)
                    if (rest in HE && word.substring(0, strip).all { it in HE_PREFIXES }) { found = HE[rest]; break }
                }
                found
            }
            "en" -> EN[word.lowercase()]
            "ru" -> {
                val w = word.lowercase().replace('ё', 'е')
                RU[w] ?: RU_STEMS.firstOrNull { w.startsWith(it.first) }?.let { Item(it.second, it.third) }
            }
            else -> null
        }
        return item?.let { it.role to it.value }
    }

    private fun isDigits(s: String) = s.isNotEmpty() && s.all { it.isDigit() }

    /** Digit figures of one text, plus every number its words could stand for. */
    class Side(text0: String, language: String, thousands: Boolean = true) {
        /** (value, digits or null, character offset), every number in reading order. */
        val mentions = mutableListOf<Triple<Long, String?, Int>>()
        val figures = mutableListOf<Pair<Long, String>>()
        val values = HashSet<Long>()
        val spoken = HashSet<String>()
        val chunks: List<String>
        val concat: String
        var quarter = false

        init {
            val text = if (language == "he") HE_TWELVE.replace(text0) { it.groupValues[1] + "ים" } else text0
            val found = TOKEN.findAll(if (thousands) THOUSANDS.replace(text, "") else text).toList()
            val tokens = found.map { it.value }
            chunks = tokens.filter { isDigits(it) }
            concat = chunks.joinToString("")
            var total = 0L; var current = 0L; var rank = 4; var isOpen = false; var run = ""
            var previous: Long? = null; var began = 0

            fun close(adjacent: Boolean = false) {
                if (isOpen) {
                    val value = total + current
                    values += value
                    mentions += Triple(value, null, began)
                    val p = previous
                    if (p != null && p in 10..99 && value <= 99) values += p * 100 + value
                    previous = if (adjacent) value else null
                } else if (!adjacent) {
                    previous = null
                }
                total = 0; current = 0; rank = 4; isOpen = false
            }

            fun endRun() {
                if (run.length > 1) spoken += run
                run = ""
            }

            for ((index, token) in tokens.withIndex()) {
                if (isDigits(token)) {
                    close(); endRun()
                    val following = if (index + 1 < tokens.size) classify(tokens[index + 1], language) else null
                    val number = token.toBigInteger().min(Long.MAX_VALUE.toBigInteger() / 1000.toBigInteger()).toLong()
                    val value = if (following != null && following.first == 'T') number * 1000 else number
                    figures += value to token
                    values += value; values += number
                    mentions += Triple(value, token, found[index].range.first)
                    continue
                }
                val item = classify(token, language)
                if (item == null) {
                    close(); endRun()
                    val word = token.lowercase()
                    if ((HALF[language] ?: emptyList()).any { word.startsWith(it) || word.drop(1).startsWith(it) }) values += 30
                    if ((QUARTER[language] ?: emptyList()).any { word.startsWith(it) || word.drop(1).startsWith(it) }) {
                        values += 15; values += 45; quarter = true
                    }
                    continue
                }
                val (role, v) = item
                val value = v.toLong()
                values += value
                if (role == 'u') run += value.toString() else endRun()
                when {
                    role == 'f' -> {
                        close()
                        mentions += Triple(value, null, found[index].range.first)
                    }
                    role == 'T' -> {
                        began = if (isOpen) began else found[index].range.first
                        total += (if (current != 0L) current else 1L) * 1000; current = 0; rank = 4; isOpen = true
                    }
                    role == 'A' -> {
                        began = if (isOpen) began else found[index].range.first
                        total += value; current = 0; rank = 4; isOpen = true
                    }
                    role == 'H' -> {
                        began = if (isOpen) began else found[index].range.first
                        current = (if (current != 0L) current else 1L) * 100; rank = 3; isOpen = true
                    }
                    role == 'x' && isOpen && rank == 1 && current % 100 in 1..9 -> {
                        current += 10; rank = 0   // "שלוש עשרה" is thirteen
                    }
                    else -> {
                        val level = when (role) { 'u' -> 1; 'x', 't' -> 2; else -> 3 }
                        if (isOpen && level >= rank) close(adjacent = true)
                        began = if (isOpen) began else found[index].range.first
                        current += value; rank = level; isOpen = true
                    }
                }
            }
            close(); endRun()
            // A clock hour may come back in the other 12-hour half; "a quarter to five" names the next hour.
            val hours = values.filter { it in 1..12 }
            values += values.filter { it in 13..23 }.map { it - 12 }
            values += hours.filter { it < 12 }.map { it + 12 }
            if (quarter) values += hours.map { it - 1 }
        }

        fun explains(value: Long, digits: String): Boolean =
            value in values || digits.trim('0').isEmpty() && digits.length > 1 || digits in spoken ||
                digits.length >= 3 && concat.contains(digits) ||
                spoken.any { digits.length >= 2 && it.contains(digits) } ||
                chunks.any { it.length >= 7 && digits.length >= 2 && it.contains(digits) }
    }

    /** Digit numbers that one text has and the other cannot account for. */
    fun check(source: String, translation: String, sourceLanguage: String = "he", targetLanguage: String = "ru"): List<Issue> {
        val original = Side(source, sourceLanguage)
        val translated = Side(translation, targetLanguage)
        return original.figures.filter { !translated.explains(it.first, it.second) }.map { Issue("missing", it.second) } +
            translated.figures.filter { !original.explains(it.first, it.second) }.map { Issue("extra", it.second) }
    }

    /**
     * Index of the first of the [new] words (continuing the [shown] translation of [source]) that brings a
     * number the source has not said yet, or null. Counted, not just looked up.
     */
    fun unheard(source: String, shown: String, new: List<String>, sourceLanguage: String = "he", targetLanguage: String = "ru"): Int? {
        if (new.isEmpty()) return null
        val origin = Side(source, sourceLanguage)
        val said = HashMap<Long, Int>()
        for ((value, _, _) in origin.mentions) said[value] = (said[value] ?: 0) + 1
        val start = if (shown.isNotEmpty()) shown.length + 1 else 0
        val text = if (shown.isNotEmpty()) shown + " " + new.joinToString(" ") else new.joinToString(" ")
        val starts = mutableListOf<Int>()
        var at = start
        for (word in new) {
            starts += at
            at += word.length + 1
        }
        val used = HashMap<Long, Int>()
        for ((value, digits, offset) in Side(text, targetLanguage, thousands = false).mentions) {
            // Minutes after a colon ("8:00", "20:30") repeat freely in a schedule: "00" is never a said zero, and
            // other minutes only need the source to have them at all, not once per use.
            if (digits != null && offset > 0 && text[offset - 1] == ':' &&
                (digits.all { it == '0' } || origin.explains(value, digits))) continue
            used[value] = (used[value] ?: 0) + 1
            val allowed = said[value]?.takeIf { it > 0 } ?: if (origin.explains(value, digits ?: value.toString())) 1 else 0
            if (offset >= start && used.getValue(value) > allowed) return starts.indices.filter { starts[it] <= offset }.max()
        }
        return null
    }
}
