package com.markin.hebrewlive.live

/**
 * Text rules of the append-only screen, ported from the desktop's append_live.py, clause_mt.py and
 * cli.py. Each comment keeps the desktop's reason, with the recording it was found on.
 */
object LiveText {
    val CLAUSE = Regex("[.,?!…:;][\"»”)]*$")
    val SENTENCE = Regex("[.?!…][\"»”)]*$")
    val PUNCTUATION = Regex("[.,?!…:;]+")
    /** Not a dash: «— 80» starts a word group. */
    val PUNCTUATION_WORD = Regex("[.,?!…:;»\"”)\\]]+")
    val SENTENCE_END = Regex("[.?!…]")
    private val QUOTE_DOT = Regex("(?<!\\.)\\.(»+)(\\.?)$")
    const val EDGE = ".,?!…:;«»\"”()[]—–-"
    private val WORD = Regex("[\\p{L}\\p{N}_]+")
    private val NON_WORD = Regex("[^\\p{L}\\p{N}_]")

    /**
     * False for Hebrew with no word to translate: only single letters and marks («ת», «ם.»), the tail of a
     * word cut at a pause. The translator made up words for them; such a card shows its Hebrew without a
     * translation. A number alone («2») is a word.
     */
    fun hasWords(text: String) = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
        .any { w -> w.count { it.isLetter() } >= 2 || w.any { it.isDigit() } }

    /**
     * New translation words allowed when nothing heard follows (a pause, a quiet): what the Hebrew can need,
     * too few to finish the speaker's sentence for them.
     */
    fun newWordsCap(hebrewWords: Int) = 2 * hebrewWords + 2

    /** A closed card's text as context for the next one, with a sentence end. */
    fun asEnded(text: String): String {
        val t = text.trimEnd()
        return if (t.isEmpty() || SENTENCE.containsMatchIn(t)) t else t.trimEnd(',', ';', ':', '—', '–', '-', ' ') + "."
    }

    /** True when a translation has a letter or digit: an empty one gives the next card no context. */
    fun saysSomething(text: String) = text.any { it.isLetterOrDigit() }

    /** The model ended its sentence with far fewer words than the Hebrew it would cover. */
    fun endedEarly(added: List<String>, hebrewWords: Int) = hebrewWords >= 3 && 2 * added.size < hebrewWords

    /** Two words or more, one of them of three letters or a number: words the speaker said, not a fragment. */
    fun speech(text: String): Boolean {
        val words = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
        return words.size >= 2 && words.any { w -> w.count { it.isLetter() } >= 3 || w.any { it.isDigit() } }
    }

    /** A shown word that only opens something («, „, ", ( or a dash): the sentence cannot end right after it. */
    fun opening(word: String?) = !word.isNullOrEmpty() && word.none { it.isLetterOrDigit() } && word.last() in "«„\"“(—–-"

    /**
     * A closed card's translation with its «» paired; a sentence's full stop goes after its closing quote,
     * as Russian puts it («нажмите «3.».» → «нажмите «3».»).
     */
    fun balanceQuotes(input: List<String>): List<String> {
        var depth = 0
        var words = input.map { word ->
            val kept = StringBuilder()
            for (ch in word) {
                if (ch == '«') depth++
                else if (ch == '»') {
                    if (depth == 0) continue
                    depth--
                }
                kept.append(ch)
            }
            kept.toString()
        }.filter { it.isNotEmpty() }.toMutableList()
        if (depth > 0 && words.isNotEmpty()) {
            val last = words.last()
            val body = last.trimEnd('.', '?', '!', '…')
            words[words.size - 1] = body + "»".repeat(depth) + last.substring(body.length)
        }
        for (i in words.indices) {
            val word = words[i]
            val inside = QUOTE_DOT.find(word) ?: continue
            if (inside.groupValues[2].isNotEmpty() || i == words.size - 1 || words[i + 1].take(1).let { it.isNotEmpty() && it[0].isUpperCase() }) {
                words[i] = word.substring(0, inside.range.first) + inside.groupValues[1] + "."
            }
        }
        return words
    }

    /** Most consecutive copies of any phrase of 1-15 words in `text`. */
    fun repeatRun(text: String): Int {
        val words = WORD.findAll(text.lowercase()).map { it.value }.toList()
        var best = 1
        for (size in 1..minOf(15, words.size / 2)) {
            for (start in 0..words.size - size * 2) {
                val phrase = words.subList(start, start + size)
                var count = 1
                while (start + size * (count + 1) <= words.size && words.subList(start + size * count, start + size * (count + 1)) == phrase) count++
                best = maxOf(best, count)
            }
        }
        return best
    }

    /**
     * How many of the `new` words to keep when the translation (`forced` + `new`) has run into a loop: three
     * or more copies in a row of a phrase of 3-15 words, more copies than the Hebrew has. null when no loop.
     */
    fun runaway(forced: List<String>, new: List<String>, source: String): Int? {
        val words = (forced + new).map { NON_WORD.replace(it.lowercase(), "") }
        var first: Pair<Int, Int>? = null
        for (size in 3..minOf(15, words.size / 3)) {
            for (start in 0..words.size - 3 * size) {
                val phrase = words.subList(start, start + size)
                if (phrase.any { it.isNotEmpty() } && phrase == words.subList(start + size, start + 2 * size) &&
                    phrase == words.subList(start + 2 * size, start + 3 * size)) {
                    if (first == null || start + size < first.first + first.second) first = start to size
                    break
                }
            }
        }
        val (start, size) = first ?: return null
        var copies = 1
        while (start + size * (copies + 1) <= words.size && words.subList(start + size * copies, start + size * (copies + 1)) == words.subList(start, start + size)) copies++
        if (copies <= repeatRun(source)) return null
        return maxOf(0, start + size - forced.size)
    }

