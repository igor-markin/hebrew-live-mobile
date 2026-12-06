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

    /** «גברתי,», «אדוני,», «גברת,» at the start, with its comma, colon or full stop. */
    private val LABEL = Regex("^(?:גברתי|אדוני|גברת)\\s*[,:.]?\\s*")
}
