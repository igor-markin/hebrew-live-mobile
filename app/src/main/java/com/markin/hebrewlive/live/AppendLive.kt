package com.markin.hebrewlive.live

import java.util.concurrent.LinkedBlockingQueue

/** One Hebrew word as the recognizer wrote it: `end` and `shown` are seconds on the audio clock. */
class Word(var text: String, var end: Double) {
    var shown = 0.0
}

/** One card on screen: Hebrew words and their translation, both only ever added to. */
class Card(val id: Int, val start: Double, val source: String) {
    /** The language its words were heard in: "he", or "en" when the other side speaks English (0.25.0). */
    var src = "he"
    val words = mutableListOf<Word>()
    /** Translation words shown. */
    val out = mutableListOf<String>()
    /** Hebrew words the shown translation covers. */
    var covered = 0
    /** Where the open sentence starts in words / out. */
    var base = 0
    var baseOut = 0
    /**
     * The final pass: the whole card translated once more, by the bigger model, when the translator is free; it
     * replaces the draft on screen once (Igor 28.11, instead of «(Уточнение: …)»). null while there is none.
     */
    var refined: String? = null
    /** null: no final pass yet; "replaced", "same", "kept" (the draft was better), "skipped". */
    var finalState: String? = null
    /**
     * Its last call translated the whole sentence to its end ([LiveSettings.draftWhole], a sentence end): the final
     * pass would make the same call on the same Hebrew, so the draft is final at once (0.29.2, call of 08.12 16:05: the
     * final pass came 2.04 s after speech, median, against 1.7 s on 0.28.0, and was «same» 13 times of 13). Only when
     * the final pass uses the same model as the draft ([ClauseMt.finalDiffers]); no model is bigger since 0.32.2, so the shortcut always applies.
     */
    var wholeClose = false
    /** Times a final pass of this card gave way to a draft. */
    var finalTries = 0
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
    /** When it began to close, on the audio clock: a close call may wait a moment for the language check. */
    var closingAt: Double? = null

    /** "he", or "ru" / "en": the card is Russian or English speech ([Foreign]), its Hebrew is the recognizer's guess. */
    var lang = "he"
    /** The owner said what language it is: no automatic change any more. */
    var langSet = false
    /** One English or Russian phrase heard in the card's time and its Russian: null while it is being translated. */
    class SpeechLine(var speech: Speech, var ru: String?)
    /** The English and Russian phrases in the card's time, in order: all of the card, or a part of a Hebrew card. */
    val speech = mutableListOf<SpeechLine>()

    /** The Hebrew words from `start` to `end` as the translator and the checks get them. */
    fun hebrew(start: Int = 0, end: Int? = null): String {
        val stop = minOf(end ?: words.size, words.size)
        val heard = words.subList(minOf(start, stop), stop).joinToString(" ") { it.text }
        val text = LiveText.heardFix(if (start == 0) LiveText.greetingComma(heard) else heard)
        if (text.isEmpty() || !MenuWords.enabled) return text
        val fixed = MenuWords.fix(text)
        val whole = end == null || end >= words.size
        return if (button && whole && !LiveText.SENTENCE.containsMatchIn(fixed)) fixed.trimEnd(',', ';', ':') + "." else fixed
    }

    fun hebrewText() = words.joinToString(" ") { it.text }
    /** The Russian the screen shows: without drafts ([LiveSettings.drafts]) a Hebrew card has none until its final translation. */
    fun screenRussian(drafts: Boolean = LiveSettings.drafts) =
        if (lang == "he" && !drafts && !(closed && finalState != null)) "" else russianText()
    /** Seconds of speech in it so far. */
    fun speechSeconds() = (words.lastOrNull()?.end ?: start) - (start - FIRST_WORD)
    fun russianText() = if (lang != "he") speech.joinToString(" ") { it.ru ?: "…" } else refined ?: out.joinToString(" ")
    /** The English and Russian as heard. */
    fun foreignText() = speech.joinToString(" ") { it.speech.text }
    /** Seconds of audio the card spans: from a little before its first word to its last word. */
    fun span(): Pair<Double, Double> = (start - FIRST_WORD) to maxOf(start, words.lastOrNull()?.end ?: start, speech.maxOfOrNull { it.speech.end } ?: start)
    /** The draft as the live calls wrote it. */
    fun draftText() = out.joinToString(" ")
    /** Nothing about this card will change any more. */
    val settled: Boolean get() = closed && finalState != null && speech.none { it.ru == null }