    /** The numbers (figures or words) and days named in these translation words. */
    private fun facts(words: List<String>, language: String): List<String> {
        val found = mutableListOf<String>()
        for (word in words) {
            val bare = word.trim { it in EDGE }.lowercase()
            val number = NumberGuard.classify(bare, language)
            val days = WeekdayGuard.russianDays(bare)
            if (bare.any { it.isDigit() } || bare in WeekdayGuard.RELATIVE) found += bare
            else if (number != null) found += number.second.toString()
            else if (days.isNotEmpty()) found += days[0].day
        }
        return found.sorted()
    }

    private fun days(words: List<String>) =
        words.any { w -> w.trim { it in EDGE }.lowercase() in WeekdayGuard.RELATIVE || WeekdayGuard.russianDays(w).isNotEmpty() }

    /**
     * The words of `again` that changed where a number or a day is named, with `context` words around them;
     * "" when the numbers and days are the same. Several places are joined with «… ».
     */
    fun changedPiece(shown: String, again: String, language: String = "ru", context: Int = 2): String {
        val a = shown.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val b = again.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val ka = a.map { w -> w.trim { it in EDGE }.lowercase() }
        val kb = b.map { w -> w.trim { it in EDGE }.lowercase() }
        val spans = mutableListOf<IntArray>()
        for (op in Difflib.opcodes(ka, kb)) {
            val (tag, i1, i2, j1, j2) = op
            if (tag == "equal" || facts(a.subList(i1, i2), language) == facts(b.subList(j1, j2), language)) continue
            if (i1 == i2 && i2 == a.size && b.subList(j1, j2).none { w -> w.any { it.isDigit() } } && !days(b.subList(j1, j2))) continue
            val start = maxOf(0, j1 - context)
            val end = minOf(b.size, j2 + context)
            if (spans.isNotEmpty() && start <= spans.last()[1] + 1) spans.last()[1] = maxOf(spans.last()[1], end)
            else spans += intArrayOf(start, end)
        }
        val pieces = spans.map { (start, end) ->
            (if (start > 0) "… " else "") + b.subList(start, end).joinToString(" ") + (if (end < b.size) " …" else "")
        }
        return pieces.joinToString(" ").replace("… …", "…")
    }
}

/** Python's difflib.SequenceMatcher(None, a, b, autojunk=False).get_opcodes(), for word lists. */
object Difflib {
    data class Op(val tag: String, val i1: Int, val i2: Int, val j1: Int, val j2: Int)

    private fun longest(a: List<String>, b2j: Map<String, List<Int>>, alo: Int, ahi: Int, blo: Int, bhi: Int): Triple<Int, Int, Int> {
        var besti = alo
        var bestj = blo
        var bestsize = 0
        var j2len = HashMap<Int, Int>()
        for (i in alo until ahi) {
            val next = HashMap<Int, Int>()
            for (j in b2j[a[i]] ?: emptyList()) {
                if (j < blo) continue
                if (j >= bhi) break
                val k = (j2len[j - 1] ?: 0) + 1
                next[j] = k
                if (k > bestsize) {
                    besti = i - k + 1; bestj = j - k + 1; bestsize = k
                }
            }
            j2len = next
        }
        return Triple(besti, bestj, bestsize)
    }

    fun opcodes(a: List<String>, b: List<String>): List<Op> {
        val b2j = HashMap<String, MutableList<Int>>()
        for ((j, x) in b.withIndex()) b2j.getOrPut(x) { mutableListOf() }.add(j)
        val queue = ArrayDeque<IntArray>()
        queue.add(intArrayOf(0, a.size, 0, b.size))
        val blocks = mutableListOf<Triple<Int, Int, Int>>()
        while (queue.isNotEmpty()) {
            val (alo, ahi, blo, bhi) = queue.removeLast()
            val (i, j, k) = longest(a, b2j, alo, ahi, blo, bhi)
            if (k > 0) {
                blocks += Triple(i, j, k)
                if (alo < i && blo < j) queue.add(intArrayOf(alo, i, blo, j))
                if (i + k < ahi && j + k < bhi) queue.add(intArrayOf(i + k, ahi, j + k, bhi))
            }
        }
        blocks.sortWith(compareBy({ it.first }, { it.second }, { it.third }))
        val collapsed = mutableListOf<Triple<Int, Int, Int>>()
        var i1 = 0; var j1 = 0; var k1 = 0
        for ((i2, j2, k2) in blocks) {
            if (i1 + k1 == i2 && j1 + k1 == j2) k1 += k2
            else {
                if (k1 > 0) collapsed += Triple(i1, j1, k1)
                i1 = i2; j1 = j2; k1 = k2
            }
        }
        if (k1 > 0) collapsed += Triple(i1, j1, k1)
        collapsed += Triple(a.size, b.size, 0)
        val ops = mutableListOf<Op>()
        var i = 0
        var j = 0
        for ((ai, bj, size) in collapsed) {
            val tag = when {
                i < ai && j < bj -> "replace"
                i < ai -> "delete"
                j < bj -> "insert"
                else -> ""
            }
            if (tag.isNotEmpty()) ops += Op(tag, i, ai, j, bj)
            i = ai + size
            j = bj + size
            if (size > 0) ops += Op("equal", ai, i, bj, j)
        }
        return ops
    }
}
