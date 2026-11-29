package com.markin.hebrewlive.live

import org.json.JSONObject

/**
 * The owner's own words: names and terms with the translations he wants. Port of the desktop's
 * vocabulary.py (`load`, `heard`). The list comes from the desktop app's vocabulary.json and is built
 * into the APK from a file outside the repository (it holds family names).
 */
class Vocabulary(val entries: List<Entry>) {
    data class Entry(val he: String, val ru: String)

    /** This list and then the [BUILT_IN] names it does not have. */
    fun withBuiltIn(): Vocabulary = Vocabulary(entries + BUILT_IN.filter { b -> entries.none { it.he == b.he } })

    /**
     * (Hebrew as it stands in [text], translation) of the entries that occur in [text], for the live
     * translation. The recognizer's split of a name does not matter («מכבי דנט», «מכבי-דנט» and «מכבידנט»
     * are one entry), and a word said once serves one entry: the one higher in the list.
     */
    fun heard(text: String, limit: Int = TRANSLATOR_TERMS): List<Pair<String, String>> {
        val words = text.split(Regex("\\s+")).filter { it.isNotEmpty() }.map(::bare)
        val solid = words.map(::squeeze)
        val used = HashSet<Int>()
        val found = mutableListOf<Pair<String, String>>()
        for (entry in entries) {
            val goal = squeeze(entry.he.replace(" ", ""))
            if (entry.ru.isEmpty() || goal.isEmpty() || found.size == limit) continue
            for (start in words.indices) {
                var span: IntRange? = null
                for (end in start + 1..minOf(start + SPLIT, words.size)) {
                    if (glued(solid.subList(start, end).joinToString(""), goal, solid[start])) {
                        span = start until end
                        break
                    }
                }
                if (span != null && span.none { it in used }) {
                    used.addAll(span)
                    val prefix = solid.subList(start, span.last + 1).joinToString("").length - goal.length
                    found += words.subList(start, span.last + 1).joinToString(" ").substring(prefix) to entry.ru
                    break
                }
            }
        }
        return found
    }

    companion object {
        const val TRANSLATOR_TERMS = 8   // terms of one phrase handed to the translator
        const val SPLIT = 4              // words the recognizer may have split one entry into
        const val PREFIXES = "ובלהמכש"  // "and", "in", "to", "the", "from", "as", "that" are glued to the word
        val EMPTY = Vocabulary(emptyList())

        /**
         * Names that come up in the calls, so that they are spelled the same every time; the owner's list goes
         * first and wins over these.
         */
        val BUILT_IN = listOf(
            Entry("מכבי דנט", "Маккаби Дент"),
            Entry("מכבי פארם", "Маккаби Фарм"),
            Entry("מכבי", "Маккаби"),
            // Maccabi Dent menu, Pixel 29.11: «נציג אסותא» → «представитель компании "Эсата"».
            Entry("אסותא", "Ассута"),
            // Phone-menu words the small model got wrong (Maccabi *3555, Pixel 28.11: «בשפה העברית» → «на английском»).
            Entry("בשפה העברית", "на иврите"),
            Entry("זימון תורים", "запись к врачу"),
            Entry("התפתחות הילד", "развитие ребёнка"),
            Entry("אישורי מחלה", "больничные"),
            Entry("חידוש מרשם", "продление рецепта"),
            Entry("רפואה דחופה", "неотложная помощь"),
            Entry("כללית", "Клалит"),
            Entry("מאוחדת", "Меухедет"),
            Entry("לאומית", "Леумит"),
            Entry("רמת גן", "Рамат-Ган"),
            Entry("באר שבע", "Беэр-Шева"),
            Entry("כרמיאל", "Кармиэль"),
            Entry("חיפה", "Хайфа"),
            Entry("תל אביב", "Тель-Авив"),
            Entry("ירושלים", "Иерусалим"),
            Entry("פתח תקווה", "Петах-Тиква"),
            Entry("ראשון לציון", "Ришон-ле-Цион"),
        )

        private fun clean(text: String) = text.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
        private fun bare(word: String) = word.trim { it in ".,?!…:;\"'()[]-–—" }
        private fun squeeze(word: String) = word.replace("-", "").replace("־", "").replace("\"", "").replace("״", "")

        /** `word` is `goal`, or `goal` with one or two glued prefix letters inside its first word. */
        private fun glued(word: String, goal: String, first: String): Boolean {
            if (!word.endsWith(goal)) return false
            val prefix = word.substring(0, word.length - goal.length)
            return prefix.length <= 2 && prefix.length < first.length && prefix.all { it in PREFIXES }
        }

        /** Entries in priority order; an unreadable list is an empty vocabulary, never a failed call. */
        fun parse(json: String): Vocabulary = try {
            val items = JSONObject(json).getJSONArray("entries")
            val entries = mutableListOf<Entry>()
            for (i in 0 until items.length()) {
                val item = items.getJSONObject(i)
                val entry = Entry(clean(item.optString("he")), clean(item.optString("ru")))
                if (entry.he.isNotEmpty() && entries.none { it.he == entry.he }) entries += entry
            }
            Vocabulary(entries)
        } catch (_: Exception) {
            EMPTY
        }
    }
}
