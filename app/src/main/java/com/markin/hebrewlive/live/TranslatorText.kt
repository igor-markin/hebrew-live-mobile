package com.markin.hebrewlive.live

/**
 * What Bergamot is given and what it gives back, for numbers and phone menus (0.20.0, Igor 06.12: «да» to «числа
 * словами превращать в цифры, а «להקיש/הקישו N» в «нажмите N»»).
 *
 * Bergamot translates through English with small models: «יש להקיש ארבעה» came back «должно быть оправдано четырьмя»,
 * «בין שמונה לשתם עשרה» «между восемью и девятым из десяти дней», «בשמונים ושמונה» «на восемьдесят восемь»; with
 * «לחצו 4», «בין 8 ל-12», «ב-88» it gives «нажмите 4», «между 8 и 12», «на 88» (bergamot 0.4.5, the phone's models,
 * 06.12). [hebrew] rewrites only the text the translator gets: the shown Hebrew and the word counts of the live screen
 * stay. [russian] mends what comes back: «НИШ» for שקלים, a number left in English («нажмите Nine»).
 */
object TranslatorText {
    private const val EDGE = ".,?!…:;\"'״׳()"
    private const val PREFIXES = "ובלמהשכ"

    private val UNITS: Map<String, Int> = buildMap {
        listOf("אפס", "אחד אחת", "שניים שתיים שתים", "שלוש שלושה שלושת", "ארבע ארבעה ארבעת", "חמש חמישה חמשת חמישת",
            "שש שישה ששת", "שבע שבעה שבעת", "שמונה שמונת", "תשע תשעה תשעת")
            .forEachIndexed { v, words -> for (w in words.split(" ")) put(w, v) }
    }
    /** «שני», «שתי», «שנים» (two) only before «עשר/עשרה»: alone they are also Monday, «second» and «years». */
    private val TWO_BEFORE = setOf("שני", "שתי", "שנים")
    private val TEN = setOf("עשר", "עשרה")
    private val TENS = mapOf("עשרים" to 20, "שלושים" to 30, "ארבעים" to 40, "חמישים" to 50, "שישים" to 60, "ששים" to 60,
        "שבעים" to 70, "שמונים" to 80, "תשעים" to 90)
    private val HUNDREDS = mapOf("מאה" to 100, "מאתיים" to 200)
    /** «שלוש מאות», «חמשת אלפים»: the unit before multiplies. */
    private const val HUNDREDS_OF = "מאות"
    private val THOUSAND = setOf("אלף", "אלפים")
    private const val TWO_THOUSAND = "אלפיים"

    /** A single number word is turned into digits only after these: a time, a range, a button. */
    private val CONTEXT = setOf("שעה", "השעה", "בשעה", "לשעה", "משעה", "עד", "בין", "השעות", "בשעות", "משעות", "לחצו",
        "שלוחה", "שלוחת", "קומה", "בקומה", "חדר", "בחדר", "עמדה", "לעמדה", "מספר")
    /** Not a number after these: «יום שני» is Monday, «באר שבע» a town. */
    private val NOT_AFTER = setOf("יום", "ביום", "ליום", "מיום", "היום", "ימי", "בימי", "באר", "מבאר", "לבאר")

    /** «יש להקיש», «נא להקיש», «הקישו», «להקיש»: the small model knows only «לחצו» (press). */
    private val PRESS = setOf("הקישו", "להקיש", "הקישי", "הקש")
    private val PRESS_LEAD = setOf("יש", "נא", "אנא")
    private val TWELVE = Regex("(?<![\\p{L}])([ובלמהשכ]{0,2})(שת|שנ)ם(?=\\s+עשרה?(?![\\p{L}]))")

    private data class Word(val lead: String, val core: String, val tail: String)

    private fun split(token: String): Word {
        val start = token.indexOfFirst { it !in EDGE }.let { if (it < 0) token.length else it }
        val end = token.indexOfLast { it !in EDGE } + 1
        return if (start >= end) Word(token, "", "") else Word(token.substring(0, start), token.substring(start, end), token.substring(end))
    }

