package com.markin.hebrewlive

import com.markin.hebrewlive.live.Foreign
import com.markin.hebrewlive.live.Heard
import com.markin.hebrewlive.live.Lexicon
import com.markin.hebrewlive.live.Speech
import java.util.Locale

/** A call's transcript and translation as text: its labels, a .txt and .srt file, and the language of a phrase. */
object CallText {
    fun langName(lang: String) = when (lang) {
        "ru" -> "русский"
        "en" -> "английский"
        "he" -> "иврит"
        else -> "авто"
    }

    /** «на русский», for the translation's label. */
    fun intoName(lang: String) = when (lang) {
        "ru" -> "на русский"
        "en" -> "на английский"
        "he" -> "на иврит"
        else -> ""
    }

    /** The languages the transcript's lines are in, Hebrew first. */
    fun languages(s: History.Session): List<String> =
        listOf("he", "ru", "en").filter { l -> s.lines.any { it.lang == l && it.original.isNotBlank() } }

    /** The three labels of a call: its language, its transcript, its translation. */
    fun labels(s: History.Session): Triple<String, String, String> {
        val found = languages(s)
        val lang = when {
            s.lang != "auto" -> "Язык: ${langName(s.lang)} · выбран тобой"
            found.size > 1 -> "Языки: ${found.joinToString(", ") { langName(it) }} · определены сами"
            found.size == 1 -> "Язык: ${langName(found[0])} · определён сам"
            else -> "Язык: не определён"
        }
        val transcript = when {
            s.lines.none { it.original.isNotBlank() } -> "Расшифровка: нет"
            s.transcript == "recording" -> "Расшифровка: есть · по записи целиком"
            else -> "Расшифровка: есть · во время звонка"
        }
        val translation = if (s.lines.none { translation(s, it).isNotBlank() }) "Перевод: нет"
            else "Перевод: есть · ${intoName(s.target)}"
        return Triple(lang, transcript, translation)
    }

    private fun side(l: History.Line) = if (l.side == "me") "Я" else "Собеседник"

    /** The translation worth showing under the original: none when the line is already in that language. */
    fun translation(s: History.Session, l: History.Line): String = when {
        // my phrase said through the app (0.24.4): its Hebrew went into the call
        l.side == "me" && l.lang == "ru" && l.he.isNotBlank() -> l.he
        s.target == "ru" && l.ru2.isNotBlank() -> l.ru2   // the second translation (0.19.1, 4B) where there is one
        s.target.isEmpty() || l.ru.isBlank() || (l.lang == s.target && l.ru.trim() == l.original.trim()) -> ""
        else -> l.ru
    }

    /** The live translation (1B) of a line the second translation replaced, when it says something else; null: nothing to compare. */
    fun draft(s: History.Session, l: History.Line): String? =
        l.ru.takeIf { s.target == "ru" && l.ru2.isNotBlank() && it.isNotBlank() && it.trim() != l.ru2.trim() }

    fun txt(title: String, date: String, s: History.Session): String {
        val (lang, transcript, translation) = labels(s)
        val out = mutableListOf("$title, $date", "$lang\n$transcript\n$translation")
        val events = (s.lines.map { it.at to it as Any } + s.presses.map { it.at to it as Any } + s.voiced.map { it.at to it as Any }).sortedBy { it.first }
        for ((_, e) in events) when (e) {
            is History.Voiced -> out += "Мне вслух · ${clock(e.at)}\n${e.text}"
            is History.Line -> {
                val head = "${side(e)} · ${clock(e.at)} · ${langName(e.lang)}"
                val tr = translation(s, e)
                out += listOfNotNull(head, e.original.ifBlank { null }, tr.ifBlank { null }?.let { "Перевод: $it" }).joinToString("\n")
            }
            is History.Press -> out += "Нажато ${e.digit}${if (e.label.isNotEmpty()) ": ${e.label}" else ""} · ${clock(e.at)}"
        }
        return out.joinToString("\n\n") + "\n"
    }

    /** Subtitles: each line until the next one starts, 1 to 7 seconds; the original, then its translation. */
    fun srt(s: History.Session): String {
        val lines = s.lines.filter { it.original.isNotBlank() || it.ru.isNotBlank() }.sortedBy { it.at }
        val out = StringBuilder()
        for ((i, l) in lines.withIndex()) {
            val next = lines.getOrNull(i + 1)?.at ?: (l.at + 7)
            val end = (l.at + 7).coerceAtMost(next).coerceAtLeast(l.at + 1)
            out.append(i + 1).append('\n').append(stamp(l.at)).append(" --> ").append(stamp(end)).append('\n')
            out.append(if (l.side == "me") "Я: " else "").append(l.original.ifBlank { l.ru }).append('\n')
            translation(s, l).takeIf { it.isNotBlank() && l.original.isNotBlank() }?.let { out.append(it).append('\n') }
            out.append('\n')
        }
        return out.toString()
    }

