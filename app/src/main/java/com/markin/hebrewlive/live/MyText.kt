package com.markin.hebrewlive.live

/**
 * My own Russian phrase on its way into Hebrew (0.22, [com.markin.hebrewlive.MyVoice]).
 *
 * Vosk writes lowercase words without punctuation; the translator reads a sentence better, and a question has to stay a
 * question in Hebrew.
 *
 * The other side's gender (Igor 06.12 12:58: «перевод должен учитывать с кем я говорю: с женщиной или мужчиной») goes
 * in as an address in front of the English, after Moryossef et al. 2019 («Filling Gender & Number Gaps in Neural
 * Machine Translation with Black-box Context Injection», English to Hebrew). Measured 06.12 on the phone's tiny en→he
 * model (host build of the same bridge, 12 phrases): their «I told her:» changed nothing (every «you» stayed «אתה»);
 * «Madam,» gave the feminine in all 10 phrases that have a gender, «Sir,» the masculine in all; without a word the model
 * chose by chance («את בטוחה» for «Are you sure»). The Hebrew of the address is cut off after.
 */
object MyText {
    private val QUESTION_STARTS = setOf(
        "что", "чего", "чем", "где", "куда", "откуда", "когда", "как", "какой", "какая", "какое", "какие", "каким",
        "какую", "каких", "почему", "зачем", "сколько", "кто", "кого", "кому", "чей", "чья", "чьё", "чьи", "можно",
        "можете", "можешь", "разве", "неужели", "правда",
    )

    /**
     * What Vosk writes for my words (the log review of 07.12, П22, Igor's yes 07.12; Pixel 06.12): «живу в кормиэле»
     * (→ «בעבודת מאכילה», "in the work of feeding"), «на ибрите», «на иварите». These exact forms only.
     */
    private val VOSK_AS = listOf(
        Regex("(?<![\\p{L}])[кК][оа]рмиэле(?![\\p{L}])") to "Кармиэле",
        Regex("(?<![\\p{L}])(?:ибрите|иварите)(?![\\p{L}])") to "иврите",
    )

    /**
     * П26 (Igor's yes 07.12): Vosk's «алло оль как дела» went as «שלום אוליה זה כמוך» ("hello Olya, it's like you",
     * 0.27.0); the greeting and the name set apart by commas.
     */
    private val HELLO_OLYA = Regex("^([Аа]лло|[Пп]ривет) оль(?![\\p{L}])")

    /** `heard` with [VOSK_AS] fixed. */
    fun voskFix(heard: String): String = HELLO_OLYA.replace(VOSK_AS.fold(heard.trim()) { t, (re, to) -> re.replace(t, to) }) { m ->
        m.groupValues[1].replaceFirstChar { it.uppercase() } + ", Оля,"
    }

    /** «можно завтра в десять» → «Можно завтра в десять?»; «я приду завтра» → «Я приду завтра.» */
    fun sentence(heard: String): String {
        val words = voskFix(heard).trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return ""
        val text = words.joinToString(" ").trimEnd(',')
        val question = words.first().lowercase() in QUESTION_STARTS || words.drop(1).take(3).any { it.lowercase() == "ли" }
        val end = if (text.last() in ".?!") "" else if (question) "?" else "."
        return text.replaceFirstChar { it.uppercase() } + end
    }

    /** The English address in front of a phrase said to one person of `gender` ("f"; else a man, Hebrew's default). */
    fun label(gender: String?): String = if (gender == "f") "Madam, " else "Sir, "

    /**
     * The Hebrew of the phrase without the address («גברתי, …» "madam", «אדוני, …» "sir"), or null when it is not
     * there: the caller then translates without it.
     */
    fun cutLabel(hebrew: String): String? {
        val m = LABEL.find(hebrew.trim()) ?: return null
        return hebrew.trim().substring(m.range.last + 1).trim().ifEmpty { null }
    }

