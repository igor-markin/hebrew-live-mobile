package com.markin.hebrewlive.blue

import java.text.Normalizer

/**
 * The text side of BlueTTS (0.23, Igor 06.12: «клонировать мой голос и делать озвучку моим голосом», «без цены, только
 * локально»), ported from maxmelichov/BlueTTS (MIT) `src/blue_onnx/ipa_text.py` and the Hebrew numbers of
 * `text_norm.py`: what the model reads is `<he>` + the normalised IPA + `</he>`, one id per character of `vocab.json`.
 */
object BlueText {
    private val EMOJI = Regex(
        "[\\x{1f600}-\\x{1f64f}\\x{1f300}-\\x{1f5ff}\\x{1f680}-\\x{1f6ff}\\x{1f700}-\\x{1f77f}\\x{1f780}-\\x{1f7ff}" +
            "\\x{1f800}-\\x{1f8ff}\\x{1f900}-\\x{1f9ff}\\x{1fa00}-\\x{1fa6f}\\x{1fa70}-\\x{1faff}☀-⛿✀-➿" +
            "\\x{1f1e6}-\\x{1f1ff}]+"
    )
    private val AFFRICATES = listOf(
        // Python's \w is Unicode's; Android's ICU refuses Java's (?U), so the word characters are spelled out (0.23.2).
        Regex("t͡s|t͡s|ts(?=[^\\p{L}\\p{M}\\p{Nd}\\p{Pc}]|$)", RegexOption.IGNORE_CASE) to "ʦ",
        Regex("t͡ʃ|t͡ʃ|tʃ", RegexOption.IGNORE_CASE) to "ʧ",
        Regex("d͡ʒ|d͡ʒ|dʒ", RegexOption.IGNORE_CASE) to "ʤ",
        Regex("d͡z|d͡z|dz", RegexOption.IGNORE_CASE) to "ʣ",
    )
    private val REPLACE = listOf(
        "“" to "\"", "”" to "\"", "‘" to "'", "’" to "'", "´" to "'", "`" to "'",
        "–" to "-", "‑" to "-", "—" to "-", "_" to " ", "[" to " ", "]" to " ", "|" to " ", "^" to " ", "$" to " ",
    )
    private val TERMINAL = Regex("[.!?;:,'\"')\\]}…。\\\\』】〉》›»]$")
    private val TAG = Regex("</?\\w+>")
    private val PUNCT = listOf(",", ".", "!", "?", ";", ":", "'")

    /** `normalize_ipa`: the model's view of a G2P output. Hebrew: r→ʁ, g→ɡ and /ts/ spelled «ts». */
    fun normalizeIpa(source: String, lang: String, finalPeriod: Boolean = true): String {
        var text = Normalizer.normalize(source.trim(), Normalizer.Form.NFD)
        text = EMOJI.replace(text, "")
        for ((k, v) in REPLACE) text = text.replace(k, v)
        text = text.replace(Regex("[♥☆♡©]"), "")
        for (p in PUNCT) text = text.replace(" $p", p)
        for (q in listOf("\"\"", "''", "``")) while (q in text) text = text.replace(q, q.substring(0, 1))
        if (lang == "he") text = text.replace("r", "ʁ").replace("g", "ɡ")
        for ((pat, lig) in AFFRICATES) text = pat.replace(text, lig)
        if (lang == "he") text = text.replace("ʦ", "ts")
        text = text.replace(Regex("\\s+"), " ").trim()
        if (finalPeriod && !TERMINAL.containsMatchIn(text)) text += "."
        return text
    }

    /** `encode_tagged`: ids of `<lang>` + normalised IPA + `</lang>`; an unknown symbol is `padId`. */
    fun encodeTagged(ipa: String, lang: String, charToId: Map<String, Int>, padId: Int, open: String = "<", close: String = ">", slash: String = "/"): IntArray {
        val text = normalizeIpa(TAG.replace(ipa, ""), lang)
        val code = lang.lowercase().split("-")[0].filter { it in 'a'..'z' }
        val out = ArrayList<Int>()
        out += charToId.getValue(open); code.forEach { out += charToId.getValue(it.toString()) }; out += charToId.getValue(close)
        text.codePoints().forEach { out += charToId[String(Character.toChars(it))] ?: padId }
        out += charToId.getValue(open); out += charToId.getValue(slash); code.forEach { out += charToId.getValue(it.toString()) }
        out += charToId.getValue(close)
        return out.toIntArray()
    }

