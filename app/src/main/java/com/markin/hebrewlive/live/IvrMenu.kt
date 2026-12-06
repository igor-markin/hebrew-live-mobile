package com.markin.hebrewlive.live

/**
 * The answering machine's menu as heard in this call: «… הקישו 5» cards become items (digit, what it is for).
 * Only what was said in this call, nothing guessed (the mockup's «0 Повторить меню» was made up, 28.11).
 */
class IvrMenu {
    /** One button of the menu: the digit, its subject in Russian and in Hebrew, and the card it was heard in. */
    data class Item(val digit: Char, val label: String, val hebrew: String, val card: Int, val at: Double, val full: String = label) {
        /** As said to Igor (0.24.3, Igor 06.12: «не каждый смотрит на экран»): «девять — перевод к оператору…». */
        val spoken: String get() = spokenDigit(digit) + (full.takeIf { it.isNotEmpty() }?.let { " — " + it.replaceFirstChar { c -> c.lowercaseChar() } } ?: "")
    }

    private val items = linkedMapOf<Char, Item>()
    /** The card of the item heard last: «звучит сейчас». */
    var lastCard = -1
        private set

    val list: List<Item> get() = items.values.sortedBy { it.digit.sortKey() }

    /**
     * A card changed: if its Hebrew ends with a button, the item is (re)written with its Russian; returns true when
     * the menu changed.
     */
    fun update(cardId: Int, hebrewWords: List<String>, russian: String, at: Double, spokenRu: String? = null): Boolean {
        val item = parse(cardId, hebrewWords, russian, at, spokenRu) ?: return false
        val old = items[item.digit]
        if (old == item) return false
        items.remove(item.digit)
        items[item.digit] = item
        lastCard = cardId
        return true
    }

    /** A button was pressed: the menu after it is a new one. */
    fun reset() {
        items.clear()
        lastCard = -1
    }