    /** (prefix letters, the number word's kind and value) or null: «ולשתים» → («ול», unit 2). */
    private fun number(core: String, allowTwoBefore: Boolean): Triple<String, Char, Int>? {
        for (strip in 0..2) {
            if (strip >= core.length) break
            val prefix = core.substring(0, strip)
            if (!prefix.all { it in PREFIXES }) break
            val rest = core.substring(strip)
            val kind: Pair<Char, Int>? = when {
                rest in UNITS -> 'u' to UNITS.getValue(rest)
                allowTwoBefore && rest in TWO_BEFORE -> 'u' to 2
                rest in TEN -> 'x' to 10
                rest in TENS -> 't' to TENS.getValue(rest)
                rest in HUNDREDS -> 'h' to HUNDREDS.getValue(rest)
                rest == HUNDREDS_OF -> 'H' to 100
                rest in THOUSAND -> 'T' to 1000
                rest == TWO_THOUSAND -> 'A' to 2000
                else -> null
            }
            if (kind != null) return Triple(prefix, kind.first, kind.second)
        }
        return null
    }

    /** The Hebrew a translator call gets. */
    fun hebrew(text: String, big: Boolean = false): String {
        if (text.isBlank()) return text
        val said = SAID_PLAINER.fold(text) { t, (re, to) -> re.replace(t, to) }
        val tokens = TWELVE.replace(said) { it.groupValues[1] + "שתים" }.split(" ")
        val out = mutableListOf<String>()
        var i = 0
        while (i < tokens.size) {
            val w = split(tokens[i])
            // press: «יש להקיש» → «לחצו», «הקישו-4» → «לחצו 4»
            if (w.core in PRESS_LEAD && i + 1 < tokens.size && split(tokens[i + 1]).core.let { it in PRESS }) {
                out += w.lead + "לחצו" + split(tokens[i + 1]).tail
                i += 2
                continue
            }
            if (w.core in PRESS) { out += w.lead + "לחצו" + w.tail; i++; continue }
            val dash = w.core.indexOf('-')
            if (dash > 0 && w.core.substring(0, dash) in PRESS) {
                out += w.lead + "לחצו"
                out += w.core.substring(dash + 1) + w.tail
                i++
                continue
            }
            val run = run(tokens, i, out.lastOrNull()?.let { split(it).core }, out.lastOrNull()?.let { split(it).tail.startsWith(",") } == true)
            if (run != null) {
                out += run.first
                i = run.second
                continue
            }
            out += tokens[i]
            i++
        }
        // OPUS-MT big (0.29.2, call of 08.12 16:05): «לקבלת שירות בוואטסאפ לחצו 1» went «For service on WhatsApp press 1» →
        // «За услуга в WhatsApp press 1», with a comma before «לחצו» «Для обслуживания в WhatsApp, нажмите 1» (and
        // «Для беседы с представителем службы нажмите 4»); checked with bergamot 0.4.5. Only for the big model (the
        // final text): the small one's menus were measured without it.
        if (big) for (k in 1 until out.size) {
            val before = split(out[k - 1])
            if (split(out[k]).core == "לחצו" && before.core.isNotEmpty() && before.tail.isEmpty() && before.core !in PRESS_LEAD &&
                out.getOrNull(k + 1)?.let { split(it).core.all { c -> c.isDigit() || c in "*#" } && split(it).core.isNotEmpty() } == true)
                out[k - 1] = out[k - 1] + ","
        }
        // one menu item a sentence: «לחצו 2, להגשת תביעה … לחצו 3» lost its «нажмите 3» as one sentence (06.12)
        for (k in 1 until out.size) {
            val w = split(out[k])
            if (split(out[k - 1]).core == "לחצו" && w.core.all { it.isDigit() } && w.tail.startsWith(","))
                out[k] = w.lead + w.core + "." + w.tail.drop(1)
        }
        return out.joinToString(" ")
    }

