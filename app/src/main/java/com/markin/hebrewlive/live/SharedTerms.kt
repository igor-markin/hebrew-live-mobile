package com.markin.hebrewlive.live

import tirgum.core.Index
import tirgum.core.formAfter
import tirgum.core.normalize

/**
 * The dictionary shared with Tirgum for Android and Tirgum for Chrome (igor-markin/tirgum-core, spec/MATCHING.md). It
 * works inside [Terms]: the older entries go first, then the shared terms are looked for in what is left.
 *
 * A term of scope `inline-forced` goes on as a mark ([Terms.markOf]) and becomes its Russian after the translation, in the
 * case the Russian word before the mark asks for («от налоговой», «в Хайфе»). A term of scope `inline-english` is replaced
 * by its English in place. A prefix letter before the term stays apart from the mark («מ 9301»); ה goes with the term.
 * Terms that are only `whole` (menu labels) or `whole+hint` are not used here.
 */
object SharedTerms {
    @Volatile private var index: Index? = null

    /**
     * A mark's entry in the Russian list: this letter, `q` (the mark stands alone in quotes) or `p`, and the Hebrew of the
     * term; [resolve] makes the Russian of it once the translation is there.
     */
    private const val PLACE = '\u0002'

    fun quoted(entry: String) = entry.length > 1 && entry[0] == PLACE && entry[1] == 'q'

    /** The dictionary file (assets/tirgum-core/terms.tsv). Without it the app works as before. */
    fun load(tsv: String) {
        index = Index(tsv)
    }

    fun isLoaded() = index != null

    /** No dictionary (the tests put the app back as it was). */
    fun unload() {
        index = null
    }

    /**
     * [text] with the shared terms replaced. Each mark gets the number [first] + the size of [ru] and its entry is added
     * to [ru]. A text with Hebrew points is left alone (the reader works on the text without them, so positions differ).
     */
    fun mark(text: String, ru: MutableList<String>, first: Int): String {
        val idx = index ?: return text
        if (normalize(text).length != text.length) return text
        val plan = idx.plan(text, "speech")
        if (plan.matches.isEmpty()) return text
        val out = StringBuilder()
        var at = 0
        for (m in plan.matches) {
            // a prefix stays in front as its own word, except ה, which goes with the term (tirgum-core spec/PREFIX-MEASUREMENT.md)
            val keep = if (m.pre.endsWith("ה")) m.pre.dropLast(1) else m.pre
            val from = m.s - m.pre.length
            val body = when (m.scope) {
                "inline-forced" -> {
                    // a bare mark at the start of a sentence makes the model read the verb after it as a command:
                    // in quotes the verb stays in the past tense (tirgum-core measurement m7)
                    val initial = keep.isEmpty() && text.substring(0, from).isBlank()
                    ru += PLACE.toString() + (if (initial) "q" else "p") + m.he
                    val mark = Terms.markOf(first + ru.size - 1)
                    if (initial) "\"$mark\"" else mark
                }
                "inline-english" -> m.en
                else -> null
            } ?: continue
            out.append(text, at, from)
            if (keep.isNotEmpty()) out.append(keep).append(' ')
            out.append(body)
            at = m.e
        }
        return out.append(text, at, text.length).toString()
    }

    /** What stands in the Russian for a mark's entry; [before] is the Russian text in front of the mark. */
    fun resolve(entry: String, before: String): String {
        if (entry.isEmpty() || entry[0] != PLACE) return entry
        val he = entry.substring(2)
        val t = index?.termFor(he, "speech") ?: return he
        return formAfter(t, before)
    }
}