    /**
     * What «Madam,» leaves masculine in a long sentence (Pixel 06.12 13:42: «אני יכול לדבר רוסית ואתה תשמע הכל בעברית»,
     * "I can speak Russian and you will hear everything in Hebrew"): «אתה» ("you", m.) becomes «את», and the verb or
     * adjective right after it the feminine: the present from [PRESENT], the future «תשמע» → «תשמעי», «תחכה» → «תחכי».
     * Only for a woman; my own forms («אני יכול») stay.
     */
    fun feminine(hebrew: String): String {
        val words = hebrew.split(' ').toMutableList()
        var i = 0
        while (i < words.size) {
            val (lead, core, tail) = parts(words[i])
            val prefix = YOU_PREFIXES.firstOrNull { core == it + "אתה" }
            if (prefix != null) {
                words[i] = lead + prefix + "את" + tail
                var j = i + 1
                while (j < words.size && j <= i + 3) {
                    val (l, c, t) = parts(words[j])
                    if (c in SKIP) { j++; continue }
                    val fem = PRESENT[c] ?: future(c)
                    if (fem != null) words[j] = l + fem + t
                    break
                }
            }
            i++
        }
        return words.joinToString(" ")
    }

    /** The second person future «תשמע» → «תשמעי», «תחכה» → «תחכי»; null for anything else. */
    private fun future(word: String): String? {
        if (word.length < 3 || word.first() != 'ת' || word.last() in "יוםןת" || word in NOT_FUTURE) return null
        return if (word.last() == 'ה') word.dropLast(1) + "י" else word + "י"
    }

    /** (punctuation before, the word, punctuation after). */
    private fun parts(token: String): Triple<String, String, String> {
        val start = token.indexOfFirst { it.isLetter() }.takeIf { it >= 0 } ?: return Triple(token, "", "")
        val end = token.indexOfLast { it.isLetter() }
        return Triple(token.substring(0, start), token.substring(start, end + 1), token.substring(end + 1))
    }

    private val NOT_FUTURE = setOf("תמיד", "תודה", "תוך", "תחת", "תור", "תוכנית", "תשובה", "תחנה", "תקופה", "תמונה")
    private val YOU_PREFIXES = listOf("", "ו", "ש", "כש", "וכש", "שכש")
    /** Words between «את» and its verb: «את לא יכולה», «את גם יודעת». */
    private val SKIP = setOf("לא", "גם", "כבר", "עדיין", "פשוט", "באמת", "ממש", "רק", "עוד", "אפילו", "בטח", "גברתי")
    /** The present, masculine → feminine. */
    private val PRESENT = mapOf(
        "יכול" to "יכולה", "צריך" to "צריכה", "רוצה" to "רוצה", "יודע" to "יודעת", "מבין" to "מבינה", "בטוח" to "בטוחה",
        "צודק" to "צודקת", "מוכן" to "מוכנה", "שומע" to "שומעת", "רואה" to "רואה", "חושב" to "חושבת", "זוכר" to "זוכרת",
        "עובד" to "עובדת", "גר" to "גרה", "מדבר" to "מדברת", "מקבל" to "מקבלת", "שמח" to "שמחה", "עסוק" to "עסוקה",
        "פנוי" to "פנויה", "מעוניין" to "מעוניינת", "מסכים" to "מסכימה", "מכיר" to "מכירה", "אוהב" to "אוהבת",
        "הולך" to "הולכת", "בא" to "באה", "נמצא" to "נמצאת", "חוזר" to "חוזרת", "מתקשר" to "מתקשרת", "שואל" to "שואלת",
        "מחכה" to "מחכה", "עושה" to "עושה", "מרגיש" to "מרגישה", "יכל" to "יכלה",
    )

    /**
     * Names the translator gets wrong in my Russian (П22, Igor's yes 07.12; Pixel 06.12: «Алло оль» → «שלום הוא», «Оля» →
     * «אוליה», «אוהלה», «אולה»; «Кармиэль» → «מאכילה»): each goes through the translator as a number mark, as [Terms] does.
     */
    private val NAMES = listOf(
        Regex("(?<![\\p{L}])[Оо]л(?:я|ь)(?![\\p{L}])") to "אוליה",
    )

    /**
     * П29 (Igor's yes 07.12): «Кармиэль» goes without a mark (the number mark made «в Кармиэле» «בשנת כרמיאל», "in the year
     * Karmiel", 0.27.0); the translator then writes it with «ק» («בקרמיאל», 0.27.1's measurement), set right after it.
     */
    private val KARMIEL = Regex("(?<![\\p{L}])([בלמ]?)קרמיאל(?![\\p{L}])")

    /** «קרמיאל», «בקרמיאל», «לקרמיאל», «מקרמיאל» → with «כ». */
    fun spelling(hebrew: String): String = KARMIEL.replace(hebrew) { m -> m.groupValues[1] + "כרמיאל" }

