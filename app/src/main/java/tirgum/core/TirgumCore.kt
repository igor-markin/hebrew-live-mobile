// Dictionary term matching, version 1. The definition is spec/MATCHING.md; TypeScript does the same in ts/.
package tirgum.core

class Term(val he: String, val ru: String, val en: String, val scope: String, val register: String, val prefix: Boolean, val forms: List<String>, val key: List<String>)
class Match(val s: Int, val e: Int, val pre: String, val he: String, val ru: String, val en: String, val scope: String)
class Plan(val norm: String, val whole: String?, val matches: List<Match>)
class Tok(val s: Int, val e: Int, val t: String)

fun normalize(t: String): String {
    val o = StringBuilder()
    for (ch in t) {
        val c = ch.code
        if ((c in 0x591..0x5bd) || c == 0x5bf || c == 0x5c1 || c == 0x5c2 || c == 0x5c4 || c == 0x5c5 || c == 0x5c7) continue
        if (c == 0x5f4 || c == 0x201c || c == 0x201d) o.append('"')
        else if (c == 0x5f3 || c == 0x2018 || c == 0x2019) o.append('\'')
        else if (c == 0x5be || c == 0x2013 || c == 0x2014) o.append('-')
        else if (c in 65..90) o.append((c + 32).toChar())
        else o.append(ch)
    }
    return o.toString()
}

// prefix letter sequences cut off before a term (spec/MATCHING.md, section 4), shortest first
val PREFIXES = listOf("ו", "ה", "ב", "כ", "ל", "מ", "ש",
    "וה", "וב", "ול", "ומ", "וכ", "וש", "שה", "שב", "של", "שמ", "שכ", "כש", "בה", "לה", "מה", "כה",
    "ושה", "וכש", "ובה", "ולה", "ומה", "וכה", "ושב", "ושל", "ושמ")

private fun isLetter(c: Int) = (c in 0x5d0..0x5ea) || (c in 97..122) || (c in 48..57)
private fun isInner(c: Int) = c == 34 || c == 39 || c == 45
private fun isSpace(c: Int) = c == 32 || c == 9 || c == 10 || c == 13 || c == 11 || c == 12 || c == 0xa0

fun tokenize(n: String): List<Tok> {
    val r = ArrayList<Tok>()
    var i = 0
    while (i < n.length) {
        if (!isLetter(n[i].code)) { i++; continue }
        var j = i + 1
        while (j < n.length) {
            val c = n[j].code
            if (isLetter(c)) j++
            else if (isInner(c) && j + 1 < n.length && isLetter(n[j + 1].code)) j += 2
            else break
        }
        r.add(Tok(i, j, n.substring(i, j)))
        i = j
    }
    return r
}

private fun spaceOnly(n: String, from: Int, to: Int): Boolean {
    for (k in from until to) if (!isSpace(n[k].code)) return false
    return true
}

class Index(tsv: String) {
    val terms = ArrayList<Term>()
    private val wholeMap = HashMap<String, MutableList<Term>>()
    private val inlineMap = HashMap<String, MutableList<Term>>()
    var unindexable = 0

    init {
        val lines = tsv.split("\n")
        val head = lines[0].split("\t")
        val ih = head.indexOf("he"); val ir = head.indexOf("ru"); val ie = head.indexOf("en")
        val isc = head.indexOf("scope"); val ig = head.indexOf("register"); val ip = head.indexOf("prefix"); val ifo = head.indexOf("forms")
        for (li in 1 until lines.size) {
            if (lines[li].isBlank()) continue
            val f = lines[li].split("\t")
            val he = normalize(f[ih])
            val toks = tokenize(he)
            var ok = toks.isNotEmpty() && toks[0].s == 0 && toks[toks.size - 1].e == he.length
            var k = 1
            while (ok && k < toks.size) { if (!spaceOnly(he, toks[k - 1].e, toks[k].s)) ok = false; k++ }
            if (!ok) { unindexable++; continue }
            val t = Term(f[ih], f[ir], f.getOrElse(ie) { "" }, f[isc], f[ig], ip < 0 || f[ip] != "no", if (ifo >= 0 && f.getOrElse(ifo) { "" }.isNotEmpty()) f[ifo].split("|") else emptyList(), toks.map { it.t })
            terms.add(t)
            if (t.scope == "whole" || t.scope == "whole+hint") wholeMap.getOrPut(t.key.joinToString(" ")) { ArrayList() }.add(t)
            if (t.scope != "whole") inlineMap.getOrPut(t.key[0]) { ArrayList() }.add(t)
        }
        for (l in inlineMap.values) l.sortByDescending { it.key.size } // stable: first row stays first among equals
    }