    companion object {
        /** A card starts where its first word ends: the word itself began about this long before. */
        const val FIRST_WORD = .8
    }
}

/**
 * Append-only live screen: shown Hebrew and shown translation are never changed. Port of the desktop's
 * append_live.py (AppendProcessor) for the phone.
 *
 * Hebrew comes word by word from the streaming zipformer. The open sentence is translated by the small model (the
 * draft) continuing the translation already shown ([ClauseMt]), so a shown translation is never redone. A call is
 * made when a clause ends (comma, ;, :) and a word after it is heard, up to that clause; or, without a clause
 * end, when the first untranslated word would otherwise miss [deadline] seconds, up to all but the last word.
 * A sentence end or a pause closes the card with a call that translates the rest. A live call also stops
 * before a number or a day the Hebrew has not said. A closed card is translated once more as a whole when the
 * translator has nothing else to do (the final pass, by the big model when it is loaded); that translation
 * replaces the draft once, unless it has a number or a day the Hebrew does not, is cut short or still has
 * Hebrew letters. A draft call always goes first: a final pass that is running gives way to it and is tried again later.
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
        /** The word the recognizer is still writing (shown pale until it is finished), or null. */
        fun onPartial(text: String?) {}
    }

    private val lock = Object()
    private val jobs = LinkedBlockingQueue<Job>()

    /**
     * The language check ([ForeignWatch]): where on the audio clock its undecided audio begins (null: no check
     * runs), and how Hebrew a text looks (share of real words). A card whose Hebrew does not look like Hebrew
     * waits up to [HOLD_MAX] s for it before the translator gets it.
     */
    @Volatile var undecidedFrom: () -> Double? = { null }
    @Volatile var hebrewScore: (String) -> Double = { 1.0 }
    /** The language the recognizer hears now (0.25.0): a new card takes it. */
    @Volatile var srcLang = "he"
    private class Job(val card: Card?, val upto: Int, val why: String, val stopWorker: Boolean = false)

    /** (words, seconds) of recent translation calls. */
    private val timings = ArrayDeque<Pair<Int, Double>>()
    @Volatile private var busy = false
    private val cards = mutableListOf<Card>()
    /** The last cards, closed ones too: the language check finds a phrase's card by its time. */
    private val recent = ArrayDeque<Card>()
    /** Finished sentences (Hebrew, translation, input): context for the next calls on the same input. */
    private class Done(val he: String, val ru: String, val source: String, val card: Int)
    private val pairs = mutableListOf<Done>()
    private fun contextFor(c: Card) = pairs.filter { it.source == c.source }.takeLast(LiveSettings.context).map { it.he to it.ru }
    /** Context of a card's final pass: the sentences before it, not its own. */
    private fun contextBefore(c: Card) = pairs.filter { it.source == c.source && it.card < c.id }.takeLast(LiveSettings.context).map { it.he to it.ru }
    /** Closed cards waiting for their final pass, oldest first. */
    private val finals = ArrayDeque<Card>()
    /** The call running now is a final pass; `preempt`: a draft is due, so it stops. */
    @Volatile private var finalRunning = false
    @Volatile private var preempt = false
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
    private var partial: String? = null

    /** Lag of every word's translation (seconds from the end of the word in the audio), for the screen. */
    private val lags = ArrayDeque<Double>()
    fun lagSnapshot(): List<Double> = synchronized(lock) { lags.toList() }

    private val worker = Thread({ translateLoop() }, "append-mt").apply {
        isDaemon = true
        start()
    }

    init {
        mt.cancelled = { cancelled || finalRunning && preempt }
    }

    fun audioNow(): Double = clock?.let { now() - it } ?: 0.0

    /** The audio clock: `audioSeconds` of audio have been heard by now. */
    fun setClock(audioSeconds: Double) {
        clock = now() - audioSeconds
    }

    /** Another translator took over: the sentences the old one translated are not given to it as context. */
    fun forgetContext() {
        synchronized(lock) {
            val n = pairs.size
            pairs.clear()
            listener.trace("context_forgotten", mapOf("pairs" to n))
        }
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
            // 27.11 Igor: the unfinished word at once, pale; it waited for the next word or a pause before
            val p = current?.text?.takeIf { it.isNotBlank() }
            if (p != partial) {
                partial = p
                listener.onPartial(p)
            }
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
     * A menu item still waiting for its button: «למעבר למכבי אסתטיקה, רשת …, הקישו 6» is not cut at its commas (replay of
     * the call 08.12 15:28 on 0.30.0: «Переезд в Maccabi Aesthetics,» and the button in a card of its own).
     */
    private fun menuItem(c: Card): Boolean {
        val first = c.words.firstOrNull()?.text ?: return false
        return first.length >= 3 && first.startsWith("ל") && c.words.none { PRESS_HE.containsMatchIn(it.text) }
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
                val c = Card(counter, word.end, source).also { it.src = srcLang }
                card = c
                cards += c
                remember(c)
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
            } else if (c.lang == "he") {
                // a long phrase is cut at a comma after SPLIT_AT s of speech, and at SPLIT_MAX s anyway; with drafts too
                // since 0.31.7 (10.12 13:06: with drafts on, a card grew for 14 s and closed 4 s after the words)
                val s = c.speechSeconds()
                if (s >= LiveSettings.SPLIT_MAX || s >= LiveSettings.SPLIT_AT && LiveText.CLAUSE.containsMatchIn(word.text) && !menuItem(c)) {
                    c.closing = true
                    c.reason = if (s >= LiveSettings.SPLIT_MAX) "length" else "clause"
                }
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
            // after SPLIT_AT s of speech a pause ends the card at once (with drafts too since 0.31.7)
            val long = c.speechSeconds() >= LiveSettings.SPLIT_AT
            if (pause && reason == "silence" && join > 0 && c.words.isNotEmpty() && !long) {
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
        // no drafts on screen: the card is translated once, when it closes (and then by the final pass)
        if (!LiveSettings.drafts) return null
        if (c.held) return if (audioNow() - uncovered[0].shown < HOLD_MAX && waiting(c, words.size)) null else words.size to "pause"
        val clause = (0 until uncovered.size - 1).lastOrNull { LiveText.CLAUSE.containsMatchIn(uncovered[it].text) }
        val t = audioNow()
        val wait = t - uncovered[0].shown < HOLD_MAX
        if (clause != null) return if (wait && waiting(c, c.covered + clause + 1)) null else c.covered + clause + 1 to "clause"
        if (t + estimate(uncovered.size) + SAFETY >= uncovered[0].end + LiveSettings.deadline) {
            // all but the last word; the last one too once it is the only one left and no newer word came for QUIET s
            val alone = uncovered.size == 1 && t - uncovered[0].shown >= QUIET
            val upto = words.size - (if (alone) 0 else 1)
            return if (wait && waiting(c, upto)) null else upto to "deadline"
        }
        return null
    }

    /** Hand the translator its next call while it is idle: the oldest card that is over gets its last call, else the open card one if due. */
    private fun schedule() {
        if (cancelled) return
        if (busy) {
            if (finalRunning && !preempt && nextDraft() != null) preempt = true   // the draft goes first
            return
        }
        val job = nextDraft() ?: finals.removeFirstOrNull()?.let { Job(it, -1, "final") } ?: return
        busy = true
        finalRunning = job.why == "final"
        preempt = false
        jobs.add(job)
    }

    /** The draft call a card needs now: the oldest card that is over gets its last call, else the open card one if due. */
    private fun nextDraft(): Job? {
        // English phrases first: they are what the card says
        for (c in recent) if (c.speech.any { it.ru == null && it.speech.lang == "en" }) return Job(c, -1, "english")
        val t = audioNow()
        for (c in cards.toList()) {
            if (c.closed) continue
            if (c.lang != "he") {
                if (c.closing) close(c)   // Russian or English: nothing to translate from the Hebrew
                continue
            }
            if (c.closing) {
                val since = c.closingAt ?: t.also { c.closingAt = it }
                if (waiting(c, c.words.size) && t - since < HOLD_MAX) return null
                return Job(c, -1, "close")
            }
            val (upto, why) = due(c) ?: return null
            if (upto <= c.covered || c.tried == (c.words.size to upto)) return null
            return Job(c, upto, why)
        }
        return null
    }

    /**
     * The card's words up to `upto` do not look like Hebrew and the language check has not decided the audio of
     * the last of them yet: their translation waits (or nothing waits, when no check runs or the owner chose).
     */
    private fun waiting(c: Card, upto: Int): Boolean {
        // an English card (0.25.0): the check does not run in an English call
        if (c.langSet || c.lang != "he" || c.src != "he" || upto <= c.covered) return false
        // a menu item («… הקישו 7») is the answering machine's Hebrew: it never waits (0.24.7)
        if (c.button) return false
        val from = undecidedFrom() ?: return false
        val words = c.words.subList(c.covered, minOf(upto, c.words.size))
        if (words.isEmpty() || words.last().end < from - .3) return false
        // The whole card is judged, not its untranslated tail of 2–3 words, and below [Foreign.WAIT_BELOW] (0.24.7):
        // in the call 06.12 18:25 every Hebrew window scored 0.73–0.78 against 0.8, so most cards waited up to
        // [HOLD_MAX] for the check; the Russian ones scored 0.20–0.33.
        return hebrewScore(c.words.subList(0, minOf(upto, c.words.size)).joinToString(" ") { it.text }) < Foreign.WAIT_BELOW
    }

    private fun remember(c: Card) {
        recent.addLast(c)
        while (recent.size > RECENT) recent.removeFirst()
    }

    // ---- English and Russian ([Foreign], [ForeignWatch]) ------------------------------------

    /** The Hebrew the recognizer wrote for audio from `start` to `end` s. */
    fun hebrewBetween(start: Double, end: Double): String = synchronized(lock) {
        recent.flatMap { it.words }.filter { it.end >= start && it.end <= end + .3 }.joinToString(" ") { it.text } +
            (current?.takeIf { it.end >= start && it.end <= end + .3 }?.let { " " + it.text } ?: "")
    }.trim()

    /** The card around `time` s of this input, or null. */
    private fun cardAt(start: Double, end: Double): Card? = recent.lastOrNull { c ->
        c.source == source && (c.words.any { it.end >= start - .2 && it.end <= end + .6 } ||
            c.speech.any { minOf(it.speech.end, end) - maxOf(it.speech.start, start) > 0 })
    }

    /** Where a card's audio is (seconds on the audio clock), for the owner's choice of its language. */
    fun spanOf(id: Int): Pair<Double, Double>? = synchronized(lock) {
        val c = recent.firstOrNull { it.id == id } ?: return null
        val before = recent.lastOrNull { it.id < id && it.source == c.source }?.span()?.second
        val (a, b) = c.span()
        maxOf(a, before ?: a) to b + .3
    }

    /** English and Russian phrases the check found: each goes on the card it was heard in, or a card of its own. */
    fun foreign(found: List<Speech>) = synchronized(lock) {
        if (cancelled) return@synchronized
        for (s in found) {
            val c = cardAt(s.start, s.end) ?: Card(++counter, s.start, source).also {
                // heard where the Hebrew recognizer wrote nothing: a card of its own, over at once
                it.lang = s.lang
                it.closing = true
                it.closed = true
                it.reason = "foreign"
                it.finalState = "foreign"
                remember(it)
            }
            if (c.langSet) continue
            val same = c.speech.indexOfFirst { overlap(it.speech, s) > .5 }
            val line = Card.SpeechLine(s, if (s.lang == "ru") s.text else null)
            if (same >= 0) {
                if (c.speech[same].speech.text == s.text) continue
                c.speech[same] = line
            } else c.speech += line
            c.speech.sortBy { it.speech.start }
            decide(c)
            publish(c)
            listener.trace("foreign_card", mapOf("card" to c.id, "lang" to s.lang, "card_lang" to c.lang, "text" to s.text,
                "log_prob" to s.logProb, "known" to s.known, "start" to s.start, "end" to s.end))
        }
        schedule()
    }

    private fun overlap(a: Speech, b: Speech): Double {
        val both = minOf(a.end, b.end) - maxOf(a.start, b.start)
        return if (both <= 0) 0.0 else both / minOf(a.seconds, b.seconds).coerceAtLeast(.1)
    }

    /** The card is Russian or English when such phrases cover most of its time; then its Hebrew is not translated. */
    private fun decide(c: Card) {
        if (c.lang != "he" || c.speech.isEmpty()) return
        val (a, b) = c.span()
        val share = c.speech.sumOf { it.speech.seconds } / maxOf(1.0, b - a)
        if (share < Foreign.CARD_SHARE && hebrewScore(c.hebrewText()) >= .5) return
        c.lang = c.speech.groupBy { it.speech.lang }.maxBy { (_, lines) -> lines.sumOf { it.speech.seconds } }.key
        becameForeign(c)
    }

    private fun becameForeign(c: Card) {
        finals.remove(c)
        pairs.removeAll { it.card == c.id }
        if (c.closed) c.finalState = "foreign"
    }

    /** The owner's choice of a card's language. `heard`: what the English/Russian recognizer heard there, for ru/en. */
    fun setLanguage(id: Int, lang: String, heard: Speech?) = synchronized(lock) {
        val c = recent.firstOrNull { it.id == id } ?: return@synchronized
        c.langSet = true
        if (lang == "he") {
            c.lang = "he"
            c.speech.clear()
            if (c.closed && c.words.isNotEmpty() && LiveText.hasWords(c.hebrewText())) {
                // its Hebrew was never translated, or only in part: the final pass translates all of it
                c.finalState = null
                c.finalTries = 0
                if (c !in finals) finals.addFirst(c)
            }
        } else {
            c.lang = lang
            c.speech.clear()
            if (heard != null) c.speech += Card.SpeechLine(heard.copy(lang = lang), if (lang == "ru") heard.text else null)
            becameForeign(c)
        }
        publish(c)
        listener.trace("language_set", mapOf("card" to c.id, "lang" to lang, "text" to heard?.text))
        schedule()
    }

    private fun translateEnglish(c: Card) {
        val line = synchronized(lock) { c.speech.firstOrNull { it.ru == null && it.speech.lang == "en" } } ?: return
        val r = mt.translateEnglish(line.speech.text)
        synchronized(lock) {
            if (r.stop == "cancel") return   // a draft went first: again later
            var ru = r.words.joinToString(" ")
            if (r.stop == "cap" && ru.isNotEmpty()) ru += "…"
            line.ru = ru.ifEmpty { line.speech.text }   // no translation: the English as it is
            publish(c)
        }
        listener.trace("english", mapOf("card" to c.id, "en" to line.speech.text, "ru" to line.ru, "stop" to r.stop))
    }

    private fun publish(c: Card) = listener.onCard(c)

    private fun close(c: Card) {
        if (c.closed) return
        c.closed = true
        cards.remove(c)
        if (c.lang != "he") c.finalState = "foreign"
        else if (c.wholeClose && LiveText.speech(c.hebrewText())) {
            c.finalState = "same"
            listener.trace("final_pass", mapOf("card" to c.id, "state" to "same", "why" to "whole_close", "seconds" to 0.0))
        }
        else if (LiveSettings.finalPass && !cancelled && LiveText.speech(c.hebrewText()) && LiveText.hasWords(c.hebrewText())) finals.addLast(c)
        else c.finalState = "skipped"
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
                when (job.why) {
                    "final" -> refine(c)
                    "english" -> translateEnglish(c)
                    else -> translate(c, job.upto, job.why)
                }
            } catch (e: Throwable) {   // a failed call must not stop the screen
                listener.trace("append_failed", mapOf("error" to e.javaClass.simpleName, "detail" to e.message?.take(200),
                    "where" to e.stackTrace.firstOrNull()?.let { "${it.fileName}:${it.lineNumber}" }))
                synchronized(lock) {
                    when {
                        job.why == "final" -> { if (c.finalState == null) c.finalState = "skipped"; publish(c) }
                        job.why == "english" -> { c.speech.filter { it.ru == null }.forEach { it.ru = it.speech.text }; publish(c) }
                        job.why == "close" && !c.closed -> close(c)
                        else -> c.tried = c.words.size to job.upto
                    }
                }
            } finally {
                synchronized(lock) {
                    finalRunning = false
                    preempt = false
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
        pairs += Done(hebrew, shown, c.source, c.id)
        c.base = c.covered
        c.baseOut = c.out.size
        c.endMark = null
        return Triple(hebrew, shown, before)
    }

    private fun translate(c: Card, upto0: Int, why: String) {
        val began = System.nanoTime()
        val close = why == "close"
        synchronized(lock) {
            if (c.endMark != null && c.out.isNotEmpty() && c.covered > c.base) split(c)
            c.endMark = null
        }
        val words: List<Word>
        val text: String
        val shownForced: String
        val context: List<Pair<String, String>>
        val upto: Int
        synchronized(lock) {
            words = c.words.subList(c.base, c.words.size).toList()
            upto = if (close) c.words.size else upto0
            // The whole open sentence, as on the desktop: the words after `upto` are seen but not to be translated.
            text = c.hebrew(c.base)
            shownForced = c.out.subList(c.baseOut, c.out.size).joinToString(" ")
            context = contextFor(c)
        }
        // The whole open sentence each call (0.29.0, [LiveSettings.draftWhole]): nothing is forced, and the new
        // translation takes the place of the open sentence's draft below.
        val whole = LiveSettings.draftWhole
        val forced = if (whole) "" else shownForced
        var result: ClauseResult? = null
        if (text.isNotEmpty() && LiveText.hasWords(text) && !cancelled) {
            if (close && c.reason != "sentence") {
                // A pause is not a sentence end: the model must not finish the sentence for the speaker. Stops on,
                // and no more new words than the Hebrew left can need.
                val left = words.size - (c.covered - c.base)
                result = mt.generate(text, forced, context, close = false,
                    maxNew = if (whole) null else LiveText.newWordsCap(left), from = c.src, why = "close-pause")
                if (result.stop == "sentence" && LiveText.endedEarly(result.words, left)) {
                    // it ended its sentence long before the Hebrew did: the rest is the next sentence of this card
                    val first = result.words
                    val more = mt.generate(text, (listOf(forced) + first).joinToString(" ").trim(), context, close = false,
                        maxNew = LiveText.newWordsCap(left), from = c.src, why = "close-more")
                    result = ClauseResult(first + more.words, more.stop, more.endMark)
                }
            } else if (close) {
                result = mt.generate(text, forced, context, close = true, from = c.src, why = "close")
            } else {
                // the translator covers exactly the words up to `upto` (0.20.0, Bergamot: no attention, no word count)
                result = mt.generate(text, forced, context, from = c.src, why = why, upto = upto - c.base)
            }
            if (close && result.words.isEmpty() && c.out.isEmpty() && context.isNotEmpty() && LiveText.speech(text)) {
                // Nothing at all for real words: the context made the model think them translated. Without it, it
                // translates them (Mor call replay 26.11).
                result = mt.generate(text, forced, emptyList(), close = true, from = c.src, why = "close-no-context")
                listener.trace("append_without_context", mapOf("card" to c.id, "words" to result.words.size))
            }
        }
        val added = (result?.words ?: emptyList()).toMutableList()
        var stop = result?.stop ?: "empty"
        var days: List<WeekdayGuard.Issue> = emptyList()
        var covered: List<Word> = emptyList()
        val lagList: List<Double>
        var replaced: String? = null
        synchronized(lock) {
            // the whole sentence again: its draft so far goes, the new translation comes in its place (kept when the
            // new one is empty, or the guards below cut all of it)
            val before = if (whole && added.isNotEmpty() && c.out.size > c.baseOut) c.out.subList(c.baseOut, c.out.size).toList() else null
            if (before != null) {
                while (c.out.size > c.baseOut) c.out.removeAt(c.out.size - 1)
                replaced = before.joinToString(" ")
            }
            // A mark the model puts first («?», «»», «.») belongs to the word before it.
            while (added.isNotEmpty() && LiveText.PUNCTUATION_WORD.matches(added[0])) {
                val mark = added.removeAt(0)
                if (c.out.size > (if (whole) c.baseOut else 0)) c.out[c.out.size - 1] = c.out.last() + mark
            }
            // the number and weekday guards compare with the Hebrew: an English card has none (0.25.0)
            if (!close && added.isNotEmpty() && c.src == "he") {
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
            val (newText, dayIssues) = weekdays(c, upto, c.draftText(), added.joinToString(" "))
            days = dayIssues
            added.clear()
            added.addAll(newText.split(Regex("\\s+")).filter { it.isNotEmpty() })
            if (added.isNotEmpty() && c.out.size > (if (whole) c.baseOut else 0) && LiveText.opening(c.out.last()) && !LiveText.PUNCTUATION_WORD.matches(added[0])) {
                added[0] = c.out.removeAt(c.out.size - 1) + added[0]   // «« 2».» → «2».»
            }
            if (before != null && added.isEmpty()) { c.out.addAll(before); replaced = null }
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
            if (added.isNotEmpty() || close || replaced != null) publish(c)
        }
        if (close) {
            synchronized(lock) {
                // the whole sentence to its end in one call, nothing cut: as the final pass would translate it
                // Without drafts (0.30.1, Igor 08.12 «да»): a card cut at a comma or a pause is translated whole by
                // this one call too; its final pass was «same» 3 of 3 in the call of 08.12 16:39 and cost 0.2–0.4 s.
                val ended = result?.stop in setOf("end", "sentence") && stop in setOf("end", "sentence") &&
                    !LiveText.endedEarly(result!!.words, words.size)
                c.wholeClose = !mt.finalDiffers && whole && c.base == 0 && c.src == "he" && c.out.isNotEmpty() && words.size == c.words.size &&
                    (c.reason == "sentence" && result?.stop == "end" && stop == "end" ||
                        !LiveSettings.drafts && c.reason != "sentence" && ended)
                if (stop == "cap" && c.out.isNotEmpty() && !c.out.last().endsWith("…")) {
                    // cut at the limit: say so, and keep it out of the next card's context
                    c.out[c.out.size - 1] = c.out.last() + "…"
                }
                val balanced = LiveText.balanceQuotes(c.out)
                c.out.clear()
                c.out.addAll(balanced)
            }
            synchronized(lock) {
                val shown = c.out.subList(minOf(c.baseOut, c.out.size), c.out.size).joinToString(" ")
                if (LiveText.saysSomething(shown) && stop != "cap") {
                    pairs += Done(LiveText.asEnded(c.hebrew(c.base)), LiveText.asEnded(shown), c.source, c.id)
                }
                // a sentence split off earlier in this card went to the context with its quote open
                val from = maxOf(0, pairs.size - CONTEXT)
                for (i in from until pairs.size) pairs[i] = pairs[i].let { Done(it.he, LiveText.balanceQuotes(it.ru.split(" ")).joinToString(" "), it.source, it.card) }
                while (pairs.size > 64) pairs.removeAt(0)
                close(c)
            }
        }
        listener.trace("append_chunk", mapOf("card" to c.id, "why" to why, "stop" to stop, "words" to covered.size,
            "added" to added.size, "seconds" to Math.round((System.nanoTime() - began) / 1e6) / 1000.0,
            "capped" to (stop == "cap"), "lags" to lagList, "he" to text, "ru_added" to added.joinToString(" "),
            "whole" to whole, "ru_was" to replaced))
        if (days.isNotEmpty()) listener.trace("weekday_check", mapOf("card" to c.id, "issues" to days.map { it.toString() }))
    }

    /**
     * Where the Hebrew of a sentence the model ended ends: `upto`, or up to REACH words later when the shown
     * translation already has the number said there («הקישו | 2,» - «нажмите 2.»).
     */
    private fun withItsNumber(c: Card, upto: Int, heard: Int): Int {
        fun issues(end: Int) = mismatches(c.hebrew(c.base, end), c.out.subList(c.baseOut, c.out.size).joinToString(" "), c.src).toSet()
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
    private fun mismatches(hebrew: String, translation: String, src: String = "he"): List<String> {
        val found = mutableListOf<String>()
        if (src != "he") return found
        if (LiveSettings.numbers) found += NumberGuard.check(hebrew, translation, "he", "ru").map { "${it.kind} ${it.number}" }
        if (LiveSettings.weekdays) {
            val (_, days) = WeekdayGuard.fix(hebrew, translation, translation.length + 1)   // nothing replaced, all reported
            found += days.map { "${it.kind} ${it.ru.ifEmpty { it.he }}" }
            found += WeekdayGuard.relativeDays(hebrew, translation).map { "extra ${it.second}" }
        }
        return found
    }

    /**
     * The final pass of a closed card: its whole Hebrew translated at once, with the sentences before it as context.
     * The new translation replaces the draft when it is whole (the model finished it), not much shorter, has no
     * Hebrew letters and no number or day that the draft did not already get wrong. A pause card's Hebrew may stop
     * mid-sentence: the model may not finish it, as in the draft's last call.
     */
    private fun refine(c: Card) {
        if (c.lang != "he") return
        val began = System.nanoTime()
        val text: String
        val shown: String
        val context: List<Pair<String, String>>
        val pause: Boolean
        synchronized(lock) {
            text = c.hebrew()
            shown = c.draftText()
            context = contextBefore(c)
            pause = c.reason != "sentence" && !LiveText.SENTENCE.containsMatchIn(text)
        }
        fun run(context: List<Pair<String, String>>): ClauseResult {
            if (!pause) return mt.generate(text, "", context, close = true, from = c.src, why = "final", final = true)
            val n = text.split(Regex("\\s+")).count { it.isNotEmpty() }
            val r = mt.generate(text, "", context, close = false, maxNew = LiveText.newWordsCap(n), from = c.src, why = "final-pause", final = true)
            // a pause card: the model's own sentence end is fine unless it came long before the Hebrew's end
            return if (r.stop == "sentence" && !LiveText.endedEarly(r.words, n)) ClauseResult(r.words, "end", r.endMark, r.tokens) else r
        }
        var result = run(context)
        if (result.stop == "meta" && context.isNotEmpty() && !cancelled && !preempt) {
            result = run(emptyList())   // Hebrew letters or words about the task: once more without the context
        }
        if (result.stop == "cancel") {
            synchronized(lock) {
                if (!cancelled && ++c.finalTries < FINAL_TRIES) finals.addFirst(c)
                else { c.finalState = "skipped"; publish(c) }
            }
            listener.trace("final_pass", mapOf("card" to c.id, "state" to "gave_way", "tries" to c.finalTries,
                "seconds" to Math.round((System.nanoTime() - began) / 1e6) / 1000.0))
            return
        }
        var again = result.words.joinToString(" ")
        if (LiveSettings.weekdays && c.src == "he" && again.isNotEmpty()) again = WeekdayGuard.fix(text, again).first
        if (again.isNotEmpty()) again = LiveText.balanceQuotes(again.split(" ")).joinToString(" ")
        if (pause && result.endMark != null && again.isNotEmpty() && !LiveText.SENTENCE.containsMatchIn(again)) again += result.endMark
        val before = if (shown.isNotEmpty()) mismatches(text, shown, c.src) else emptyList()
        val after = if (again.isNotEmpty()) mismatches(text, again, c.src) else emptyList()
        val whyNot = when {
            again.isEmpty() || !LiveText.saysSomething(again) -> "empty"
            result.stop != "end" -> "cut:${result.stop}"
            LiveText.hasHebrew(again) -> "hebrew"
            shown.isNotEmpty() && again.split(" ").size < .6 * shown.split(" ").size -> "short"
            !before.containsAll(after) -> "mismatch"
            else -> ""
        }
        val same = whyNot.isEmpty() && LiveText.sameText(again, shown)
        synchronized(lock) {
            c.finalState = when {
                whyNot.isNotEmpty() -> "kept"
                same -> "same"
                else -> "replaced"
            }
            if (c.finalState == "replaced") {
                c.refined = again
                // the next cards' context: this card's sentences as the final pass translated them
                val at = pairs.indexOfFirst { it.card == c.id }
                if (at >= 0) {
                    pairs.removeAll { it.card == c.id }
                    pairs.add(minOf(at, pairs.size), Done(LiveText.asEnded(text), LiveText.asEnded(again), c.source, c.id))
                }
            }
            publish(c)
        }
        listener.trace("final_pass", mapOf("card" to c.id, "state" to c.finalState, "rejected" to whyNot.ifEmpty { null },
            "stop" to result.stop, "issues_draft" to before, "issues_final" to after, "he" to text, "ru_draft" to shown,
            "ru_final" to again, "seconds" to Math.round((System.nanoTime() - began) / 1e6) / 1000.0))
    }

    /** The call's new words with a weekday the Hebrew does not name replaced; only the new words can change. */
    private fun weekdays(c: Card, upto: Int, shown: String, out: String): Pair<String, List<WeekdayGuard.Issue>> {
        if (out.isEmpty() || !LiveSettings.weekdays || c.src != "he") return out to emptyList()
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
            while ((busy || cards.any { !it.closed } || finals.isNotEmpty() || recent.any { c -> c.speech.any { it.ru == null } }) &&
                !cancelled && System.currentTimeMillis() < until) {
                schedule()
                (lock as Object).wait(100)
            }
            for (c in cards.toList()) {
                c.closing = true
                c.reason = c.reason ?: "timeout"
                close(c)
            }
            card = null
            for (c in finals) { c.finalState = "skipped"; publish(c) }
            for (c in recent) if (c.speech.any { it.ru == null }) { c.speech.filter { it.ru == null }.forEach { it.ru = it.speech.text }; publish(c) }
            finals.clear()
        }
    }

    fun shutdown() {
        cancelled = true
        jobs.add(Job(null, 0, "", stopWorker = true))
    }

    companion object {
        const val PAUSE_JOIN = .5  // a word within this many seconds of the card's last word goes on in the same card
        const val HOLD_LAG = 2.5   // how long after that a held card waits for such a word
        const val CONTEXT = 2      // most previous sentences the panel gives the translator (desktop: 4)
        /** «הקישו», «קישו», «הקש», «לחצו» as the recognizer writes them. */
        private val PRESS_HE = Regex("(?<!\\p{L})(?:ה?קיש|הקש|לחצ)")
        const val SAFETY = .3      // seconds kept in reserve before the deadline
        const val QUIET = 1.0      // seconds without a newer word after which the last word may be translated
        const val REACH = 3        // words after a call's Hebrew whose number its translation may already have
        const val GLUE = 1.0       // seconds after a word in which a token without a space still belongs to it
        const val FINAL_TRIES = 6  // times a card's final pass may give way to a draft before the draft stays
        const val HOLD_MAX = 4.0   // seconds a translation may wait for the language check
        const val RECENT = 40      // cards the language check can still reach
    }
}
