package com.markin.hebrewlive

import java.util.Locale

/** A call's transcript and translation as text: its labels, a .txt and an .srt file. */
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
        val events = (s.lines.map { it.at to it as Any } + s.presses.map { it.at to it as Any }).sortedBy { it.first }
        for ((_, e) in events) when (e) {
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
}
