package com.markin.hebrewlive

/**
 * «Замер подсказок» (0.19.2.0, Igor 01.12 «Замерь на Pixel»): the prototype of reply cards in a call
 * (hebrew-live PR #49, experiments/call-prompter) measured on the phone. Gemma 4 E4B writes the cards for a goal before
 * the call (step A, prompt v2 of the Mac), then picks 3 of the Mac's 26 Maccabi Dent cards for each of 15 invented
 * clerk lines (step B), alone and with MiLMMT-1B loaded beside it. No real numbers here: placeholders only.
 */
object Prompter {
    const val GOAL = "Позвонить в Маккаби Дент и записаться на проверку к стоматологу, лучше утром."
    const val SYSTEM_V2 = "You prepare a cheat sheet for a phone call in Hebrew. The caller is a Russian-speaking man who speaks little Hebrew.\nWrite 25 to 30 short phrases the caller may need to SAY during this call, in the order they are likely needed:\ngreeting and purpose of the call, details of the request, answers to the questions the clerk will probably ask\n(ID number, name, date of birth, phone, preferred day and time), reacting to offered options (agree, refuse, ask for another time),\nasking to repeat or speak slower, checking the price or the address, confirming and saying goodbye.\nRules:\n- \"he\": natural spoken Israeli Hebrew, without nikud, at most 10 words, first person man forms for the caller, polite.\n- Never write real numbers. Where the caller must say his ID number write {ТЗ}, phone number {ТЕЛ}, date of birth {ДР}, name {ИМЯ}.\n- \"ru\": Russian translation of \"he\".\n- \"when\": WRITE IT IN RUSSIAN, 3-8 words: the moment of the call when the phrase is needed, from the caller's point of view.\n- Make the phrases specific to this call goal and to what this kind of clerk usually asks. Do not invent concrete dates, times or prices.\nExample of two items (another call):\n[{\"he\": \"אני רוצה לבטל את המנוי\", \"ru\": \"Я хочу отменить подписку\", \"when\": \"в начале, объяснить цель звонка\"},\n {\"he\": \"מספר תעודת הזהות שלי {ТЗ}\", \"ru\": \"Мой номер удостоверения {ТЗ}\", \"when\": \"если спросят номер удостоверения\"}]\nOutput ONLY a JSON array of objects with keys \"he\", \"ru\", \"when\". No markdown, no comments."
    /** The 26 cards Gemma wrote on the Mac for the Maccabi Dent goal (prompt v2), as the Mac's step B used them. */
    val CARDS: List<Triple<String, String, String>> = listOf(
        Triple("שלום, אני רוצה לקבוע תור לרופא שיניים.", "Здравствуйте, я хочу записаться на прием к стоматологу.", "в начале, представление цели звонка"),
        Triple("אני רוסית, אני לא מדבר עברית טוב.", "Я русскоязычный, я плохо говорю по-иврит.", "сразу после приветствия, если возникли трудности"),
        Triple("אפשר לדבר לאט יותר, בבקשה?", "Можно говорить медленнее, пожалуйста?", "когда не понимает сказанное"),
        Triple("מה השעות הפתוחות שלכם?", "Какие у вас часы работы?", "в начале, чтобы понять возможности записи"),
        Triple("אני רוצה תור בבוקר, אם אפשר.", "Я хочу запись утром, если возможно.", "при озвучивании предпочтений"),
        Triple("יש לכם תור מחר בבוקר?", "У вас есть запись завтра утром?", "когда спрашивают о доступности"),
        Triple("אני יכול לבוא ביום שלישי בבוקר?", "Я могу прийти во вторник утром?", "когда предлагает конкретный день"),
        Triple("אני צריך תור לבדיקה כללית.", "Мне нужен прием для общего осмотра.", "при уточнении типа визита"),
        Triple("מה המחיר של הבדיקה?", "Какова цена осмотра?", "когда интересуется стоимостью"),
        Triple("איפה המרפאה שלכם?", "Где ваша клиника?", "когда интересуется адресом"),
        Triple("אני צריך לתת את פרטי הזהות שלי.", "Мне нужно предоставить мои личные данные.", "когда просят данные"),
        Triple("שמי {ИМЯ}.", "Меня зовут {ИМЯ}.", "когда просят имя"),
        Triple("מספר תעודת הזהות שלי הוא {ТЗ}.", "Мой номер удостоверения {ТЗ}.", "когда просят номер удостоверения"),
        Triple("תאריך הלידה שלי הוא {ДР}.", "Моя дата рождения {ДР}.", "когда просят дату рождения"),
        Triple("מספר הטלפון שלי הוא {ТЕЛ}.", "Мой номер телефона {ТЕЛ}.", "когда просят контактный номер"),
        Triple("האם יש תור פנוי ביום רביעי ב-10 בבוקר?", "Есть ли свободный прием в среду в 10 утра?", "когда уточняет конкретное время"),
        Triple("לא, לא מתאים לי ביום הזה.", "Нет, мне не подходит в этот день.", "когда отказывается от предложенного времени"),
        Triple("אולי מחר אחר הצהריים?", "А может, завтра после обеда?", "когда предлагает альтернативу"),
        Triple("אני מעדיף בבוקר, אם יש אפשרות.", "Я предпочитаю утро, если есть возможность.", "когда настаивает на утреннем времени"),
        Triple("אוקיי, אני מסכים לזה.", "Хорошо, я согласен на это.", "когда принимает предложенное время"),
        Triple("אני לא יכול ביום הזה, אני עסוק.", "Я не могу в этот день, я занят.", "когда отказывается от предложенного времени из-за занятости"),
        Triple("מה השעה המדויקת של התור?", "Какое точное время приема?", "когда подтверждает время"),
        Triple("תודה רבה, אני מודה לך.", "Большое спасибо, я вам благодарен.", "перед завершением разговора"),
        Triple("אני צריך להגיע מתי?", "Когда мне нужно прийти?", "когда уточняет время прибытия"),
        Triple("בסדר, אני מבין. תודה.", "Хорошо, я понял. Спасибо.", "при получении информации и завершении"),
        Triple("להתראות.", "До свидания.", "в конце звонка")
    )
    /** Invented clerk lines (id, Hebrew, the Mac 1B draft) and the cards that answer them (1-based; empty: none fits). */
    val LINES: List<Triple<String, String, String>> = listOf(
        Triple("I1", "מכבי דנט שלום, במה אפשר לעזור?", "Мекиб Даנט Шалом, чем могу помочь?"),
        Triple("I2", "מה מספר תעודת הזהות?", "Каков номер удостоверения личности?"),
        Triple("I3", "אפשר תאריך לידה?", "Можно узнать дату рождения?"),
        Triple("I4", "לאיזה סניף אתה רוצה?", "В какой филиал вы хотите?"),
        Triple("I5", "יש לי תור ביום שלישי בשמונה וחצי בבוקר, מתאים?", "У меня встреча в среду в восемь и тридцать утра, удобно?"),
        Triple("I6", "בבוקר אין לי כלום השבוע, רק אחרי הצהריים.", "На этой неделе у меня ничего нет утром, только после обеда."),
        Triple("I7", "זה לבדיקה תקופתית או שמשהו כואב?", "Это для периодического обследования или что-то больно?"),
        Triple("I8", "אתה רוצה גם תור לשיננית?", "Ты хочешь и очередь в сауну?"),
        Triple("I9", "אתה מבוטח במכבי שלי?", "Вы застрахованы в моей компании «Мекби»?"),
        Triple("I10", "הבדיקה בלי תשלום, הצילום בתשלום.", "Исследование бесплатно, фотография платная."),
        Triple("I11", "רגע, אני בודקת.", "Подождите, я проверяю."),
        Triple("I12", "תקבל הודעת אס אם אס עם אישור.", "Вы получите уведомление с требованием оплаты при получении подтверждения."),
        Triple("I13", "מה מספר הטלפון שלך?", "Как у вас номер телефона?"),
        Triple("I14", "סליחה, לא שמעתי, אתה יכול לחזור?", "Извините, я не расслышал, можете ли вы вернуться?"),
        Triple("I15", "עוד משהו?", "Еще что-нибудь?")
    )
    val LABELS: Map<String, Set<Int>> = mapOf(
        "I1" to setOf(1, 8, 2),
        "I2" to setOf(13),
        "I3" to setOf(14),
        "I4" to setOf(),
        "I5" to setOf(20, 17, 21),
        "I6" to setOf(18, 19),
        "I7" to setOf(8),
        "I8" to setOf(20),
        "I9" to setOf(),
        "I10" to setOf(25, 20),
        "I11" to setOf(),
        "I12" to setOf(23, 25, 26),
        "I13" to setOf(15),
        "I14" to setOf(),
        "I15" to setOf(23, 26, 25)
    )

