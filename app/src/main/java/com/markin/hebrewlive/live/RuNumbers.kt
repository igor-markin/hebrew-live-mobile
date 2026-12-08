package com.markin.hebrewlive.live

/**
 * Russian number words as digits before my phrase goes to the translator (0.24.3, Igor 06.12: «раз-два
 * три-четыре…» came out as «פעם או פעמיים שלוש-ארבעה…», «once or twice»). The translator copies digits as they
 * are, and BlueText reads them in Hebrew.
 *
 * - Cardinals up to 999 999: «двадцать пять» → 25, «сто двадцать» → 120, «две тысячи» → 2000.
 * - A count: number words in a row are separate numbers, «раз-два три» → «1, 2, 3»; «раз» is 1 only in a count.
 * - «один», «одна»… alone stay words («один из них»).
 * - Ordinals only in dates, before a month or «числа»: «двадцать пятого мая» → «25 мая».
 */
object RuNumbers {
    private val UNITS = mapOf(
        "ноль" to 0, "нуль" to 0, "один" to 1, "одна" to 1, "одно" to 1, "одну" to 1, "два" to 2, "две" to 2,
        "три" to 3, "четыре" to 4, "пять" to 5, "шесть" to 6, "семь" to 7, "восемь" to 8, "девять" to 9,
    )
    private val TEENS = mapOf(
        "десять" to 10, "одиннадцать" to 11, "двенадцать" to 12, "тринадцать" to 13, "четырнадцать" to 14,
        "пятнадцать" to 15, "шестнадцать" to 16, "семнадцать" to 17, "восемнадцать" to 18, "девятнадцать" to 19,
    )
    private val TENS = mapOf(
        "двадцать" to 20, "тридцать" to 30, "сорок" to 40, "пятьдесят" to 50, "шестьдесят" to 60,
        "семьдесят" to 70, "восемьдесят" to 80, "девяносто" to 90,
    )
    private val HUNDREDS = mapOf(
        "сто" to 100, "двести" to 200, "триста" to 300, "четыреста" to 400, "пятьсот" to 500, "шестьсот" to 600,
        "семьсот" to 700, "восемьсот" to 800, "девятьсот" to 900,
    )
    private val THOUSAND = setOf("тысяча", "тысячи", "тысяч", "тысячу")
    private val ONE = setOf("один", "одна", "одно", "одну")

    /** Ordinal stems of dates (the ending varies: «пятое», «пятого»): value, and whether it is a tens word. */
    private val ORDINALS: List<Pair<String, Int>> = listOf(
        "перв" to 1, "втор" to 2, "трет" to 3, "четв" to 4, "пят" to 5, "шест" to 6, "седьм" to 7, "восьм" to 8,
        "девят" to 9, "десят" to 10, "одиннадцат" to 11, "двенадцат" to 12, "тринадцат" to 13, "четырнадцат" to 14,
        "пятнадцат" to 15, "шестнадцат" to 16, "семнадцат" to 17, "восемнадцат" to 18, "девятнадцат" to 19,
        "двадцат" to 20, "тридцат" to 30,
    ).sortedByDescending { it.first.length }
    private val ORDINAL_ENDINGS = setOf("ое", "ого", "ому", "ым", "ом", "ий", "ье", "ьего", "ьему", "ьим", "ьем", "ый", "ой")
    private val MONTHS = setOf("января", "февраля", "марта", "апреля", "мая", "июня", "июля", "августа", "сентября",
        "октября", "ноября", "декабря", "числа")

    private val TOKEN = Regex("\\p{L}+|[^\\p{L}]+")
    /** What may stand between the numbers of one count. */
    private val JOIN = Regex("[\\s,\\-–—]*")

    private fun norm(w: String) = w.lowercase().replace('ё', 'е')

    private fun cardinal(w: String): Int? = UNITS[w] ?: TEENS[w] ?: TENS[w] ?: HUNDREDS[w]

