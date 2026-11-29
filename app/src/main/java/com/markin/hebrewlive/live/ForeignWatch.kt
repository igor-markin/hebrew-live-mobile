package com.markin.hebrewlive.live

import java.util.concurrent.LinkedBlockingQueue

/**
 * The language check of a live session: the audio cut into phrases ([Segmenter]); a phrase whose Hebrew (what
 * the Hebrew recognizer wrote for its time) does not look like Hebrew, or that got no Hebrew at all, goes to the
 * English/Russian recognizer, and what it finds ([Foreign.speech]) goes to the screen ([AppendLive.foreign]).
 *
 * `recognize`: the English/Russian recognizer now, or null while the language pack is not loaded (then nothing
 * is cut or checked). Audio comes on the audio thread ([feed]); the recognizer runs on the check's own thread.
 */
class ForeignWatch(
    private val append: AppendLive,
    private val lexicon: Lexicon,
    private val recognize: () -> ((FloatArray) -> Heard)?,
    private val trace: (String, Map<String, Any?>) -> Unit,
    /** How long a phrase waits after it ends for the Hebrew recognizer to write its last words. */
    private val settleMs: Long = 900,
    private val rate: Int = 16000,
) {
    private class Item(val piece: Segmenter.Piece, val endedAt: Long)

    private val segmenter = Segmenter(rate)
    private val queue = LinkedBlockingQueue<Item>()
    @Volatile private var working: Segmenter.Piece? = null
    @Volatile private var stopped = false
    /** The last minutes of the session's audio, for the owner's choice of a card's language. */
    private val ring = FloatArray(rate * RING_SECONDS)
    private var written = 0L
    private val ringLock = Any()

    private val worker = Thread({ loop() }, "foreign").apply {
        isDaemon = true
        start()
    }

    init {
        append.hebrewScore = { lexicon.hebrew(it) }
        append.undecidedFrom = { undecidedFrom() }
    }

    /** Where on the audio clock the audio not yet checked begins: the phrase being heard or waiting; null: no check. */
    fun undecidedFrom(): Double? {
        if (recognize() == null || stopped) return null
        val waiting = listOfNotNull(working?.start, queue.peek()?.piece?.start, segmenter.openSince)
        return waiting.minOrNull()
    }

    /** 100 ms of the session's audio, in order from its start; `checking`: the translation is not paused. */
    fun feed(block: ShortArray, n: Int, checking: Boolean) {
        val samples = FloatArray(n) { block[it] / 32768f }
        synchronized(ringLock) {
            for (v in samples) {
                ring[(written % ring.size).toInt()] = v
                written++
            }
        }
        if (recognize() == null) return
        val pieces = segmenter.feed(samples)
        if (checking) for (p in pieces) queue.add(Item(p, System.currentTimeMillis()))
    }

    /** The session's audio from `start` to `end` s, as far as the last minutes still have it. */
    fun audio(start: Double, end: Double): Pair<Double, FloatArray> = synchronized(ringLock) {
        val first = maxOf((start * rate).toLong(), written - ring.size, 0L)
        val last = minOf((end * rate).toLong(), written)
        if (last <= first) return first.toDouble() / rate to FloatArray(0)
        first.toDouble() / rate to FloatArray((last - first).toInt()) { ring[((first + it) % ring.size).toInt()] }
    }

    /** The owner says card `id` is in `lang`: what the English/Russian recognizer hears there (or the Hebrew back). */
    fun setLanguage(id: Int, lang: String) {
        if (lang == "he") {
            append.setLanguage(id, "he", null)
            return
        }
        val asr = recognize()
        val span = append.spanOf(id)
        if (asr == null || span == null) {
            trace("language_set_failed", mapOf("card" to id, "lang" to lang, "pack" to (asr != null), "span" to (span != null)))
            return
        }
        Thread({
            val (offset, samples) = audio(span.first, span.second)
            val began = System.nanoTime()
            val heard = runCatching { asr(samples) }.getOrElse { Heard.EMPTY }
            trace("language_heard", mapOf("card" to id, "lang" to lang, "text" to heard.text, "seconds" to samples.size.toDouble() / rate,
                "ms" to (System.nanoTime() - began) / 1e6))
            append.setLanguage(id, lang, Foreign.asSaid(heard, offset, lang))
        }, "foreign-set").start()
    }

    /** The session ended: the phrase being heard ends here, and the check finishes what waits (at most `timeoutMs`). */
    fun finish(timeoutMs: Long) {
        if (recognize() != null) {
            val quiet = ShortArray(rate / 10)
            repeat(8) { feed(quiet, quiet.size, true) }
            val until = System.currentTimeMillis() + timeoutMs
            while ((queue.isNotEmpty() || working != null) && System.currentTimeMillis() < until) Thread.sleep(50)
        }
        shutdown()
    }

    fun shutdown() {
        stopped = true
        queue.clear()
        worker.interrupt()
    }

    private fun loop() {
        while (!stopped) {
            val item = try { queue.take() } catch (_: InterruptedException) { return }
            working = item.piece
            try {
                val wait = item.endedAt + settleMs - System.currentTimeMillis()
                if (wait > 0) Thread.sleep(wait)
                check(item.piece)
            } catch (_: InterruptedException) {
                return
            } catch (e: Throwable) {
                trace("foreign_failed", mapOf("error" to e.javaClass.simpleName, "detail" to e.message?.take(200)))
            } finally {
                working = null
            }
        }
    }

    private fun check(p: Segmenter.Piece) {
        val asr = recognize() ?: return
        val hebrew = append.hebrewBetween(p.start, p.end)
        val words = Lexicon.WORD.findAll(hebrew).count()
        val score = lexicon.hebrew(hebrew)
        if (words >= 2 && score >= Foreign.HEBREW_BELOW) return   // Hebrew
        val began = System.nanoTime()
        val heard = asr(p.samples)
        val found = Foreign.speech(heard, p.start, lexicon)
        trace("foreign_check", mapOf("start" to p.start, "end" to p.end, "he" to hebrew, "he_score" to Math.round(score * 100) / 100.0,
            "heard" to heard.text, "found" to found.map { "${it.lang}: ${it.text}" },
            "ms" to Math.round((System.nanoTime() - began) / 1e5) / 10.0))
        if (found.isNotEmpty()) append.foreign(found)
    }

    companion object {
        const val RING_SECONDS = 300
    }
}