    /** Gemma 4's chat, as [SecondPass.chatPrompt] writes it: no thinking (the template's default). */
    fun chat(system: String, user: String): String =
        "<bos><|turn>system\n$system<turn|>\n<|turn>user\n$user<turn|>\n<|turn>model\n"

    /** Step A: the cards for the goal, as the Mac asked (step2_prepare.py, v2, «Говорящий: мужчина.»). */
    fun preparePrompt(): String = chat(SYSTEM_V2, "Цель звонка: $GOAL\nГоворящий: мужчина.")

    /** Step B: the same system prompt as the Mac's step3_match.py; the card list opens it, so the KV cache keeps it. */
    val PICK_SYSTEM: String = "Ты помогаешь русскоязычному мужчине вести телефонный разговор на иврите: он звонит в Маккаби Дент, чтобы " +
        "записаться на проверку к стоматологу, лучше утром. У него есть пронумерованные карточки с готовыми ответами:\n" +
        CARDS.mapIndexed { k, c -> "${k + 1}. ${c.second} (когда: ${c.third})" }.joinToString("\n") +
        "\n\nТебе дают последнюю реплику собеседника на иврите и её черновой машинный перевод. Выбери 3 карточки, " +
        "которые он скорее всего захочет сказать в ответ, лучшую первой. Ответь только JSON-массивом из трёх номеров, например [4, 7, 1]."

