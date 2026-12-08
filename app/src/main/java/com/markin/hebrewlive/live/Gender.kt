package com.markin.hebrewlive.live

/**
 * Gender and «ты» through English (0.20.0, Igor 06.12): Bergamot translates he→en→ru, and English «I» and «you» have no
 * gender or number: «אני הולכת … עייפה» came back «я иду … устал», «לא יודע אם סיימת» «закончили ли вы». The Hebrew
 * shows them more often: «אני חושבת», «את», «אתה», «אתם». Igor 06.12: the speaker's gender holds for the whole call
 * («Род говорящего на весь звонок» — «давай»), he can set it himself during a call and before a new translation, and
 * «в иврите нет обращения на вы».
 *
 * [speaker] and [addressee] read the Hebrew; [fix] mends the Russian word for word (the count of words stays, as the
 * live screen needs). "m" and "f" are the genders, "p" is many people (אתם).
 */
object Gender {
    private const val EDGE = ".,?!…:;\"'«»()—-"

    // ---------- the Hebrew ----------

    private val I = setOf("אני", "ואני", "שאני", "כשאני")
    /** Words between «אני» and its verb or adjective. */
    private val SKIP = setOf("לא", "גם", "כבר", "עדיין", "פשוט", "באמת", "ממש", "רק", "עוד", "די", "מאוד", "קצת", "בדיוק", "אז")
    private val MALE = setOf("צריך", "יכול", "מוכן", "בטוח", "שמח", "עייף", "מבין", "גר", "נשוי", "עסוק", "פנוי", "זקוק",
        "מעוניין", "רגיל", "לחוץ", "מצטער", "מתקשר", "מחפש", "מבקש", "מדבר", "מקבל", "משלם",
        "הולך", "יודע", "חושב", "זוכר", "עובד", "שומע", "נמצא", "נוסע", "חוזר", "יושב", "אוהב", "שואל")
    private val FEMALE = setOf("צריכה", "יכולה", "מוכנה", "בטוחה", "שמחה", "עייפה", "מבינה", "גרה", "נשואה", "עסוקה",
        "פנויה", "זקוקה", "מעוניינת", "רגילה", "לחוצה", "מצטערת", "מתקשרת", "מחפשת", "מבקשת", "מדברת",
        "מקבלת", "משלמת", "הולכת", "יודעת", "חושבת", "זוכרת", "עובדת", "שומעת", "נמצאת", "נוסעת", "חוזרת", "יושבת",
        "אוהבת", "שואלת")
    /** Not a form of the speaker: «אני מחר», «אני בבית». */
    private val NOT_FORM = setOf("מחר", "מאוד", "מכאן", "משם", "ממש", "מקווה", "מה", "מי", "מאיפה", "מתי", "מקודם")

    private fun core(token: String) = token.trim { it in EDGE }

    /** One word after «אני»: "m", "f" or null. */
    private fun form(word: String): String? {
        if (word in MALE) return "m"
        if (word in FEMALE) return "f"
        if (word.length < 3 || word in NOT_FORM || word.first() in "בלכוהש") return null
        // the present of most verbs: «מתקשרת», «יודעת» (ת); «מתקשר», «יודע»
        if (word.length >= 4 && word.last() == 'ת' && !word.endsWith("ות") && !word.endsWith("ית")) return "f"
        if (word.length == 4 && word[1] == 'ו' && word.last() !in "התםןי") return "m"   // CוCC: הולך, יודע
        if (word.length >= 4 && word.first() == 'מ' && word.last() !in "התםןי") return "m"   // מתקשר, מבקש
        return null
    }

    /** The speaker's gender when this Hebrew shows it («אני חושבת»): "m", "f" or null. */
    fun speaker(hebrew: String): String? {
        val words = hebrew.split(Regex("\\s+")).map(::core).filter { it.isNotEmpty() }
        for ((i, w) in words.withIndex()) {
            if (w !in I) continue
            var j = i + 1
            while (j < words.size && words[j] in SKIP) j++
            if (j < words.size) form(words[j])?.let { return it }
        }
        return null
    }