    /**
     * A number said in words from `tokens[at]`: its digits (with the prefix letters, «ב-88») and the index after it,
     * or null when it stays words.
     */
    private fun run(tokens: List<String>, at: Int, before: String?, afterComma: Boolean = false): Pair<String, Int>? {
        val first = split(tokens[at])
        if (before != null && before in NOT_AFTER) return null
        val head = number(first.core, allowTwoBefore = at + 1 < tokens.size && number(split(tokens[at + 1]).core, false)
            ?.let { it.first.isEmpty() && it.second == 'x' } == true) ?: return null
        if (head.first.contains('ה')) return null   // «השלושה» the three, «המאה ה-20» the century
        var total = 0L
        var current = 0L
        var words = 0
        var tail = first.tail
        var j = at
        var lastKind = ' '
        while (j < tokens.size) {
            val w = split(tokens[j])
            val n = if (j == at) head else number(w.core, allowTwoBefore = false)?.takeIf { it.first.isEmpty() || it.first == "ו" }
            if (n == null) break
            if (j > at && (tail.isNotEmpty() || w.lead.isNotEmpty())) break   // a comma ends the number
            val v = n.third.toLong()
            when (n.second) {
                'u' -> { if (lastKind == 'u' || lastKind == 'x') break; current += v }
                'x' -> { if (lastKind == 'u' && current in 1L..9L) current += 10 else if (lastKind == ' ') current += 10 else break }
                't' -> { if (lastKind == 'u' || lastKind == 't') break; current += v }
                'h' -> { if (lastKind != ' ' && lastKind != 'T') break; current += v }
                'H' -> { if (lastKind != 'u') break; current = current * 100 }
                'T' -> { total += (if (current == 0L) 1 else current) * 1000; current = 0 }
                'A' -> { if (lastKind != ' ') break; total += 2000 }
            }
            lastKind = n.second
            tail = w.tail
            words++
            j++
        }
        if (words == 0) return null
        val value = total + current
        val prefix = head.first
        val single = words == 1
        // time: «עשר וחצי» → 10:30, «שמונה ורבע» → 8:15
        var clock: String? = null
        if (j < tokens.size && tail.isEmpty() && value in 0..24) {
            val next = split(tokens[j])
            if (next.lead.isEmpty() && next.core == "וחצי") clock = "$value:30"
            if (next.lead.isEmpty() && next.core == "ורבע") clock = "$value:15"
            if (clock != null) { tail = next.tail; j++ }
        }
        if (clock == null && single) {
            val kind = head.second
            // a list «אחת, שתיים, שלוש»: all digits, not «Один, два, …, 10» (Pixel 06.12 10:50)
            val list = afterComma && before.orEmpty().let { it.isNotEmpty() && it.all(Char::isDigit) } ||
                tail.startsWith(",") && j < tokens.size && number(split(tokens[j]).core, false)
                    ?.let { (it.first.isEmpty() || it.first == "ו") && it.second in "uxt" } != null
            val contextual = list || before != null && (before in CONTEXT || prefix.endsWith("ל") || prefix.endsWith("מ"))
            if (first.core == "אלף" || kind == 'H' || kind == 'T' && value == 1000L) return null
            if (kind == 'u' && !contextual) return null
            if (kind == 'u' && value == 1L && !list && before != "לחצו" && before !in setOf("שעה", "בשעה", "השעה")) return null
        }
        val digits = clock ?: value.toString()
        val lead = first.lead + if (prefix.isEmpty()) "" else "$prefix-"
        return (lead + digits + tail) to j
    }