    private fun pick(c: List<Term>, register: String): Term {
        for (want in listOf(register, "any")) for (t in c) if (t.register == want) return t
        return c[0]
    }

    // the longest terms whose first token is `first` and whose other tokens follow toks[i] with white space only
    private fun find(n: String, toks: List<Tok>, i: Int, first: String, prefixed: Boolean): Pair<List<Term>, Int>? {
        val cands = inlineMap[first] ?: return null
        var hit: MutableList<Term>? = null
        var len = 0
        for (t in cands) {
            val L = t.key.size
            if (hit != null && L < len) break
            if (prefixed && !t.prefix) continue
            if (i + L > toks.size) continue
            var ok = true
            var k = 1
            while (ok && k < L) {
                if (toks[i + k].t != t.key[k] || !spaceOnly(n, toks[i + k - 1].e, toks[i + k].s)) ok = false
                k++
            }
            if (ok) { if (hit == null) { hit = ArrayList(); len = L }; hit.add(t) }
        }
        return if (hit == null) null else Pair(hit, len)
    }

    fun termFor(he: String, register: String): Term? {
        val toks = tokenize(normalize(he))
        if (toks.isEmpty()) return null
        val c = inlineMap[toks[0].t] ?: return null
        val key = toks.joinToString(" ") { it.t }
        val same = c.filter { it.key.joinToString(" ") == key }
        return if (same.isEmpty()) null else pick(same, register)
    }

    fun plan(text: String, register: String): Plan {
        val n = normalize(text)
        val toks = tokenize(n)
        var whole: String? = null
        if (toks.isNotEmpty()) {
            var ok = true
            var k = 1
            while (ok && k < toks.size) { if (!spaceOnly(n, toks[k - 1].e, toks[k].s)) ok = false; k++ }
            if (ok) {
                val c = wholeMap[toks.joinToString(" ") { it.t }]
                if (c != null) whole = pick(c, register).ru
            }
        }
        val matches = ArrayList<Match>()
        var i = 0
        while (i < toks.size) {
            var hit = find(n, toks, i, toks[i].t, false)
            var pre = ""
            if (hit == null) {
                val w = toks[i].t
                for (p in PREFIXES) {
                    if (w.length >= p.length + 2 && w.startsWith(p)) {
                        hit = find(n, toks, i, w.substring(p.length), true)
                        if (hit != null) { pre = p; break }
                    }
                }
            }
            if (hit != null) {
                val t = pick(hit.first, register)
                matches.add(Match(toks[i].s + pre.length, toks[i + hit.second - 1].e, pre, t.he, t.ru, t.en, t.scope))
                i += hit.second
            } else i++
        }
        return Plan(n, whole, matches)
    }
}

fun jstr(s: String): String {
    val o = StringBuilder("\"")
    for (ch in s) {
        val c = ch.code
        if (c == 34) o.append("\\\"")
        else if (c == 92) o.append("\\\\")
        else if (c < 32) o.append("\\u").append(c.toString(16).padStart(4, '0'))
        else o.append(ch)
    }
    return o.append('"').toString()
}

fun planJson(p: Plan): String {
    val m = p.matches.joinToString(",") { """{"s":${it.s},"e":${it.e},"pre":${jstr(it.pre)},"he":${jstr(it.he)},"ru":${jstr(it.ru)},"en":${jstr(it.en)},"scope":${jstr(it.scope)}}""" }
    return """{"norm":${jstr(p.norm)},"whole":${if (p.whole == null) "null" else jstr(p.whole)},"matches":[$m]}"""
}

// ---- Case of a Russian term after a preposition (spec/MATCHING.md, section 6) ----

private val CASE_OF: Map<String, Int> = HashMap<String, Int>().also { m -> // 0 gent, 1 datv, 2 accs, 3 ablt, 4 loct
    for (w in "без для до из из-за из-под кроме около от после против ради вместо возле вокруг у среди мимо внутри вне помимо насчёт относительно путём посредством вследствие ввиду".split(" ")) m[w] = 0
    for (w in "к ко по согласно благодаря вопреки навстречу".split(" ")) m[w] = 1
    for (w in "через про сквозь за".split(" ")) m[w] = 2
    for (w in "с со над надо перед передо между под".split(" ")) m[w] = 3
    for (w in "о об обо при".split(" ")) m[w] = 4
}
private val DATIVE_VERB: Set<String> = "звоню звонил звонила звонит звонят позвонил позвонила позвоню позвонит позвонить звонить помогаю помогает помогла помог помочь отвечает ответил ответила ответить".split(" ").toSet()
private val MOTION: Set<String> = "пошёл пошел пошла пошли иду идём идем идти идут ходил ходила ходили еду едем едут ехать поеду поедем поехал поехала поехали приехал приехала приехали приеду приедем приехать ездил ездила езжу отправил отправила отправили отправлю отправляю отправлен отправлена отправить направил направила направлен направлена направляюсь обратился обратилась обратился обращусь обратиться подал подала подали подам подать подаю записал записала записали записан записана записаться запишусь вернулся вернулась вернусь вернуться возвращаюсь прийти придти пришёл пришел пришла пришли приду зашёл зашел зашла зайду заеду звоню звонил звонила позвонил позвонила позвоню позвонить звонить поступил поступила поступить попасть попал попала лечу летел летела полетел вошёл вошел войти вступил вступить перейти перешёл перевёл перевела перевести сдал сдала сдать положить войди войдите зайди зайдите иди идите приезжай приезжайте позвони позвоните отправь отправьте подай подайте повезли повёз повез повезла везу везём привёз привез привезли отвёз отвез отвезли".split(" ").toSet()

