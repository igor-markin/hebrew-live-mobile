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

    /** Hebrew letters: a translation into Russian has none. */
    private val HEBREW = Regex("[\\u0590-\\u05FF]")
    fun hasHebrew(text: String) = HEBREW.containsMatchIn(text)

    /** Two translations that differ only in case, spaces and marks around the words. */
    fun sameText(a: String, b: String): Boolean {
        fun norm(t: String) = t.lowercase().split(Regex("\\s+")).map { it.trim { c -> c in EDGE } }.filter { it.isNotEmpty() }
        return norm(a) == norm(b)
    }

    /**
     * «מכבי דנט שלום, …»: a name and then שלום at the start of a phrase is a greeting («"Маккаби Дент",
     * здравствуйте»), not part of the name («Шломо»). A comma before it says so to the translator (both models,
     * Maccabi call 28.11). Only within the first [GREETING_AT] words and when the word before has no mark.
     */
    /**
     * The recognizer's known slips in names, fixed for the translator, word for word (the count of words stays):
     * «מכבי פעם» for «מכבי פארם» (Pixel 28.11); «מכבי בן» before the greeting and «מכבי דנד» for «מכבי דנט»
     * (calls 27–28.11, «Маккаби Бен-Шалом»), «מכבי בידנט» («Маккаби Бидентан»). The Maccabi Dent menu, three calls
     * on the Pixel 29.11: «וביטול תואר» for «וביטול תור», «בתורין» for «בתורים», «לניתוף שיחות» for «לניתוב שיחות».
     */
    private val HEARD_AS = listOf(
        Regex("(?<=(?:^|\\s)[ובלמהשכ]{0,2})מכבי פעם(?!\\p{L})") to "מכבי פארם",
        Regex("(?<=(?:^|\\s)[ובלמהשכ]{0,2})מכבי בן(?=,?\\s+שלום(?!\\p{L}))") to "מכבי דנט",
        Regex("(?<=(?:^|\\s)[ובלמהשכ]{0,2})מכבי בן-(?=שלום(?!\\p{L}))") to "מכבי דנט-",
        Regex("(?<=(?:^|\\s)[ובלמהשכ]{0,2})מכבי דנד(?!\\p{L})") to "מכבי דנט",
        Regex("(?<=(?:^|\\s)[ובלמהשכ]{0,2})מכבי בידנט(?!\\p{L})") to "מכבי דנט",
        Regex("(?<=ביטול\\s)תואר(?!\\p{L})") to "תור",
        // the call of 08.12 15:28: «להשמעה וביטול מועד תואר קיים» (a degree) → «играть и отменять существующий титул»
        Regex("(?<=מועד\\s)תואר(?!\\p{L})") to "תור",
        Regex("(?<=(?:^|\\s))בתורין(?!\\p{L})") to "בתורים",
        Regex("(?<=(?:^|\\s))לניתוף(?=\\s+שיחות(?!\\p{L}))") to "לניתוב",
        // the call of 08.12 16:05: «מערכת לניתוף פסיחות» → «система автоматного выключателя»
        Regex("(?<=(?:^|\\s))לניתו[ףב] פסיחות(?!\\p{L})") to "לניתוב שיחות",
        // call *6300, 30.11: «מכבי דן שלום», «מכבי דהיית שלום», «בימין א' עד ה'» (on the right), «הקישו חמיש»
        Regex("(?<=(?:^|\\s)[ובלמהשכ]{0,2})מכבי (?:דן|דהיית)(?=,?\\s+שלום(?!\\p{L}))") to "מכבי דנט",
        Regex("(?<=(?:^|\\s))בימין(?=\\s+[א-ו]['׳’](?!\\p{L}))") to "בימים",
        Regex("(?<=(?:^|\\s)[ו]?)חמיש(?!\\p{L})") to "חמש",
        // Maccabi Dent, Pixel 06.12 18:47 (0.25.1): «בנושא אורתודנטי» went he→en as «Orthodox» → «православному»;
        // spelled right it is «orthodontic» → «ортодонтскому» (the journal's mt_he_check of 0.25.0)
        Regex("(?<=(?:^|\\s)[ובלמהשכ]{0,2})אורתודנטי(?!\\p{L})") to "אורתודונטי",
        // Maccabi Dent's menu item 7 as recognized (0.25.2, Igor's yes 06.12): then the term of [Terms]
        Regex("(?<=(?:^|\\s)[ובלמהשכ]{0,2})אורתודנטיה(?!\\p{L})") to "אורתודונטיה",
        // The log review of 07.12 (Maccabi Dent, Pixel 06.12), П6–П11 and П13–П15, Igor's yes 07.12: these exact
        // forms only; some change the count of words (the translator's text only, the shown Hebrew stays).
        // «צפייה בטורין» → «просмотр колонки»
        Regex("(?<=(?:^|\\s))בטורין(?!\\p{L})") to "בתורים",
        // «למיתוף שיחות» → «Для разговорной упрямой»
        Regex("(?<=(?:^|\\s))למיתוף(?!\\p{L})") to "לניתוב",
        // «רשת מרתעות השיניים» → «стоматологический скидка»
        Regex("(?<=(?:^|\\s))מרתעות השיניים(?!\\p{L})") to "מרפאות השיניים",
        // «ברוכים הבאים למכבידנט» → «в Machbdinet»; «…למכבי בידיהם» → «в их руки»
        Regex("(?<=(?:^|\\s))למכבידנט(?!\\p{L})") to "למכבי דנט",
        Regex("(?<=(?:^|\\s))ברוכים הבאים למכבי בידיהם(?!\\p{L})") to "ברוכים הבאים למכבי דנט",
        // «מבית מכאדי שירותי בריאות» → «Mahadi Health Services»; «מכדי שורטי בריאות» → «Too Shorty Health»
        Regex("(?<=(?:^|\\s)[ובלמהשכ]{0,2})(?:מכאדי שירותי|מכדי שורטי) בריאות(?!\\p{L})") to "מכבי שירותי בריאות",
        // «הצטרפות ענק, טורים» → «огромное присоединение, колонки»
        Regex("(?<=(?:^|\\s))הצטרפות ענק, טורים(?!\\p{L})") to "הצטרפות לרשימת המתנה, צפייה בתורים",
        // «רוצים לחנות מענות לי להתנצל» → «хранить мучи меня, чтобы извиниться»
        Regex("(?<=(?:^|\\s))לחנות מענות לי להתנצל(?!\\p{L})") to "לחסוך זמן בלי להמתין על הקו",
        // «תוכלו לבצעות במיקוד» → «выполнить фокус»
        Regex("(?<=(?:^|\\s))לבצעות במיקוד(?!\\p{L})") to "לבצע מגוון פעולות במהירות",
        // «בלי להמתין אל הקו» → «не дожимая очереди»
        Regex("(?<=(?:^|\\s))להמתין אל הקו(?!\\p{L})") to "להמתין על הקו",
        // П28 (Igor's yes 07.12): «רוצים לחסות זמן» → «Хотите пропахнуть время» (0.27.0, mt_ab)
        Regex("(?<=(?:^|\\s))לחסות זמן(?!\\p{L})") to "לחסוך זמן",
    )

    fun heardFix(text: String): String = HEARD_AS.fold(text) { t, (re, to) -> re.replace(t, to) }

    /** Words the small model writes for a greeting שלום: «мир», and the Kazakh «сәлем» / «салем» of the final pass;
     *  «привет» and the noun «приветствие» (call *6300, 30.11: «Маккабидент, привет», «Приветствие и добро пожаловать»). */
    private val PEACE = Regex("^(?:[Мм]ир|[Сс][әа]л[еэа]м|[Пп]ривет|[Пп]риветствие)(\\p{P}*)$")
    private val GOOD = Regex("^[Дд]о$")
    private val BYE = Regex("^свидания(\\p{P}*)$")
    /** Hebrew that does say goodbye: then «до свидания» is right. */
    private val FAREWELL = Regex("(?<![\\p{L}])[ול]?(?:להתראות|ביי)(?![\\p{L}])")

    /**
     * «מכבי שלום, אני איה» is a greeting, but the small model writes «Maccabi, мир» even after the comma (Pixel
     * 28.11), and on 0.16.2 «Маккаби, до свидания, я Ая» live and «Маккаби, Сәлем, это Я» in the final pass
     * (call 29.11 12:27). When the Hebrew greets within its first words, the first of these becomes «здравствуйте».
     */
    fun greetingWords(hebrew: String, words: List<String>): List<String> {
        val he = hebrew.split(' ')
        val at = he.indexOfFirst { it.trim { c -> c in EDGE } == "שלום" }
        if (at < 0 || at > GREETING_AT) return words
        val peace = words.indexOfFirst { PEACE.matches(it) }
        val bye = if (FAREWELL.containsMatchIn(hebrew)) -1
            else (0 until words.size - 1).firstOrNull { GOOD.matches(words[it]) && BYE.matches(words[it + 1]) } ?: -1
        val i = listOf(peace, bye).filter { it >= 0 }.minOrNull() ?: return words
        val capital = i == 0 || SENTENCE.containsMatchIn(words[i - 1])
        val first = if (capital) "Здравствуйте" else "здравствуйте"
        val out = words.toMutableList()
        if (i == bye) {
            out[i] = first + BYE.matchEntire(words[i + 1])!!.groupValues[1]
            out.removeAt(i + 1)
        } else out[i] = first + PEACE.matchEntire(words[i])!!.groupValues[1]
        return out
    }

    fun greetingComma(text: String): String {
        val words = text.split(' ')
        val at = words.indexOfFirst { it.trimEnd(*EDGE.toCharArray()) == "שלום" }
        if (at < 1 || at > GREETING_AT) return text
        val before = words[at - 1]
        if (before.isEmpty() || before.last() in EDGE) return text
        return words.mapIndexed { i, w -> if (i == at - 1) "$w," else w }.joinToString(" ")
    }
    const val GREETING_AT = 4
    /** The model talking about the task instead of translating (journal 20261127-195725, E2B on a broken word). */
    private val META = Regex(
        "(?iu)(уточните,?\\s+пожалуйста,?\\s+что|что\\s+именно\\s+(вы\\s+)?(хотите|нужно)\\s+перевести|переводится\\s+как|" +
            "фраза\\s*[\"«„]|\\(\\s*уточнение|не\\s+могу\\s+перевести|пожалуйста,\\s+предоставьте)")

    /**
     * How many of the `new` words to keep when they stop being a translation: a word with Hebrew letters, or the
     * model's words about the task («Уточните, пожалуйста, что именно вы хотите перевести», «… переводится как»).
     * null when all are kept. A meta phrase the `forced` words already hold is not looked at again.
     */
    fun meta(forced: List<String>, new: List<String>, hebrewOk: Boolean = false): Int? {
        val hebrew = if (hebrewOk) null else new.indexOfFirst { HEBREW.containsMatchIn(it) }.takeIf { it >= 0 }
        val shown = forced.joinToString(" ")
        val whole = if (shown.isEmpty()) new.joinToString(" ") else (listOf(shown) + new).joinToString(" ")
        val skip = if (shown.isEmpty()) 0 else shown.length + 1
        val found = META.findAll(whole).map { it.range.first }.firstOrNull { it >= skip - 1 }
        val said = found?.let { at -> maxOf(0, whole.substring(skip.coerceAtMost(at), at).split(' ').count { it.isNotEmpty() }) }
        return listOfNotNull(hebrew, said).minOrNull()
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
    /** Hebrew digit words, the recognizer's clipped forms too («לוש», «מונה» when the start was lost). */
    private val DIGIT_WORDS: Map<String, Char> = buildMap {
        listOf("אפס", "אחד אחת", "שתיים שניים שתים שנים", "שלוש שלושה לוש", "ארבע ארבעה", "חמש חמישה חמיש",
            "שש שישה", "שבע שבעה", "שמונה מונה", "תשע תשעה").forEachIndexed { v, ws -> for (w in ws.split(" ")) put(w, '0' + v) }
    }

    /**
     * A card that is only digit words, three or more («שלוש ארבע, שש, שמונה…»): the same digits, with the Hebrew's
     * commas, for the screen. Null when any word is not a digit: such text goes to the model.
     */
    fun dictatedDigits(text: String): String? {
        val tokens = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.size < 3) return null
        val out = mutableListOf<String>()
        for (t in tokens) {
            val core = t.trim { !it.isLetter() }
            val d = DIGIT_WORDS[core] ?: return null
            val tail = t.substring(t.indexOf(core) + core.length).filter { it == ',' || it == '.' || it == '?' }
            out += d + tail
        }
        return out.joinToString(" ")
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