    companion object {
        private val PRESS_AFTER = Regex("(?iu)^(.*?)[,:—–\\-\\s]*(?:нажмите|наберите|нажми|выберите|нажав)\\s+(?:на\\s+)?(?:кнопку\\s+|цифру\\s+)?[«\"]?([0-9*#])")
        private val PRESS_FIRST = Regex("(?iu)(?:нажмите|наберите|нажми|выберите)\\s+(?:на\\s+)?(?:кнопку\\s+|цифру\\s+)?[«\"]?([0-9*#])[»\"]?[,:—–\\-\\s]+(.+)$")
        private val LEAD = Regex("(?iu)^(?:и\\s+)?(?:чтобы|для того,?\\s+чтобы|для|если\\s+(?:вы\\s+)?хотите|если\\s+вам\\s+нужно|по\\s+вопросам)\\s+")
        private val HEBREW_LEAD = setOf("אנא", "נא", "ו", "או")

        private fun Char.sortKey() = when (this) {
            in '0'..'9' -> if (this == '0') 10 else this - '0'
            '*' -> 11
            else -> 12
        }

        /**
         * The item of one card, or null when its Hebrew does not end with a button number. `spokenRu`: what the other
         * side said in Russian in this card (a Russian card, or Russian phrases in a Hebrew one), when there is any:
         * Maccabi Dent says its Russian item in Russian, with the number as a word («…, нажмите девять», 06.12 16:28).
         */
        /**
         * How many buttons a card names: «press N» in the Hebrew (after [MenuWords.fix]) or in the Russian, whichever
         * finds more (0.24.6: one card of the call 18:25 held 1, 2, 3 and 7).
         */
        fun presses(hebrewWords: List<String>, russian: String): Int {
            val fixed = if (hebrewWords.isEmpty()) emptyList() else MenuWords.fix(hebrewWords.joinToString(" ")).split(" ")
            var he = 0
            for ((i, w) in fixed.withIndex()) {
                val joined = w.trim { c -> c in ".,?!…:;\"" }.startsWith("הקישו-") && MenuWords.digit(w) != null
                if (joined || MenuWords.isVerb(w) && i + 1 < fixed.size && MenuWords.digit(fixed[i + 1]) != null) he++
            }
            val ru = PRESS_RU.findAll(ruDigits(russian)).count()
            return maxOf(he, ru)
        }
        private val PRESS_RU = Regex("(?iu)(?:нажмите|наберите|нажми|выберите)\\s+(?:на\\s+)?(?:кнопку\\s+|цифру\\s+|клавишу\\s+)?[«\"]?[0-9*#]")

        fun parse(cardId: Int, hebrewWords: List<String>, russian: String, at: Double, spokenRu: String? = null): Item? =
            parseHebrew(cardId, hebrewWords, russian, at) ?: spokenRu?.takeIf { it.isNotBlank() }?.let { parseRussian(cardId, it, at) }

        /** A menu item said in Russian: «Для … нажмите девять.» or «Нажмите 9, чтобы …». */
        fun parseRussian(cardId: Int, spoken: String, at: Double): Item? {
            val text = ruDigits(spoken)
            val sentences = text.split(Regex("(?<=[.?!…])\\s+")).filter { it.isNotBlank() }
            for (s in sentences.asReversed()) {
                val t = s.trim().trimEnd('.', '!', '…', ' ')
                val after = PRESS_AFTER.find(t)?.takeIf { t.substring(it.range.last + 1).trim().trim('»', '"', ' ').isEmpty() }
                val digit = after?.groupValues?.get(2)?.firstOrNull()
                    // the button first only at the sentence's start: «Если нажмите девять раз…» is not an item
                    ?: PRESS_FIRST.find(t)?.takeIf { it.groupValues[2].isNotBlank() &&
                        t.substring(0, it.range.first).trim().trimEnd(',').lowercase() in setOf("", "пожалуйста") }?.groupValues?.get(1)?.firstOrNull()
                    ?: continue
                return Item(digit, label(s, digit), "", cardId, at, label(s, digit, Int.MAX_VALUE, keepLead = true))
            }
            return null
        }

        private val RU_DIGITS: Map<String, String> = buildMap {
            listOf("ноль нуль", "один одну единицу единица", "два двойку", "три тройку", "четыре четвёрку четверку",
                "пять пятёрку пятерку", "шесть шестёрку шестерку", "семь семёрку семерку", "восемь восьмёрку восьмерку",
                "девять девятку").forEachIndexed { digit, words -> for (w in words.split(" ")) put(w, digit.toString()) }
            for (w in listOf("звёздочку", "звездочку", "звёздочка", "звездочка")) put(w, "*")
            for (w in listOf("решётку", "решетку", "решётка", "решетка")) put(w, "#")
        }
        private val RU_PRESS_WORD = Regex("(?iu)((?:нажмите|наберите|нажми|выберите|нажав)\\s+(?:на\\s+)?(?:кнопку\\s+|цифру\\s+|клавишу\\s+)?[«\"]?)(\\p{L}+)")

        /** «нажмите девять» → «нажмите 9»; other words stay. */
        fun ruDigits(text: String): String = RU_PRESS_WORD.replace(text) { m ->
            val d = RU_DIGITS[m.groupValues[2].lowercase()]
            if (d != null) m.groupValues[1] + d else m.value
        }

        private fun parseHebrew(cardId: Int, hebrewWords: List<String>, russian: String, at: Double): Item? {
            if (hebrewWords.isEmpty()) return null
            val fixed = MenuWords.fix(hebrewWords.joinToString(" ")).split(" ")
            if (!MenuWords.button(hebrewWords)) return parseFirst(cardId, hebrewWords, fixed, russian, at)
            val digit = MenuWords.digit(fixed.last()) ?: return null
            // the Hebrew subject: the words before the verb, without «please»
            val verb = fixed.indexOfLast { MenuWords.isVerb(it) || it.trim { c -> c in ".,?!…:;\"" }.startsWith("הקישו-") }
            val subject = fixed.subList(0, maxOf(0, verb)).map { it.trim { c -> c in ".,?!…:;\"" } }
                .dropWhile { it in HEBREW_LEAD }.dropLastWhile { it in HEBREW_LEAD }
            val sentence = lastSentenceWith(russian, digit)
            return Item(digit, label(sentence, digit), subject.takeLast(6).joinToString(" "), cardId, at, label(sentence, digit, Int.MAX_VALUE, keepLead = true))
        }

        /** «הקישו 1 למוקד המידע»: the button first, its subject after it. */
        private fun parseFirst(cardId: Int, hebrewWords: List<String>, fixed: List<String>, russian: String, at: Double): Item? {
            val at1 = MenuWords.buttonFirst(hebrewWords)
            if (at1 < 0) return null
            val digit = MenuWords.digit(fixed[at1]) ?: return null
            val subject = fixed.subList(at1 + 1, fixed.size).map { it.trim { c -> c in ".,?!…:;\"" } }
                .filter { it.isNotEmpty() }.dropLastWhile { it in HEBREW_LEAD }
            if (subject.isEmpty()) return null
            val sentence = lastSentenceWith(russian, digit)
            return Item(digit, label(sentence, digit), subject.take(6).joinToString(" "), cardId, at, label(sentence, digit, Int.MAX_VALUE, keepLead = true))
        }

        /** The Russian sentence that names this digit, the whole text if none does. */
        private fun lastSentenceWith(russian: String, digit: Char): String {
            val sentences = russian.split(Regex("(?<=[.?!…])\\s+")).filter { it.isNotBlank() }
            return sentences.lastOrNull { it.contains(digit) } ?: russian
        }

        /** «Чтобы получить ссылку на приложение, нажмите 5.» → «Получить ссылку на приложение». */
        /** `keepLead`: «для …», «чтобы …» stay (0.24.4: said aloud, «девять — для перевода звонка…» is a sentence). */
        fun label(sentence: String, digit: Char, max: Int = MAX, keepLead: Boolean = false): String {
            val s = sentence.trim().trimEnd('.', '!', '…', ' ')
            val before = PRESS_AFTER.find(s)?.takeIf { it.groupValues[2].firstOrNull() == digit }?.groupValues?.get(1)
            val after = PRESS_FIRST.find(s)?.takeIf { it.groupValues[1].firstOrNull() == digit }?.groupValues?.get(2)
            var subject = listOfNotNull(before, after).map { clean(it, keepLead) }.firstOrNull { it.isNotEmpty() } ?: return ""
            if (subject.length > max) subject = subject.take(max).substringBeforeLast(' ') + "…"
            return subject.replaceFirstChar { it.uppercaseChar() }
        }

        /**
         * Only the subject: without «пожалуйста», a press verb the translator left in («нажмите на информационный
         * центр, затем нажмите на 2», Maccabi 29.11) and a dangling «затем».
         */
        private fun clean(text: String, keepLead: Boolean = false): String {
            var t = text.trim()
            t = PLEASE.replace(t, "")
            t = VERB_LEAD.replace(t, "")
            t = THEN_TAIL.replace(t, "")
            if (!keepLead) t = LEAD.replace(t.trim(), "")
            return t.trim().trim(',', ':', '—', '–', '-', ' ', '«', '»', '"')
        }

        private val PLEASE = Regex("(?iu)^пожалуйста[,!]?\\s*")
        private val VERB_LEAD = Regex("(?iu)^(?:нажмите|наберите|нажми|выберите)\\s+(?:на\\s+)?")
        private val THEN_TAIL = Regex("(?iu)[,\\s]+(?:затем|потом|после этого)$")

        const val MAX = 48

        /** The button as a word, for speaking: «девять», «звёздочка». */
        fun spokenDigit(d: Char): String = when (d) {
            in '0'..'9' -> listOf("ноль", "один", "два", "три", "четыре", "пять", "шесть", "семь", "восемь", "девять")[d - '0']
            '*' -> "звёздочка"
            '#' -> "решётка"
            else -> d.toString()
        }
    }
}