    fun clock(at: Double): String {
        val t = at.toLong().coerceAtLeast(0)
        return "%d:%02d".format(Locale.US, t / 60, t % 60)
    }

    private fun stamp(at: Double): String {
        val ms = (at * 1000).toLong().coerceAtLeast(0)
        return "%02d:%02d:%02d,%03d".format(Locale.US, ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms % 1000)
    }

    /**
     * The sentences of what the English/Russian recognizer heard in a piece starting at `offset`, each at the time
     * of its first word (Pixel 28.11: two sentences of one piece both stood at 0:00). Dropped: a sentence not in
     * the language's letters (it wrote «Well she's yeah», «Mm», «Okay» for noise in a Russian call) and one heard
     * with little confidence.
     */
    fun sentences(heard: Heard, offset: Double, lang: String): List<Pair<Double, String>> {
        if (heard.tokens.isEmpty()) return heard.text.trim().takeIf { it.isNotEmpty() && fits(it, lang) }?.let { listOf(offset to it) } ?: emptyList()
        val out = mutableListOf<Pair<Double, String>>()
        var text = StringBuilder()
        var start = -1.0
        val probs = mutableListOf<Float>()
        fun close() {
            val t = text.toString().trim()
            if (t.isNotEmpty() && fits(t, lang) && (probs.isEmpty() || probs.average() >= MIN_LOG_PROB)) out += Math.round((offset + maxOf(0.0, start)) * 1000) / 1000.0 to t
            text = StringBuilder(); start = -1.0; probs.clear()
        }
        for (i in heard.tokens.indices) {
            val tok = heard.tokens[i]
            if (start < 0 && tok.isNotBlank()) start = heard.times.getOrNull(i)?.toDouble() ?: 0.0
            text.append(tok)
            heard.logProbs.getOrNull(i)?.let { probs += it }
            if (tok.trimEnd().lastOrNull()?.let { it in ".?!…" } == true) close()
        }
        close()
        return out
    }

    /** Mean token log-probability below this: the recognizer guessed (noise, a cough). */
    const val MIN_LOG_PROB = -1.2

    /** Most of the letters are the language's: Cyrillic for Russian, Latin for English. */
    fun fits(text: String, lang: String): Boolean {
        val letters = text.filter { it.isLetter() }
        if (letters.isEmpty()) return false
        val own = letters.count { c ->
            val block = Character.UnicodeBlock.of(c)
            if (lang == "ru") block == Character.UnicodeBlock.CYRILLIC else block == Character.UnicodeBlock.BASIC_LATIN || block == Character.UnicodeBlock.LATIN_1_SUPPLEMENT
        }
        return own * 2 > letters.length
    }

    private fun norm(text: String) = text.lowercase().filter { it.isLetterOrDigit() || it == ' ' }.trim().replace(Regex("\\s+"), " ")

    /**
     * My channel also catches the other side from the loudspeaker: a line of mine that says what the other side
     * said within 3 s is that echo (Pixel 28.11: «Ну да.», «Почему?», «Okay.» stood twice).
     */
    fun echo(mine: History.Line, other: List<History.Line>): Boolean {
        val m = norm(mine.original)
        if (m.isEmpty()) return false
        return other.any { o -> kotlin.math.abs(o.at - mine.at) <= 3.0 && norm(o.original).let { it == m || (m.length >= 6 && it.contains(m)) } }
    }

    /**
     * Auto language for a phrase of a recording, as on the live screen: Russian or English when the English/Russian
     * recognizer's phrases cover half of it, or the Hebrew recognizer wrote little Hebrew. null: Hebrew.
     */
    fun foreign(hebrew: String, start: Double, end: Double, found: List<Speech>, lexicon: Lexicon): Speech? {
        if (found.isEmpty()) return null
        val span = maxOf(.5, end - start)
        val byLang = found.groupBy { it.lang }.mapValues { (_, list) -> list.sumOf { it.end - it.start } }
        val lang = byLang.maxByOrNull { it.value }!!.key
        val covered = byLang.values.sum() / span
        if (covered < Foreign.CARD_SHARE && lexicon.hebrew(hebrew) >= .5) return null
        val mine = found.filter { it.lang == lang }
        return mine.first().copy(text = mine.joinToString(" ") { it.text }, end = mine.last().end)
    }
}