    private val ENGLISH = listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
        "eleven", "twelve").withIndex().associate { (i, w) -> w to i.toString() }
    private val LATIN = Regex("(?<![\\p{L}])[A-Za-z]+(?![\\p{L}])")
    private val NIS = Regex("(?<![\\p{L}])(НИШ|NIS|ILS)(?![\\p{L}])")
    /** A menu's «press N» said as «щелкните N» (the call of 06.12, 0.25.2's «…ортодонтия щелкните 7»). */
    private val CLICK = Regex("(?<![\\p{L}])([Щщ])[её]лкните(?=\\s+[0-9*#])")

    /**
     * en→ru 3.0 repeats the key with a made-up verb (Pixel 07.12, mt_ab: «нажмите 2 клинуть 2», then «нажмите 2 клики 2»,
     * П19 of the log review); Igor 07.12: only «нажмите N клинуть N» or «… клики N» with the same N becomes «нажмите N».
     */
    private val CLICK_TWICE = Regex("(?<![\\p{L}])([Нн]ажмите\\s+([0-9*#]+))\\s+(?:клинуть|клики)\\s+\\2(?![0-9*#])")

    /**
     * en→ru 3.0's «without waiting» (mt_ab 07.12; 2.1 wrote «не дожидаясь»): П18 of the log review, Igor's yes 07.12.
     */
    private val NOT_WAITING = listOf(
        Regex("(?<![\\p{L}])([Нн])е дожимая(?![\\p{L}])") to "$1е дожидаясь",
        Regex("(?<![\\p{L}])([Нн])е дожидается на линии(?![\\p{L}])") to "$1е дожидаясь на линии",
        // П28 (Igor's yes 07.12): «не дожим на линии» (0.27.0, mt_ab)
        Regex("(?<![\\p{L}])([Нн])е дожим(?![\\p{L}])") to "$1е дожидаясь",
        // П24: the whole phrase of П16 without a comma before «press»: «…существующую запись клик 2» (0.27.0, mt_ab)
        Regex("(?<![\\p{L}])существующую запись клик\\s+(?=[0-9*#])") to "существующую запись, нажмите ",
        // П27: the term of П20 lost its comma: «обращаться в клинику войти в медицинскую карту» (0.27.0, mt_ab)
        Regex("(?<![\\p{L}])в клинику войти в медицинскую карту(?![\\p{L}])") to "в клинику, войти в медицинскую карту",
    )

    /**
     * Menu phrases said the way both he→en models understand them (0.29.0, the call of 08.12 15:28, OPUS-MT big and
     * tiny checked on the menu's phrases with bergamot 0.4.5): «למעבר לנציג» (to a transfer to a representative) went
     * «Для репрезентативного хода», «Для пропуска представителя Assuta»; «לשיחה עם נציג» (to talk with one) goes
     * «Для беседы с представителем Assuta». «…המובילה מבית מכבי,» (from the house of Maccabi) went «из Бейт-Макаби»;
     * «של מכבי» goes «Маккаби». «מבית מכבי שירותי בריאות» stays: it is «от Maccabi Health Services».
     */
    private val SAID_PLAINER = listOf(
        Regex("(?<![\\p{L}])([ו]?)למעבר לנציג(?![\\p{L}])") to "$1לשיחה עם נציג",
        Regex("(?<![\\p{L}])מבית מכבי(?![\\p{L}])(?!\\s+שירותי)") to "של מכבי",
    )

    /**
     * «Press N» that en→ru 3.0 leaves a noun: «9301 Press 2.» → «Пресс 2.», the draft's «Пресса 2» (the call of 08.12
     * 15:28, OPUS-MT big then en→ru 3.0).
     */
    private val PRESS_RU = Regex("(?<![\\p{L}])(?:([Пп])ресс[аеуы]?|([Нн])ажат[оаы]?|[Pp]ress)(?=\\s+[0-9*#]+\\s*(?:[.,;!?]|$))")

    /** «לשירותכם» (at your service) went «На вашем сервисе» (replay of the call of 08.12 15:28, 0.29.0). */
    private val AT_YOUR_SERVICE = Regex("(?<![\\p{L}])([Нн])а вашем сервисе(?![\\p{L}])")

    /**
     * The name Maccabi Dent as the models turn it (the call of 08.12 15:28): «Dant Maccabi», «Dennet Maccabi»,
     * «Деннета Маккаби», «Maccabee Dent». The Russian keeps the Latin name, as the final pass writes «Maccabi Dent».
     */
    private val DENT = listOf(
        Regex("(?<![\\p{L}])(?:Dennett?|Dant|Dent|Деннет\\p{L}*|Дант\\p{L}*|Дент\\p{L}*)\\s+(?:Maccab(?:i|ee)|Маккаби)(?![\\p{L}])") to "Maccabi Dent",
        Regex("(?<![\\p{L}])(?:Maccabee|Маккаби)\\s+(?:Dent|Dant|Дент)(?![\\p{L}])") to "Maccabi Dent",
    )

    /** The Russian a translator call gives back. */
    /**
     * «Вы» with a capital inside a sentence: the translator started a new sentence there («в приложении Maccabi Dent Вы
     * можете», replay of the call 08.12 16:18 on 0.30.0). Lower case after a word without a sentence end.
     */
    private val YOU_MID = Regex("(?<=[\\p{L}\\d,;:»)\\-] )В(?:ы|ас|ам|ами|аш|аша|аше|аши|ашего|ашей|ашему|ашим|ашими|ашу|аших)(?!\\p{L})")

    fun russian(text: String): String {
        if (text.isBlank()) return text
        var out = NIS.replace(text, "шекелей")
        out = CLICK.replace(out) { m -> if (m.groupValues[1] == "Щ") "Нажмите" else "нажмите" }
        out = PRESS_RU.replace(out) { m ->
            // a capital only where a sentence starts: «пожалуйста Пресса 2» → «пожалуйста нажмите 2»
            val before = out.substring(0, m.range.first).trimEnd()
            if (before.isEmpty() || before.last() in ".!?") "Нажмите" else "нажмите"
        }
        out = CLICK_TWICE.replace(out) { m -> m.groupValues[1] }
        out = DENT.fold(out) { t, (re, to) -> re.replace(t, to) }
        out = AT_YOUR_SERVICE.replace(out) { m -> if (m.groupValues[1] == "Н") "К вашим услугам" else "к вашим услугам" }
        out = NOT_WAITING.fold(out) { t, (re, to) -> re.replace(t, to) }
        out = YOU_MID.replace(out) { m -> m.value.lowercase() }
        if (out.count { it in 'а'..'я' || it in 'А'..'Я' } > 0)
            out = LATIN.replace(out) { m -> ENGLISH[m.value.lowercase()] ?: m.value }
        return out
    }
}