    /** What a chunk costs in ids, its tags included (`tagged_len`). */
    fun taggedLen(ipa: String, lang: String): Int = normalizeIpa(TAG.replace(ipa, ""), lang).codePointCount() + 2 * lang.length + 5

    private fun String.codePointCount(): Int = codePointCount(0, length)

    // ---------------------------------------------------------------- numbers in Hebrew

    private val ONES = listOf("אפס", "אחת", "שתיים", "שלוש", "ארבע", "חמש", "שש", "שבע", "שמונה", "תשע")
    private val TEENS = listOf("עשר", "אחת עשרה", "שתים עשרה", "שלוש עשרה", "ארבע עשרה", "חמש עשרה", "שש עשרה", "שבע עשרה", "שמונה עשרה", "תשע עשרה")
    private val TENS = listOf("", "", "עשרים", "שלושים", "ארבעים", "חמישים", "שישים", "שבעים", "שמונים", "תשעים")
    private val HUNDREDS = listOf("", "מאה", "מאתיים", "שלוש מאות", "ארבע מאות", "חמש מאות", "שש מאות", "שבע מאות", "שמונה מאות", "תשע מאות")
    private val THOUSANDS = listOf("", "אלף", "אלפיים", "שלושת אלפים", "ארבעת אלפים", "חמשת אלפים", "ששת אלפים", "שבעת אלפים", "שמונת אלפים", "תשעת אלפים")

    /**
     * A whole number in words, the feminine counting form (as BlueTTS reads «10» → «עשר», «250» → «מאתיים
     * וחמישים»). Up to 999 999; a longer number is read digit by digit.
     */
    fun number(n: Long): String {
        if (n < 0) return "מינוס " + number(-n)
        if (n >= 1_000_000) return n.toString().map { ONES[it - '0'] }.joinToString(" ")
        val parts = mutableListOf<String>()
        val th = (n / 1000).toInt()
        val rest = (n % 1000).toInt()
        if (th > 0) parts += when {
            th < 10 -> THOUSANDS[th]
            else -> below1000(th) + " אלף"
        }
        if (rest > 0 || parts.isEmpty()) parts += below1000(rest)
        return join(parts)
    }

    private fun below1000(n: Int): String {
        if (n < 10) return ONES[n]
        val parts = mutableListOf<String>()
        if (n >= 100) parts += HUNDREDS[n / 100]
        val r = n % 100
        when {
            r == 0 -> {}
            r < 10 -> parts += ONES[r]
            r < 20 -> parts += TEENS[r - 10]
            else -> { parts += TENS[r / 10]; if (r % 10 > 0) parts += ONES[r % 10] }
        }
        return join(parts)
    }

    /** «מאתיים וחמישים»: the last part takes «ו». */
    private fun join(parts: List<String>): String =
        if (parts.size < 2) parts.joinToString(" ") else parts.dropLast(1).joinToString(" ") + " ו" + parts.last()

    private val PREFIXED = Regex("(?<![\\p{L}\\d])([בלוהמשכ]{1,3})-?(\\d+)(?::(\\d\\d))?")
    private val PLAIN = Regex("(?<![\\p{L}\\d])(\\d+)(?::(\\d\\d))?(?![\\d])")

    /**
     * Digits in a Hebrew sentence as words: «ב-10» → «בעשר», «14:30» → «ארבע עשרה ושלושים», «250» → «מאתיים
     * וחמישים». The translator writes numbers in digits; the G2P would skip them.
     */
    fun spellNumbers(source: String): String {
        // the money and percent signs the translator writes, as BlueTTS's normalizer reads them
        val text = source.replace(Regex("ש[\"״]ח"), "שקלים").replace(Regex("\\s*₪"), " שקלים").replace(Regex("\\s*%"), " אחוז")
        fun clock(h: String, m: String?): String =
            number(h.toLong()) + (m?.toInt()?.let { if (it == 0) "" else " ו" + number(it.toLong()) } ?: "")
        val t = PREFIXED.replace(text) { mr -> mr.groupValues[1] + clock(mr.groupValues[2], mr.groupValues[3].ifEmpty { null }) }
        return PLAIN.replace(t) { mr -> clock(mr.groupValues[1], mr.groupValues[2].ifEmpty { null }) }
    }
}
