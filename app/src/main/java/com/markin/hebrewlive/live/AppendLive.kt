package com.markin.hebrewlive.live

import java.util.concurrent.LinkedBlockingQueue

/** One Hebrew word as the recognizer wrote it: `end` and `shown` are seconds on the audio clock. */
class Word(var text: String, var end: Double) {
    var shown = 0.0
}

/** One card on screen: Hebrew words and their translation, both only ever added to. */
class Card(val id: Int, val start: Double, val source: String) {
    val words = mutableListOf<Word>()
    /** Translation words shown. */
    val out = mutableListOf<String>()
    /** Hebrew words the shown translation covers. */
    var covered = 0
    /** Where the open sentence starts in words / out. */
    var base = 0
    var baseOut = 0
    /** (start, end) of the «(Уточнение: …)» in out. */
    val notes = mutableListOf<IntArray>()
    /** (words heard, upto) of a call that added nothing: not again. */
    var tried: Pair<Int, Int>? = null
    /** The sentence end the model wanted after the shown words. */
    var endMark: String? = null
    var closing = false
    var closed = false
    var reason: String? = null
    /** It ends with the number of a menu button (MenuWords). */
    var button = false
    /** A pause came before its sentence ended: see [AppendLive.join]. */
    var held = false

    /** The Hebrew words from `start` to `end` as the translator and the checks get them. */
    fun hebrew(start: Int = 0, end: Int? = null): String {
        val stop = minOf(end ?: words.size, words.size)
        val text = words.subList(minOf(start, stop), stop).joinToString(" ") { it.text }
        if (text.isEmpty() || !MenuWords.enabled) return text
        val fixed = MenuWords.fix(text)
        val whole = end == null || end >= words.size
        return if (button && whole && !LiveText.SENTENCE.containsMatchIn(fixed)) fixed.trimEnd(',', ';', ':') + "." else fixed
    }

    fun hebrewText() = words.joinToString(" ") { it.text }
    fun russianText() = out.joinToString(" ")
}

/**
 * Append-only live screen: shown Hebrew and shown translation are never changed. Port of the desktop's
 * append_live.py (AppendProcessor) for the phone.
 *
 * Hebrew comes word by word from the streaming zipformer. The open sentence is translated by MiLMMT
 * continuing the translation already shown ([ClauseMt]), so a shown translation is never redone. A call is
 * made when a clause ends (comma, ;, :) and a word after it is heard, up to that clause; or, without a clause
 * end, when the first untranslated word would otherwise miss [deadline] seconds, up to all but the last word.
 * A sentence end or a pause closes the card with a call that translates the rest. A live call also stops
 * before a number or a day the Hebrew has not said. When a card closes with a number or a day that does not
 * match its Hebrew, the sentence is translated once more as a whole and, if that matches better, added as
 * «(Уточнение: …)».
 *
 * The recognizer's endpoint stands in for the desktop's pause detector. Thread safety: every public call
 * takes the engine's lock; the model runs on its own thread.
 */