    fun pickPrompt(he: String, draft: String): String = chat(PICK_SYSTEM, "Реплика на иврите: $he\nЧерновой перевод: $draft")

    /** The card numbers in the model's answer, at most 3, each one of the cards. */
    fun picked(text: String): List<Int> =
        Regex("\\d+").findAll(text).mapNotNull { it.value.toIntOrNull() }.filter { it in 1..CARDS.size }.take(3).toList()

    /** True when one of the first 3 picks answers line `id`; null when no card fits the line (not counted). */
    fun hit(id: String, picks: List<Int>): Boolean? {
        val good = LABELS[id] ?: return null
        if (good.isEmpty()) return null
        return picks.any { it in good }
    }

    /** Step A's answer: the number of well-formed cards, or -1 when it is not a JSON array. */
    fun cardsIn(text: String): Int {
        val t = text.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        return try {
            val a = org.json.JSONArray(t)
            (0 until a.length()).count { i ->
                val o = a.optJSONObject(i)
                o != null && listOf("he", "ru", "when").all { o.optString(it).isNotBlank() }
            }
        } catch (e: org.json.JSONException) { -1 }
    }

    /** One pick call. */
    data class Pick(val id: String, val ms: Long, val promptTokens: Int, val reused: Int, val tokens: Int, val text: String, val picks: List<Int>) {
        val hit: Boolean? get() = hit(id, picks)
    }

    fun median(xs: List<Long>): Long = xs.sorted().let { if (it.isEmpty()) 0 else it[it.size / 2] }

    private fun s(ms: Long) = String.format(java.util.Locale("ru"), "%.1f", ms / 1000.0)
    private fun gb(mb: Long) = String.format(java.util.Locale("ru"), "%.1f", mb / 1024.0)

    fun pickLine(label: String, picks: List<Pick>): String {
        val scored = picks.mapNotNull { it.hit }
        return "$label: медиана ${s(median(picks.map { it.ms }))} с, макс ${s(picks.maxOfOrNull { it.ms } ?: 0)} с, " +
            "верная в тройке ${scored.count { it }} из ${scored.size}"
    }

    /** The result line for the screen and bench.txt. */
    fun resultLine(loadMs: Long, prep: MtStats?, prepMs: Long, cards: Int, alone: List<Pick>, oneLoadMs: Long, oneMs: List<Long>,
                   both: List<Pick>, freeBefore: Long, freeGemma: Long, freeBoth: Long, pssBoth: Long, low: Boolean): String {
        val sb = StringBuilder("Подсказки: Gemma загрузка ${s(loadMs)} с")
        if (prep != null) sb.append("; заготовки ${s(prepMs)} с (вход ${prep.promptTokens} ток. за ${s(prep.promptMs.toLong())} с, " +
            "первый токен ${s(prep.firstTokenMs.toLong())} с, выход ${prep.tokens} ток., " +
            String.format(java.util.Locale("ru"), "%.1f", prep.tokensPerSecond) + " ток/с), " +
            (if (cards >= 0) "карточек $cards" else "JSON не разобрался"))
        if (alone.isNotEmpty()) sb.append("; ").append(pickLine("подбор", alone))
        if (oneMs.isNotEmpty()) sb.append("; 1B рядом загрузка ${s(oneLoadMs)} с, перевод реплики медиана ${s(median(oneMs))} с")
        if (both.isNotEmpty()) sb.append("; ").append(pickLine("подбор с 1B в памяти и черновиком 1B", both))
        sb.append("; свободно до ${gb(freeBefore)} ГБ, с Gemma ${gb(freeGemma)} ГБ")
        if (freeBoth > 0) sb.append(", с Gemma и 1B ${gb(freeBoth)} ГБ, приложение ${gb(pssBoth)} ГБ")
        if (low) sb.append(", телефон сообщал о нехватке памяти")
        return sb.toString()
    }
}
