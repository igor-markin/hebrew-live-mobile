package com.markin.hebrewlive

import java.util.Locale

/**
 * «Замер скорости» (0.19.0): the same 20 phrases of phone calls every time, so runs with KleidiAI on and off, each
 * shortlist and the guesses can be compared on the phone. Each phrase is translated first half, then whole, as the live
 * screen translates a sentence that grows; the result is the sum of the whole-phrase calls and the half ones.
 */
object SpeedTest {
    val PHRASES = listOf(
        "שלום, אני רוצה לקבוע תור לרופא שיניים ביום שלישי בשעה עשר בבוקר",
        "תודה שהתקשרת למכבי שירותי בריאות, השיחה מוקלטת לצורך בקרה",
        "לקביעת תור לרופא משפחה הקישו אחת",
        "אפשר לדבר עם מישהו ממחלקת החשבונות בבקשה",
        "התור שלך נקבע ליום ראשון הבא בשעה שתיים וחצי",
        "אני צריך לבטל את הפגישה של מחר בבוקר",
        "מה מספר תעודת הזהות שלך",
        "החבילה שלך תגיע תוך שלושה ימי עסקים",
        "אנחנו לא יכולים לאשר את ההחזר בלי קבלה מקורית",
        "תוכל לשלוח לי את המסמכים במייל עד סוף השבוע",
        "הרופאה תחזור אליך אחרי הצהריים עם תוצאות הבדיקה",
        "יש לך חוב של מאתיים חמישים שקלים בחשבון",
        "אני מתקשר מהבנק לגבי ההלוואה שביקשת",
        "בבקשה להישאר על הקו, נציג יענה לך בהקדם",
        "המשלוח יצא היום והוא אמור להגיע ביום חמישי",
        "הבן שלך לא הגיע היום לבית הספר, הכל בסדר?",
        "צריך להביא הפניה מהרופא ואת הכרטיס המגנטי",
        "הטכנאי יגיע אליכם בין שמונה לשתים עשרה",
        "אם אתה רוצה לשמוע את התפריט שוב, הקש כוכבית",
        "נשמח לעזור לך בכל שאלה נוספת, יום טוב",
    )

    /** The texts the test translates, in order: the first half of each phrase, then the whole phrase. */
    val TEXTS: List<String> = PHRASES.flatMap { p ->
        val words = p.split(' ')
        listOf(words.take((words.size + 1) / 2).joinToString(" "), p)
    }

    /** The 1B's translations of [TEXTS], the drafts the measured model guesses from. */
    fun drafts(t: Translator, target: String, stop: () -> Boolean): List<String> {
        t.russianTarget = target
        t.forget()
        return TEXTS.map {
            if (stop()) throw InterruptedException("остановлен")
            t.translate(it)
        }
    }

    /**
     * Translates [TEXTS] with `t` and sums its speed. `drafts`: the 1B's translation of each text, given as the guess
     * of the call (its prompt and the draft) right before it; null: none.
     */
    fun run(t: Translator, target: String, drafts: List<String>?, switches: Speed, stop: () -> Boolean, progress: (Int, Int) -> Unit): Speed {
        t.russianTarget = target
        t.forget()
        t.translate(TEXTS.first())   // a warm-up call, not counted: the first call after a load is slow
        t.forget()
        var sum = switches
        for ((i, text) in TEXTS.withIndex()) {
            if (stop()) throw InterruptedException("остановлен")
            drafts?.getOrNull(i)?.let { t.hint(Translator.plainPrompt(text, emptyList()) + " " + it) }
            t.translate(text)
            sum += t.lastStats
            if (i % 4 == 3) progress(i + 1, TEXTS.size)
        }
        return sum
    }

    /**
     * «1B + 4B одновременно» (0.19.1): the 1B's speed test with the 4B translating beside it. «MiLMMT-1B 8 бит рядом с
     * MiLMMT-4B 4 бита: 1B 24,1 ток/с · …; 4B 6,2 ток/с, 12 фраз по 1,9 с; память: свободно 5,1 ГБ, с двумя моделями 2,4 ГБ»
     */
    fun parallelLine(live: String, small: Speed, big: String, bigSpeed: Speed, phrases: Int, bigSeconds: Double, freeBefore: Long,
                     freeBoth: Long, low: Boolean): String {
        val ru = Locale("ru")
        val per = if (phrases > 0) String.format(ru, "%.1f", bigSeconds / phrases) else "—"
        return "$live рядом с $big одновременно (${small.switches()}): 1B ${small.line()}; " +
            "4B ${String.format(ru, "%.1f", bigSpeed.tokensPerSecond)} ток/с, $phrases фраз по $per с; " +
            "память: свободно ${String.format(ru, "%.1f", freeBefore / 1024.0)} ГБ, с двумя моделями ${String.format(ru, "%.1f", freeBoth / 1024.0)} ГБ" +
            if (low) ", телефон сообщил о нехватке памяти" else ""
    }

    /** «MiLMMT-1B 8 бит (KleidiAI вкл, …): 31,2 ток/с · … · 40 вызовов за 14 с» */
    fun resultLine(label: String, s: Speed, seconds: Double): String =
        "$label (${s.switches()}): ${s.line()} · ${s.calls} вызовов, ${s.tokens} токенов, ${String.format(Locale("ru"), "%.0f", seconds)} с"
}