    /**
     * Who the Hebrew talks to: "m" (אתה), "f" (את as «you», not the object marker), "p" (אתם, אתן), or null. Many wins
     * over one.
     */
    fun addressee(hebrew: String): String? {
        val tokens = hebrew.split(Regex("\\s+")).filter { it.isNotEmpty() }
        var found: String? = null
        for ((i, t) in tokens.withIndex()) {
            val w = core(t)
            val bare = if (w.length > 2 && w.first() in "וש") w.drop(1).let { if (it.startsWith("ש")) it.drop(1) else it } else w
            val b = if (w.startsWith("כש")) w.drop(2) else bare
            when (b) {
                "אתם", "אתן" -> return "p"
                "אתה" -> found = found ?: "m"
                "את" -> {
                    // the object marker comes before a noun («את הספר», «את דני»); «you» starts a clause
                    val next = tokens.getOrNull(i + 1)?.let(::core) ?: ""
                    val start = i == 0 || tokens[i - 1].last() in ".,?!:;" || w != "את" ||
                        core(tokens[i - 1]) in setOf("אם", "כי", "האם", "גם", "אז", "ואם", "רק", "עכשיו")
                    if (start && !next.startsWith("ה") && form(next) != "m") found = found ?: "f"
                }
            }
        }
        return found
    }

    private val NOT_PLURAL = setOf("אותם", "סתם", "בתם", "לכן")

    /**
     * The Hebrew speaks to many: «אתם», «סיימתם», «לכם»; and (0.29.0) the future «תוכלו», «תקבלו» (ת…ו: only «you»
     * many), and a menu's «הקישו», «לחצו», «בחרו». The call of 08.12 15:28: Maccabi Dent's «תוכלו לבצע» went «вы
     * можете» → «ты можешь» because the other side was set as one person.
     */
    fun plural(hebrew: String): Boolean = hebrew.split(Regex("\\s+")).map(::core).any { w ->
        val bare = if (w.length >= 5 && w.first() in "וש") w.drop(1) else w
        w !in NOT_PLURAL && (w in setOf("אתם", "אתן", "ואתם", "שאתם") || w.length >= 4 && w.endsWith("תם") || w.length >= 3 && w.endsWith("כם") ||
            bare.length >= 4 && bare.first() == 'ת' && bare.last() == 'ו' && !bare.endsWith("תו") && !bare.endsWith("יו") && bare !in NOT_YOU_MANY || bare in IMPERATIVE_MANY)
    }

    /** ת…ו that is not a verb: a noun with «his» («תיקו», «תפקידו»; «…תו», «…יו» are left out above: «תשובתו»). */
    private val NOT_YOU_MANY = setOf("תיקו", "תורו", "תוכנו", "תפקידו", "תחומו", "תקציבו", "תוקפו", "תורמו")
    /** Imperatives to many, as phone menus say them. */
    private val IMPERATIVE_MANY = setOf("הקישו", "לחצו", "בחרו", "המתינו", "השאירו", "פנו", "היכנסו", "הכנסו", "הזינו", "חייגו", "שימו")

    // ---------- the Russian ----------