class AppendLive(
    private val mt: ClauseMt,
    private val listener: Listener,
    val join: Double = PAUSE_JOIN,
    private val now: () -> Double = { System.nanoTime() / 1e9 },
) {
    interface Listener {
        fun onCard(card: Card)
        fun trace(event: String, fields: Map<String, Any?>)
    }

    private val lock = Object()
    private val jobs = LinkedBlockingQueue<Job>()
    private class Job(val card: Card?, val upto: Int, val why: String, val stopWorker: Boolean = false)

    /** (words, seconds) of recent translation calls. */
    private val timings = ArrayDeque<Pair<Int, Double>>()
    @Volatile private var busy = false
    private val cards = mutableListOf<Card>()
    /** Finished sentences (Hebrew, translation, input): context for the next calls on the same input. */
    private class Done(val he: String, val ru: String, val source: String)
    private val pairs = mutableListOf<Done>()
    private fun contextFor(c: Card) = pairs.filter { it.source == c.source }.takeLast(LiveSettings.context).map { it.he to it.ru }
    private var card: Card? = null
    private var counter = 0
    /** Audio clock: audio seconds = now() - clock. */
    @Volatile private var clock: Double? = null
    private var source = ""
    @Volatile var cancelled = false
        private set

    // the recognizer stream
    private var seen = 0
    private var current: Word? = null
    private var idle = 0
    private var streamStart = 0.0

    /** Lag of every word's translation (seconds from the end of the word in the audio), for the screen. */
    private val lags = ArrayDeque<Double>()
    fun lagSnapshot(): List<Double> = synchronized(lock) { lags.toList() }

    private val worker = Thread({ translateLoop() }, "append-mt").apply {
        isDaemon = true
        start()
    }

    init {
        mt.cancelled = { cancelled }
    }

    fun audioNow(): Double = clock?.let { now() - it } ?: 0.0

    /** The audio clock: `audioSeconds` of audio have been heard by now. */
    fun setClock(audioSeconds: Double) {
        clock = now() - audioSeconds
    }

    /** The input changed (microphone ↔ call): close what is open, and no context crosses over. */
    fun setSource(label: String) {
        synchronized(lock) {
            if (label == source) return
            if (source.isNotEmpty()) closeAll("input")
            source = label
        }
    }

    /**
     * The recognizer's result for the current stream. `streamStart`: audio seconds where the stream (since its
     * last reset) began; `decoded`: the recognizer decoded audio for this call.
     */
    fun collect(tokens: Array<String>, timestamps: FloatArray, streamStart: Double, decoded: Boolean,
                final: Boolean = false, reason: String? = null, pause: Boolean = false) {
        synchronized(lock) {
            this.streamStart = streamStart
            val fresh = tokens.size > seen
            val done = mutableListOf<Word>()
            for (k in seen until tokens.size) {
                val token = tokens[k]
                val stamp = timestamps.getOrElse(k) { timestamps.lastOrNull() ?: 0f }
                val piece = token.replace('▁', ' ').trim()
                if (LiveText.PUNCTUATION.matches(piece)) {
                    // «תור ,»: the mark ends the word before it, it is not a word of its own
                    val open = current
                    if (open != null) { open.text += piece; continue }
                    if (done.isNotEmpty()) { done.last().text += piece; continue }
                    punctuate(piece)
                    continue
                }
                val spaced = token.startsWith(" ") || token.startsWith("▁")
                if (current == null && done.isEmpty() && !spaced && glue(token, stamp)) continue
                if (spaced && current != null) {
                    done += current!!
                    current = null
                }
                val word = current ?: Word("", 0.0).also { current = it }
                word.text += piece
                word.end = streamStart + stamp + .04
            }
            seen = tokens.size
            // A word goes on in the next token unless that one starts with a space: it is finished when the next
            // word starts, at a pause, or after two decoded chunks that brought nothing.
            idle = if (fresh) 0 else idle + if (decoded) 1 else 0
            if (current != null && (final || idle >= 2)) {
                done += current!!
                current = null
            }
            val words = done.filter { it.text.isNotEmpty() }
            if (words.isNotEmpty()) show(words)
            chunk(final, reason, pause)
        }
    }

    /** The recognizer's stream was reset after an endpoint: token numbering starts again. */
    fun streamReset() = synchronized(lock) {
        seen = 0
        idle = 0
    }

    /** Called every ~100 ms: deadlines and held cards are checked against the clock. */
    fun tick() = synchronized(lock) {
        if (clock != null && !cancelled) {
            expire()
            schedule()
        }
    }

    /**
     * A token without a space right after a pause goes on the open card's last word: the pause detector took the
     * quiet end of a word for silence («בבית הכר» and then «ם.», Maccabi call 26.11).
     */
    private fun glue(token: String, stamp: Float): Boolean {
        val c = card ?: return false
        if (c.closing || c.closed || c.words.isEmpty()) return false
        val word = c.words.last()
        val end = streamStart + stamp + .04
        if (end - word.end !in 0.0..GLUE) return false
        word.text += token.replace('▁', ' ').trim()
        word.end = end
        publish(c)
        listener.trace("append_glued", mapOf("card" to c.id))
        return true
    }

    private fun show(words: List<Word>) {
        val t = audioNow()
        val touched = mutableListOf<Card>()
        for (word in words) {
            val open = card
            if (open != null && open.held && !open.closing && word.end - open.words.last().end > join) {
                release(open, "silence")   // a word after a real pause: a card of its own
            }
            if (card == null || card!!.closing) {
                counter++
                val c = Card(counter, word.end, source)
                card = c
                cards += c
            }
            val c = card!!
            word.shown = t
            c.words += word
            c.held = false   // the speaker went on right after the pause: the same card
            if (c !in touched) touched += c
            c.button = MenuWords.enabled && MenuWords.button(c.words.map { it.text })
            if (c.button || LiveText.SENTENCE.containsMatchIn(word.text)) {
                c.closing = true
                c.reason = "sentence"
            }
        }
        for (c in touched) if (!c.closed) publish(c)
        listener.trace("append_words", mapOf("count" to words.size, "he" to words.joinToString(" ") { it.text },
            "lags" to words.map { Math.round(maxOf(0.0, t - it.end) * 1000) / 1000.0 }))
    }

    /** A punctuation token after its word was shown: it ends that word; with no open card it is dropped. */
    private fun punctuate(mark: String) {
        val c = card ?: return
        if (c.closed || c.words.isEmpty()) return
        c.words.last().text += mark
        if (LiveText.SENTENCE.containsMatchIn(mark) && !c.closing) {
            c.closing = true
            c.reason = "sentence"
        }
        publish(c)
    }

    /** A pause (final) closes the card, or holds it open when its sentence has not ended; then a call if one is due. */
    private fun chunk(final: Boolean, reason: String?, pause: Boolean) {
        val c = card
        if (final && c != null && !c.closing) {
            if (pause && reason == "silence" && join > 0 && c.words.isNotEmpty()) {
                c.held = true
            } else {
                c.closing = true
                c.reason = reason ?: "pause"
            }
        }
        expire()
        schedule()
    }

    private fun release(c: Card, reason: String) {
        c.held = false
        c.closing = true
        c.reason = reason
    }

    /** A held card closes when no word close enough to go on in it can come any more. */
    private fun expire() {
        val c = card ?: return
        if (c.held && !c.closing && c.words.isNotEmpty() && audioNow() - c.words.last().end >= join + HOLD_LAG) {
            release(c, "silence")
        }
    }

    /** New Russian words a call may add for `n` Hebrew words when more Hebrew is in view (median 1.33 per word on the journals). */
    private fun frontierWords(n: Int) = Math.ceil(FRONTIER_RATIO * n).toInt() + 1

    /** Seconds a call for `words` Hebrew words is expected to take: the slowest recent rate. */
    private fun estimate(words: Int): Double {
        val perWord = (listOf(.12) + timings.map { (n, seconds) -> (seconds - .25) / maxOf(1, n) }).max()
        return .25 + perWord * words
    }

    /** (upto, why) of the call the open card needs now, or null. */
    private fun due(c: Card): Pair<Int, String>? {
        val words = c.words
        val uncovered = words.subList(c.covered, words.size)
        if (uncovered.isEmpty()) return null
        if (c.held) return words.size to "pause"
        val clause = (0 until uncovered.size - 1).lastOrNull { LiveText.CLAUSE.containsMatchIn(uncovered[it].text) }
        if (clause != null) return c.covered + clause + 1 to "clause"
        val t = audioNow()
        if (t + estimate(uncovered.size) + SAFETY >= uncovered[0].end + LiveSettings.deadline) {
            // all but the last word; the last one too once it is the only one left and no newer word came for QUIET s
            val alone = uncovered.size == 1 && t - uncovered[0].shown >= QUIET
            return words.size - (if (alone) 0 else 1) to "deadline"
        }
        return null
    }

    /** Hand the translator its next call while it is idle: the oldest card that is over gets its last call, else the open card one if due. */
    private fun schedule() {
        if (busy || cancelled) return
        for (c in cards) {
            if (c.closed) continue
            if (c.closing) {
                busy = true
                jobs.add(Job(c, -1, "close"))
                return
            }
            val (upto, why) = due(c) ?: return
            if (upto <= c.covered || c.tried == (c.words.size to upto)) return
            busy = true
            jobs.add(Job(c, upto, why))
            return
        }
    }

    private fun publish(c: Card) = listener.onCard(c)

    private fun close(c: Card) {
        if (c.closed) return
        c.closed = true
        cards.remove(c)
        publish(c)
        listener.trace("card_closed", mapOf("card" to c.id, "reason" to c.reason, "he" to c.hebrewText(), "ru" to c.russianText(),
            "start_audio_s" to c.start, "end_audio_s" to c.words.lastOrNull()?.end))
    }

    // ---- translation -----------------------------------------------------------------

    private fun translateLoop() {
        while (true) {
            val job = jobs.take()
            if (job.stopWorker) return
            val c = job.card!!
            try {
                translate(c, job.upto, job.why)
            } catch (e: Throwable) {   // a failed call must not stop the screen
                listener.trace("append_failed", mapOf("error" to e.javaClass.simpleName, "detail" to e.message?.take(200),
                    "where" to e.stackTrace.firstOrNull()?.let { "${it.fileName}:${it.lineNumber}" }))
                synchronized(lock) {
                    if (job.why == "close" && !c.closed) close(c) else c.tried = c.words.size to job.upto
                }
            } finally {
                synchronized(lock) {
                    busy = false
                    schedule()
                    if (!busy) (lock as Object).notifyAll()
                }
            }
        }
    }

    /**
     * The model ended its sentence after the shown words while the Hebrew went on: end the translation's sentence
     * there and go on with the rest of the Hebrew as a new sentence, the finished pair as context.
     */
    private fun split(c: Card): Triple<String, String, List<Pair<String, String>>> {
        c.out[c.out.size - 1] = c.out.last() + c.endMark
        val hebrew = c.hebrew(c.base, c.covered)
        val shown = c.out.subList(c.baseOut, c.out.size).joinToString(" ")
        val before = contextFor(c)
        pairs += Done(hebrew, shown, c.source)
        c.base = c.covered
        c.baseOut = c.out.size
        c.endMark = null
        return Triple(hebrew, shown, before)
    }

    private fun translate(c: Card, upto0: Int, why: String) {
        val began = System.nanoTime()
        val close = why == "close"
        var ended: Triple<String, String, List<Pair<String, String>>>? = null
        synchronized(lock) {
            if (c.endMark != null && c.out.isNotEmpty() && c.covered > c.base) ended = split(c)
            c.endMark = null
        }
        ended?.let { (hebrew, shown, before) ->
            val (better, piece) = if (LiveSettings.recheckSplit) recheck(c, hebrew, shown, before, "split") else "" to ""
            if (piece.isNotEmpty()) synchronized(lock) {
                note(c, piece)
                pairs[pairs.size - 1] = Done(hebrew, better, c.source)
                publish(c)
            }
        }
        val words: List<Word>
        val text: String
        val forced: String
        val context: List<Pair<String, String>>
        val upto: Int
        synchronized(lock) {
            words = c.words.subList(c.base, c.words.size).toList()
            upto = if (close) c.words.size else upto0
            // The whole open sentence, as on the desktop: the words after `upto` are seen but not to be translated.
            text = c.hebrew(c.base)
            forced = c.out.subList(c.baseOut, c.out.size).joinToString(" ")
            context = contextFor(c)
        }
        var result: ClauseResult? = null
        if (text.isNotEmpty() && LiveText.hasWords(text) && !cancelled) {
            if (close && c.reason != "sentence") {
                // A pause is not a sentence end: the model must not finish the sentence for the speaker. Stops on,
                // and no more new words than the Hebrew left can need.
                val left = words.size - (c.covered - c.base)
                result = mt.generate(text, forced, context, close = false, maxNew = LiveText.newWordsCap(left), why = "close-pause")
                if (result.stop == "sentence" && LiveText.endedEarly(result.words, left)) {
                    // it ended its sentence long before the Hebrew did: the rest is the next sentence of this card
                    val first = result.words
                    val more = mt.generate(text, (listOf(forced) + first).joinToString(" ").trim(), context, close = false,
                        maxNew = LiveText.newWordsCap(left), why = "close-more")
                    result = ClauseResult(first + more.words, more.stop, more.endMark)
                }
            } else if (close) {
                result = mt.generate(text, forced, context, close = true, why = "close")
            } else {
                val relative = upto - c.base
                // nothing heard after: a cap on new words; else the stand-in for AlignAtt
                val cap = if (relative == words.size) LiveText.newWordsCap(upto - c.covered) else null
                // AlignAtt stops by the attention at the first word after `upto`; without it, a count of words
                val frontier = if (cap == null && !LiveSettings.alignAttNow) frontierWords(upto - c.covered) else null
                val until = if (cap == null && LiveSettings.alignAttNow) relative else null
                result = mt.generate(text, forced, context, maxNew = cap, why = why, frontier = frontier, upto = until)
            }
            if (close && result.words.isEmpty() && c.out.isEmpty() && context.isNotEmpty() && LiveText.speech(text)) {
                // Nothing at all for real words: the context made the model think them translated. Without it, it
                // translates them (Mor call replay 26.11).
                result = mt.generate(text, forced, emptyList(), close = true, why = "close-no-context")
                listener.trace("append_without_context", mapOf("card" to c.id, "words" to result.words.size))
            }
        }
        val added = (result?.words ?: emptyList()).toMutableList()
        var stop = result?.stop ?: "empty"
        var days: List<WeekdayGuard.Issue> = emptyList()
        var covered: List<Word> = emptyList()
        val lagList: List<Double>
        synchronized(lock) {
            // A mark the model puts first («?», «»», «.») belongs to the word before it.
            while (added.isNotEmpty() && LiveText.PUNCTUATION_WORD.matches(added[0])) {
                val mark = added.removeAt(0)
                if (c.out.isNotEmpty()) c.out[c.out.size - 1] = c.out.last() + mark
            }
            if (!close && added.isNotEmpty()) {
                val hebrewOpen = c.hebrew(c.base)
                val shownOpen = c.out.subList(c.baseOut, c.out.size).joinToString(" ")
                if (LiveSettings.numbers) NumberGuard.unheard(hebrewOpen, shownOpen, added)?.let { cut ->
                    while (added.size > cut) added.removeAt(added.size - 1)
                    stop = "number"
                }
                if (LiveSettings.weekdays) WeekdayGuard.unheard(hebrewOpen, shownOpen, added)?.let { cut ->
                    while (added.size > cut) added.removeAt(added.size - 1)
                    stop = "day"
                }
            }
            val (newText, dayIssues) = weekdays(c, upto, plain(c), added.joinToString(" "))
            days = dayIssues
            added.clear()
            added.addAll(newText.split(Regex("\\s+")).filter { it.isNotEmpty() })
            if (added.isNotEmpty() && c.out.isNotEmpty() && LiveText.opening(c.out.last()) && !LiveText.PUNCTUATION_WORD.matches(added[0])) {
                added[0] = c.out.removeAt(c.out.size - 1) + added[0]   // «« 2».» → «2».»
            }
            c.out.addAll(added)
            val t = audioNow()
            var reach = upto
            // 'end' with nothing added: the shown translation already says what was heard. 'repetition': the words up
            // to the loop are shown and the Hebrew counts as done.
            val early = stop == "sentence" && !close && LiveText.endedEarly(added, reach - c.covered)
            if (close || stop in setOf("sentence", "end", "repetition") && !early || added.isNotEmpty() && stop == "frontier") {
                if (stop == "sentence" && !close) reach = withItsNumber(c, reach, c.base + words.size)
                covered = c.words.subList(minOf(c.covered, reach), minOf(reach, c.words.size)).toList()
                c.covered = reach
                c.tried = null
                // «нажмите» with the number still to come is not the end of the sentence
                if (stop == "sentence" && c.out.isNotEmpty() && !LiveText.opening(c.out.last()) &&
                    !(MenuWords.enabled && MenuWords.numberAwaited(text))) {
                    c.endMark = result?.endMark
                }
            } else {
                c.tried = c.words.size to reach
            }
            lagList = covered.map { Math.round(maxOf(0.0, t - it.end) * 1000) / 1000.0 }
            if (added.isNotEmpty()) for (lag in lagList) {
                lags.addLast(lag)
                while (lags.size > 50) lags.removeFirst()
            }
            timings.addLast(maxOf(1, covered.size) to (System.nanoTime() - began) / 1e9)
            while (timings.size > 20) timings.removeFirst()
            if (added.isNotEmpty() || close) publish(c)
        }
        if (close) {
            synchronized(lock) {
                if (stop == "cap" && c.out.isNotEmpty() && !c.out.last().endsWith("…")) {
                    // cut at the limit: say so, and keep it out of the next card's context
                    c.out[c.out.size - 1] = c.out.last() + "…"
                }
                val balanced = LiveText.balanceQuotes(c.out)
                c.out.clear()
                c.out.addAll(balanced)
            }
            val shown = synchronized(lock) { c.out.subList(minOf(c.baseOut, c.out.size), c.out.size).joinToString(" ") }
            val (better, piece) = recheck(c, text, shown, context, "close")
            synchronized(lock) {
                if (LiveText.saysSomething(better.ifEmpty { shown }) && stop != "cap") {
                    pairs += Done(LiveText.asEnded(c.hebrew(c.base)), LiveText.asEnded(better.ifEmpty { shown }), c.source)
                }
                // a sentence split off earlier in this card went to the context with its quote open
                val from = maxOf(0, pairs.size - CONTEXT)
                for (i in from until pairs.size) pairs[i] = pairs[i].let { Done(it.he, LiveText.balanceQuotes(it.ru.split(" ")).joinToString(" "), it.source) }
                while (pairs.size > 64) pairs.removeAt(0)
                if (piece.isNotEmpty()) note(c, piece)
                close(c)
            }
        }
        listener.trace("append_chunk", mapOf("card" to c.id, "why" to why, "stop" to stop, "words" to covered.size,
            "added" to added.size, "seconds" to Math.round((System.nanoTime() - began) / 1e6) / 1000.0,
            "capped" to (stop == "cap"), "lags" to lagList, "he" to text, "ru_added" to added.joinToString(" ")))
        if (days.isNotEmpty()) listener.trace("weekday_check", mapOf("card" to c.id, "issues" to days.map { it.toString() }))
    }

    /**
     * Where the Hebrew of a sentence the model ended ends: `upto`, or up to REACH words later when the shown
     * translation already has the number said there («הקישו | 2,» - «нажмите 2.»).
     */
    private fun withItsNumber(c: Card, upto: Int, heard: Int): Int {
        fun issues(end: Int) = mismatches(c.hebrew(c.base, end), c.out.subList(c.baseOut, c.out.size).joinToString(" ")).toSet()
        val now = issues(upto)
        if (now.any { it.startsWith("extra ") }) {
            for (end in upto + 1..minOf(upto + REACH, heard)) {
                val then = issues(end)
                if (now.containsAll(then) && then.size < now.size) return end   // an issue is gone, and no new one came
            }
        }
        return upto
    }

    /** Numbers and days that differ between a sentence and its translation. */
    private fun mismatches(hebrew: String, translation: String): List<String> {
        val found = mutableListOf<String>()
        if (LiveSettings.numbers) found += NumberGuard.check(hebrew, translation, "he", "ru").map { "${it.kind} ${it.number}" }
        if (LiveSettings.weekdays) {
            val (_, days) = WeekdayGuard.fix(hebrew, translation, translation.length + 1)   // nothing replaced, all reported
            found += days.map { "${it.kind} ${it.ru.ifEmpty { it.he }}" }
            found += WeekdayGuard.relativeDays(hebrew, translation).map { "extra ${it.second}" }
        }
        return found
    }

    /**
     * (translation, changed words) of a sentence translated once more as a whole, when the shown translation has a
     * number or a day its Hebrew does not, and the new one has none and was not cut short; else ("", "").
     */
    private fun recheck(c: Card, text: String, shown: String, context: List<Pair<String, String>>, stage: String): Pair<String, String> {
        if (!LiveSettings.recheck || text.isEmpty() || shown.isEmpty() || cancelled) return "" to ""
        val issues = mismatches(text, shown)
        if (issues.isEmpty()) return "" to ""
        val began = System.nanoTime()
        val result = mt.generate(text, "", context, close = true, why = "recheck")
        var again = result.words.joinToString(" ")
        if (LiveSettings.weekdays) again = WeekdayGuard.fix(text, again).first
        val left = if (again.isNotEmpty()) mismatches(text, again) else listOf("empty")
        val whyNot = when {
            result.stop != "end" || again.split(" ").size < .6 * shown.split(" ").size -> "cut"
            left.isNotEmpty() -> "mismatch"
            else -> ""
        }
        val piece = if (whyNot.isNotEmpty()) "" else LiveText.changedPiece(shown, again, "ru")
        listener.trace("close_recheck", mapOf("card" to c.id, "stage" to stage, "issues" to issues, "better" to piece.isNotEmpty(),
            "rejected" to (whyNot.ifEmpty { if (piece.isEmpty()) "same" else null }), "seconds" to (System.nanoTime() - began) / 1e9))
        return if (piece.isNotEmpty()) again to piece else "" to ""
    }

    /** The changed words, after the shown translation; the next sentence starts after them. */
    private fun note(c: Card, piece: String) {
        val start = c.out.size
        c.out.addAll("(Уточнение: $piece)".split(" "))
        c.notes += intArrayOf(start, c.out.size)
        c.baseOut = c.out.size
    }

    /** The shown translation without the notes. */
    private fun plain(c: Card) = c.out.filterIndexed { i, _ -> c.notes.none { i >= it[0] && i < it[1] } }.joinToString(" ")

    /** The call's new words with a weekday the Hebrew does not name replaced; only the new words can change. */
    private fun weekdays(c: Card, upto: Int, shown: String, out: String): Pair<String, List<WeekdayGuard.Issue>> {
        if (out.isEmpty() || !LiveSettings.weekdays) return out to emptyList()
        val source = c.words.subList(0, minOf(upto, c.words.size)).joinToString(" ") { it.text }
        val frozen = if (shown.isNotEmpty()) shown.length + 1 else 0
        val (fixed, issues) = WeekdayGuard.fix(source, if (shown.isNotEmpty()) "$shown $out" else out, frozen)
        val new = if (shown.isNotEmpty()) fixed.substring(minOf(frozen, fixed.length)) else fixed
        val newHebrew = c.words.subList(minOf(c.covered, upto, c.words.size), minOf(upto, c.words.size)).joinToString(" ") { it.text }
        return new to issues.filter { it.kind == "fixed" || it.kind == "extra" && new.contains(it.ru) || it.kind == "missing" && newHebrew.contains(it.he) }
    }

    // ---- the end of a session ----------------------------------------------------------

    /** Close every open card: the words heard so far get their last call. Waits for the translator. */
    fun finish(reason: String, timeoutMs: Long = 60_000) {
        synchronized(lock) {
            current?.let { if (it.text.isNotEmpty()) show(listOf(it)) }
            current = null
            card?.let { if (!it.closing) { it.closing = true; it.reason = it.reason ?: reason } }
            schedule()
        }
        drain(timeoutMs)
    }

    private fun closeAll(reason: String) {
        current?.let { if (it.text.isNotEmpty()) show(listOf(it)) }
        current = null
        for (c in cards) if (!c.closing) { c.closing = true; c.reason = c.reason ?: reason }
        card = null
        schedule()
    }

    /** Waits until no card is open or the time is up; a card whose call never came is closed as shown. */
    fun drain(timeoutMs: Long) {
        val until = System.currentTimeMillis() + timeoutMs
        synchronized(lock) {
            while ((busy || cards.any { !it.closed }) && System.currentTimeMillis() < until) {
                schedule()
                (lock as Object).wait(100)
            }
            for (c in cards.toList()) {
                c.closing = true
                c.reason = c.reason ?: "timeout"
                close(c)
            }
            card = null
        }
    }

    fun shutdown() {
        cancelled = true
        jobs.add(Job(null, 0, "", stopWorker = true))
    }

    companion object {
        const val DEADLINE = 4.5   // desktop HEBREW_LIVE_APPEND_DEADLINE
        const val PAUSE_JOIN = .5  // a word within this many seconds of the card's last word goes on in the same card
        const val HOLD_LAG = 2.5   // how long after that a held card waits for such a word
        const val CONTEXT = 2      // most previous sentences the panel gives the translator (desktop: 4)
        const val FRONTIER_RATIO = 1.4
        const val SAFETY = .3      // seconds kept in reserve before the deadline
        const val QUIET = 1.0      // seconds without a newer word after which the last word may be translated
        const val REACH = 3        // words after a call's Hebrew whose number its translation may already have
        const val GLUE = 1.0       // seconds after a word in which a token without a space still belongs to it
    }
}