    /** Off: names go to the translator as they are (the measurement of marks, 07.12). */
    @Volatile var namesEnabled = true

    /** My Russian with its [NAMES] as marks, and the Hebrew of each mark in order. */
    fun markNames(ru: String): Pair<String, List<String>> {
        if (!namesEnabled) return ru to emptyList()
        val he = mutableListOf<String>()
        var out = ru
        for ((re, name) in NAMES) out = re.replace(out) { he += name; Terms.markOf(he.size - 1) }
        return out to he
    }

    /** The Hebrew with each mark as its name, the prefix joined («ב-9301» → «בכרמיאל»); null when a mark is lost. */
    fun unmarkNames(he: String, names: List<String>): String? {
        var s = Terms.unmark(he, names) ?: return null
        for (n in names.toSet()) s = Regex("(?<![\\p{L}])([ובלמהשכ]{1,2})[-־]" + n).replace(s, "$1$n")
        return s
    }

    /**
     * I speak of myself as a man (П23, Igor's yes 07.12): «Madam,» in front made my «Должен был сказать» «הייתי צריכה»
     * (Pixel 06.12 16:57). After «אני» or «הייתי», a feminine form of [PRESENT] becomes masculine again.
     */
    fun masculineMe(hebrew: String): String = meAs(hebrew, MASCULINE)

    /**
     * The same for a woman speaking (Igor 10.12: «я говорю как мужчина, она как женщина»; Olya speaks through the app
     * too): after «אני» or «הייתי», a masculine form of [PRESENT] becomes feminine («אני יכול» → «אני יכולה»).
     */
    fun feminineMe(hebrew: String): String = meAs(hebrew, PRESENT)

    /** My own forms for the speaker of `gender` ("f" a woman; else a man). */
    fun me(hebrew: String, gender: String?): String = if (gender == "f") feminineMe(hebrew) else masculineMe(hebrew)

    private fun meAs(hebrew: String, forms: Map<String, String>): String {
        val words = hebrew.split(' ').toMutableList()
        for (i in words.indices) {
            if (parts(words[i]).second !in ME) continue
            var j = i + 1
            while (j < words.size && j <= i + 3) {
                val (l, c, t) = parts(words[j])
                if (c in SKIP) { j++; continue }
                (forms[c] ?: if (forms === MASCULINE) masculine(c) else null)?.let { words[j] = l + it + t }
                break
            }
        }
        return words.joinToString(" ")
    }

    /**
     * A feminine present not in [PRESENT], made masculine by its shape (10.12 12:48: «как мне соединиться с оператором»
     * went out as «איך אני מתחברת»): «מתחברת», «מצטערת» → without «ת»; «מסבירה», «מבינה» → without «ה»; «כותבת»,
     * «יושבת» → without «ת». Null when the word has none of these shapes.
     */
    private fun masculine(w: String): String? = when {
        // «ממשפחת כהן» («from the Cohen family») is «מ» + a noun, not a verb
        w.length >= 5 && w.startsWith("מ") && !w.startsWith("ממ") && w.endsWith("ת") -> final(w.dropLast(1))
        w.length >= 5 && w.startsWith("מ") && w.endsWith("ה") && w[w.length - 3] == 'י' -> final(w.dropLast(1))
        w.length == 5 && w[1] == 'ו' && w.endsWith("ת") -> final(w.dropLast(1))
        else -> null
    }

    /** The last letter in its final form: «משלמ» → «משלם», «מזמינ» → «מזמין». */
    private fun final(w: String): String = w.dropLast(1) + (FINALS[w.last()] ?: w.last())
    private val FINALS = mapOf('מ' to 'ם', 'נ' to 'ן', 'צ' to 'ץ', 'פ' to 'ף', 'כ' to 'ך')

    private val ME = setOf("אני", "ואני", "שאני", "הייתי", "והייתי", "שהייתי")
    private val MASCULINE: Map<String, String> by lazy { PRESENT.entries.filter { it.key != it.value }.associate { it.value to it.key } }

    /** «גברתי,», «אדוני,», «גברת,» at the start, with its comma, colon or full stop. */
    private val LABEL = Regex("^(?:גברתי|אדוני|גברת)\\s*[,:.]?\\s*")
}
