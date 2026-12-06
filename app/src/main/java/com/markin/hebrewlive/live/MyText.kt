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

    /** «можно завтра в десять» → «Можно завтра в десять?»; «я приду завтра» → «Я приду завтра.» */
    fun sentence(heard: String): String {
        val words = heard.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return ""
        val text = words.joinToString(" ")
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

    /** «גברתי,», «אדוני,», «גברת,» at the start, with its comma, colon or full stop. */
    private val LABEL = Regex("^(?:גברתי|אדוני|גברת)\\s*[,:.]?\\s*")
}