    private fun ordinal(w: String): Int? {
        for ((stem, v) in ORDINALS) {
            if (w.startsWith(stem) && w.substring(stem.length) in ORDINAL_ENDINGS) {
                // «пятьдесят» starts with «пят» too: only a real ending counts, checked above
                return v
            }
        }
        return null
    }

    fun digits(text: String): String {
        val tokens = TOKEN.findAll(text).map { it.value }.toList()
        val words = tokens.map { if (it[0].isLetter()) norm(it) else null }
        fun numeric(k: Int): Boolean {
            val w = words[k] ?: return false
            // «раз» counts only in a count: «раз-два», «раз, два, три»; not «ещё раз, два раза»
            if (w == "раз") {
                if (!(k + 2 < tokens.size && words[k + 1] == null && JOIN.matches(tokens[k + 1]) && words[k + 2] == "два")) return false
                return '-' in tokens[k + 1] || k + 4 < tokens.size && words[k + 3] == null && JOIN.matches(tokens[k + 3]) && words[k + 4] == "три"
            }
            return isNumberWord(w) || ordinalInDate(k, words, tokens) != null
        }
        val out = StringBuilder()
        var i = 0
        while (i < tokens.size) {
            if (!numeric(i)) { out.append(tokens[i]); i++; continue }
            // one run of number words, joined by spaces, commas or hyphens; a date's ordinal ends it
            val run = mutableListOf(i)
            while (true) {
                val k = run.last()
                if (ordinalInDate(k, words, tokens) != null && !isNumberWord(words[k]!!)) break
                if (k + 2 < tokens.size && words[k + 1] == null && JOIN.matches(tokens[k + 1]) && numeric(k + 2)) run += k + 2 else break
            }
            val numbers = numbers(run.map { words[it]!! }, run.map { ordinalInDate(it, words, tokens) })
            if (numbers == null) { out.append(tokens[i]); i++; continue }
            out.append(numbers.joinToString(", "))
            i = run.last() + 1
        }
        return out.toString()
    }

    private fun isNumberWord(w: String) = cardinal(w) != null || w in THOUSAND

    /** The ordinal of a date at `i` («пятого» before «мая»), or null. */
    private fun ordinalInDate(i: Int, words: List<String?>, tokens: List<String>): Int? {
        val w = words[i] ?: return null
        val v = ordinal(w) ?: return null
        val next = (i + 1 until words.size).firstOrNull { words[it] != null } ?: return null
        if (!tokens.subList(i + 1, next).all { it.isBlank() }) return null
        return if (words[next] in MONTHS) v else null
    }

    /**
     * The numbers of one run of words: compounds («сто двадцать пять») are one number, the rest a count. Null when the
     * run says no number («раз» or «один» alone).
     */
    private fun numbers(run: List<String>, ordinals: List<Int?>): List<Int>? {
        if (run.size == 1 && (run[0] == "раз" || run[0] in ONE)) return null
        val out = mutableListOf<Int>()
        var value = 0
        var last = 0       // the rank of the last word of the number being built: 0 none, 5 thousands
        for ((k, w) in run.withIndex()) {
            if (w in THOUSAND) {
                value = (if (last == 0) 1 else value) * 1000
                last = 5
                continue
            }
            val v = when {
                w == "раз" -> 1
                cardinal(w) == null -> ordinals[k] ?: return null
                else -> cardinal(w)!!
            }
            val rank = when { v >= 100 -> 4; v >= 20 -> 3; v >= 10 -> 2; else -> 1 }
            // «сто двадцать пять» is one number; «три четыре», «двадцать тридцать» are two
            val fits = w != "раз" && when (rank) {
                4 -> last == 5
                3, 2 -> last == 4 || last == 5
                else -> last == 3 || last == 4 || last == 5
            }
            if (!fits && last != 0) {
                out += value
                value = 0
            }
            value += v
            last = rank
        }
        if (last != 0) out += value
        return out
    }
}