    private val SHORT = mapOf("уверен" to "уверена", "рад" to "рада", "готов" to "готова", "должен" to "должна",
        "занят" to "занята", "свободен" to "свободна", "согласен" to "согласна", "болен" to "больна", "доволен" to "довольна",
        "обязан" to "обязана", "способен" to "способна", "знаком" to "знакома", "счастлив" to "счастлива",
        "благодарен" to "благодарна", "жив" to "жива", "прав" to "права", "виноват" to "виновата", "сам" to "сама",
        "один" to "одна", "здоров" to "здорова", "голоден" to "голодна", "нужен" to "нужна", "заинтересован" to "заинтересована")
    private val SHORT_BACK = SHORT.entries.associate { (m, f) -> f to m }
    private val PLURAL_SHORT = mapOf("уверены" to "уверен", "рады" to "рад", "готовы" to "готов", "должны" to "должен",
        "заняты" to "занят", "свободны" to "свободен", "согласны" to "согласен", "больны" to "болен", "довольны" to "доволен",
        "обязаны" to "обязан", "способны" to "способен", "знакомы" to "знаком", "счастливы" to "счастлив",
        "благодарны" to "благодарен", "живы" to "жив", "правы" to "прав", "виноваты" to "виноват", "сами" to "сам",
        "здоровы" to "здоров", "голодны" to "голоден", "заинтересованы" to "заинтересован")
    private val PREPOSITIONS = setOf("в", "во", "на", "с", "со", "к", "ко", "по", "из", "за", "у", "о", "об", "от", "до",
        "для", "через", "без", "при", "про", "над", "под", "перед", "между")
    /** Nouns that end like a past verb. */
    private val NOT_VERB = setOf("стол", "пол", "зал", "гол", "футбол", "вокзал", "сигнал", "канал", "журнал", "финал",
        "капитал", "генерал", "идеал", "материал", "персонал", "посол", "орел", "орёл", "осел", "осёл", "котел", "котёл",
        "угол", "узел", "дятел", "пепел", "уровень", "сила", "школа", "дела", "тела", "села", "пила", "мила")
    private val YOU_PLURAL = mapOf("вы" to "ты", "вас" to "тебя", "вам" to "тебе", "вами" to "тобой", "ваш" to "твой",
        "ваша" to "твоя", "ваше" to "твоё", "ваши" to "твои", "вашего" to "твоего", "вашей" to "твоей", "вашему" to "твоему",
        "вашим" to "твоим", "вашу" to "твою", "ваших" to "твоих", "вашими" to "твоими", "вашем" to "твоём")
    private val PRESENT_IRREGULAR = mapOf("хотите" to "хочешь", "дадите" to "дашь", "едите" to "ешь", "даёте" to "даёшь",
        "даете" to "даешь", "бежите" to "бежишь")

    private fun split(token: String): Triple<String, String, String> {
        val s = token.indexOfFirst { it !in EDGE }.let { if (it < 0) token.length else it }
        val e = token.indexOfLast { it !in EDGE } + 1
        return if (s >= e) Triple(token, "", "") else Triple(token.substring(0, s), token.substring(s, e), token.substring(e))
    }

    private fun sameCase(model: String, word: String) =
        if (model.firstOrNull()?.isUpperCase() == true) word.replaceFirstChar { it.uppercaseChar() } else word

    /** A masculine past verb or short adjective as feminine, or null when it is not one. */
    private fun feminine(w: String): String? {
        if (w in NOT_VERB) return null
        SHORT[w]?.let { return it }
        return when {
            w.endsWith("шёл") || w.endsWith("шел") -> w.dropLast(3) + "шла"   // пошёл → пошла
            w in setOf("мог", "смог", "помог", "лёг", "лег") -> if (w.startsWith("л")) "легла" else w + "ла"
            w.endsWith("ёс") -> w.dropLast(2) + "есла"   // принёс → принесла
            w.endsWith("ёз") -> w.dropLast(2) + "езла"
            w.length >= 3 && w.endsWith("лся") && w[w.length - 4] in "аеиоуыя" -> w.dropLast(3) + "лась"
            w.length >= 3 && w.endsWith("л") && w[w.length - 2] in "аеиоуыяё" -> w + "а"
            else -> null
        }
    }