// the words before a mark without punctuation, as written (case kept), at most `n` from the end
private fun rawWords(before: String, n: Int): List<String> {
    val out = ArrayList<String>()
    for (w in before.split(Regex("[ \\t\\n\\r\\u00a0]+"))) {
        val x = StringBuilder()
        for (c in w) if ("«»\"'“”„()[]{}.,;:!?…—–".indexOf(c) < 0) x.append(c)
        if (x.isNotEmpty()) out.add(x.toString())
    }
    return if (out.size > n) out.subList(out.size - n, out.size) else out
}

private fun lastWords(before: String): List<String> = rawWords(before, 4).map { it.lowercase() }

// two-word prepositions that take the genitive (version 4)
private val COMPOUND_GEN: Set<String> = setOf("в отношении", "в ходе", "в рамках", "в течение", "в результате", "со стороны", "в адрес",
    "в пользу", "в честь", "в качестве", "в лице", "во время", "в составе", "в преддверии", "в интересах")
// endings of a title noun in the case its preposition asks for: «с канцлером», «от министра», «к послу»
private val TITLE_END: Map<Int, Regex> = mapOf(0 to Regex("(а|я)$"), 1 to Regex("(у|ю)$"), 3 to Regex("(ом|ем|ём|ой|ей)$"))

private fun isUpper(w: String): Boolean { val c = w[0]; return c != c.lowercaseChar() && c == c.uppercaseChar() }

// 0..4 as in CASE_OF, or -1 for the nominative (nothing known)
fun caseBefore(before: String): Int {
    val ws = lastWords(before)
    if (ws.isEmpty()) return -1
    val last = ws[ws.size - 1]
    if (ws.size >= 2 && COMPOUND_GEN.contains(ws[ws.size - 2] + " " + last)) return 0
    if (last == "в" || last == "во" || last == "на") {
        for (i in 0 until ws.size - 1) if (MOTION.contains(ws[i])) return 2
        return 4
    }
    if (DATIVE_VERB.contains(last)) return 1
    return CASE_OF[last] ?: titleCase(before)
}

// «с канцлером Германии 9301»: the mark stands beside a title noun, after at most two names in the genitive
// (capitalised words); it takes the case of the title when the title has the ending of its preposition's case
private fun titleCase(before: String): Int {
    val raw = rawWords(before, 5)
    var i = raw.size - 1
    var skipped = 0
    while (i > 0 && skipped < 2 && isUpper(raw[i])) { i--; skipped++ }
    if (i < 1) return -1
    val title = raw[i].lowercase()
    val c = CASE_OF[raw[i - 1].lowercase()] ?: return -1
    val end = TITLE_END[c] ?: return -1
    return if (end.containsMatchIn(title)) c else -1
}

fun formAfter(t: Term, before: String): String {
    val c = caseBefore(before)
    return if (c < 0 || t.forms.size != 5) t.ru else t.forms[c]
}

// «в 9301 году»: the second model reads a mark after «в» as a year and adds «году»; the term is never a year,
// so the word goes (journal of Tirgum 1.0.12: «в Тель-Авиве году», «в Хайфе году»). Returns how many characters to skip.
private val YEAR_AFTER = Regex("^ (году|года|г\\.)(?![\\p{L}\\p{N}])")

fun yearAfter(rest: String): Int = YEAR_AFTER.find(rest)?.value?.length ?: 0

fun fill(out: String, mark: String, t: Term): String {
    val res = StringBuilder()
    var from = 0
    while (true) {
        val at = out.indexOf(mark, from)
        if (at < 0) break
        res.append(out, from, at)
        res.append(formAfter(t, res.toString()))
        from = at + mark.length
        from += yearAfter(out.substring(from))
    }
    return res.append(out.substring(from)).toString()
}
