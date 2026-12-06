package com.markin.hebrewlive.live

/**
 * My own Russian phrase on its way into Hebrew (0.22, [com.markin.hebrewlive.MyVoice]).
 *
 * Vosk writes lowercase words without punctuation; the translator reads a sentence better, and a question has to stay a
 * question in Hebrew. The other side's gender (Igor 06.12 12:58: «перевод должен учитывать с кем я говорю: с женщиной
 * или мужчиной») goes in as a label in front of the English, as in Moryossef et al. 2019 («Filling Gender & Number Gaps
 * in Neural Machine Translation with Black-box Context Injection», English to Hebrew): «I told her: …» makes the
 * translator write «you» to a woman; the Hebrew of the label is cut off after.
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

    /** The English label in front of a phrase said to one person of `gender` ("m", "f"). */
    fun label(gender: String): String = if (gender == "f") "I told her: " else "I told him: "

    /**
     * The Hebrew of the phrase without the label's translation («אמרתי לה: …», "I told her"), or null when the label
     * cannot be found: the caller then translates without it.
     */
    fun cutLabel(hebrew: String): String? {
        val t = hebrew.trim()
        val m = LABEL.find(t) ?: return null
        return t.substring(m.range.last + 1).trim().ifEmpty { null }
    }

    /** «אמרתי לה:», «אמרתי לו:», «סיפרתי לה:», «אמרתי לה ש»: the label at the start, up to its colon or «ש». */
    private val LABEL = Regex("^[\"'״]?(?:אמרתי|סיפרתי|אמרתי ל(?:ה|ו)|אני אמרתי)[^:]{0,12}?(?:\\s*:|\\s+ש(?=\\S))")
}