    /** A feminine past verb or short adjective as masculine, or null. */
    private fun masculine(w: String): String? {
        if (w in NOT_VERB) return null
        SHORT_BACK[w]?.let { return it }
        return when {
            w.endsWith("шла") -> w.dropLast(3) + "шёл"
            w in setOf("могла", "смогла", "помогла") -> w.dropLast(2)
            w == "легла" -> "лёг"
            w.endsWith("есла") -> w.dropLast(4) + "ёс"
            w.endsWith("лась") && w.length >= 6 && w[w.length - 5] in "аеиоуыя" -> w.dropLast(4) + "лся"
            w.length >= 4 && w.endsWith("ла") && w[w.length - 3] in "аеиоуыя" -> w.dropLast(1)
            else -> null
        }
    }

    /** A plural past verb or short adjective («закончили», «должны») for one person of `g`, or null. */
    private fun single(w: String, g: String): String? {
        PLURAL_SHORT[w]?.let { m -> return if (g == "f") SHORT[m] ?: m else m }
        val m = when {
            w.endsWith("шли") -> w.dropLast(3) + "шёл"
            w in setOf("могли", "смогли", "помогли") -> w.dropLast(2)
            w.endsWith("лись") && w.length >= 6 && w[w.length - 5] in "аеиоуыя" -> w.dropLast(4) + "лся"
            w.length >= 4 && w.endsWith("ли") && w[w.length - 3] in "аеиоуыя" -> w.dropLast(1)
            w.endsWith("ёте") -> return w.dropLast(3) + "ёшь"
            w.endsWith("ете") && w.length > 4 -> return w.dropLast(3) + "ешь"
            w.endsWith("ите") && w.length > 4 -> return PRESENT_IRREGULAR[w] ?: (w.dropLast(3) + "ишь")
            else -> null
        } ?: return PRESENT_IRREGULAR[w]
        return if (g == "f") feminine(m) ?: m else m
    }

    /** Within one clause after (and for «you» also just before) word `at`. */
    private fun clause(tokens: List<String>, at: Int, after: Int = 6): IntRange {
        var end = at
        while (end + 1 < tokens.size && end + 1 <= at + after) {
            if (split(tokens[end]).third.any { it in ".?!;:," } && end > at) break
            end++
        }
        return (at + 1)..end
    }

    /**
     * The Russian of one sentence with the genders it should have: `speaker` for «я», `addressee` for «ты» ("m", "f")
     * or "p"; with a single addressee («אתה», «את») «вы» becomes «ты». Word for word.
     */
    fun fix(words: List<String>, speaker: String?, addressee: String?, singular: Boolean): List<String> {
        if (words.isEmpty() || speaker == null && addressee == null) return words
        val out = words.toMutableList()
        fun change(i: Int, pronoun: Boolean = false, f: (String) -> String?) {
            val (lead, c, tail) = split(out[i])
            val low = c.lowercase()
            if (low.isEmpty() || !low.all { it in 'а'..'я' || it == 'ё' }) return
            if (!pronoun && i > 0 && split(out[i - 1]).second.lowercase() in PREPOSITIONS) return
            f(low)?.takeIf { it != low }?.let { out[i] = lead + sameCase(c, it) + tail }
        }
        for (i in words.indices) {
            val w = split(out[i]).second.lowercase()
            if (w == "я" && speaker != null) {
                for (j in clause(out, i)) change(j) { if (speaker == "f") feminine(it) else masculine(it) }
            }
            if (w == "ты" && (addressee == "m" || addressee == "f")) {
                for (j in clause(out, i)) change(j) { if (addressee == "f") feminine(it) else masculine(it) }
            }
        }
        if (singular && (addressee == "m" || addressee == "f")) {
            for (i in out.indices) {
                val (_, c, _) = split(out[i])
                val low = c.lowercase()
                val you = YOU_PLURAL[low] ?: continue
                change(i, pronoun = true) { you }
                if (low == "вы") {
                    // «закончили ли вы», «вы должны», «вы можете»
                    for (j in maxOf(0, i - 3) until i) change(j) { w -> if (w.endsWith("ли") || w.endsWith("лись")) single(w, addressee) else null }
                    for (j in clause(out, i)) change(j) { single(it, addressee) }
                }
            }
        }
        return out
    }
}
