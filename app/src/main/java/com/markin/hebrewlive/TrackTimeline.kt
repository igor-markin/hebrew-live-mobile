package com.markin.hebrewlive

/**
 * Two tracks laid on the call's clock into a [Recorder] (0.24.4, Igor 06.12 «всё по дорожкам»): my microphone on the
 * left, the Russian said to me on the right. Either arrives when it arrives (the microphone only while «Рация» or
 * «Перевожу» is on, the Russian when a phrase starts, synthesized again for the file), so blocks go to the file
 * [DELAY_NS] after their time; a gap is silence, and what comes later than that is cut at the front.
 */
class TrackTimeline(private val recorder: Recorder, private val startNs: Long = System.nanoTime()) {
    private val rate = LiveEngine.RATE
    private class Piece(val track: Int, val start: Long, val samples: ShortArray)

    private val pieces = mutableListOf<Piece>()
    /** Samples written so far, from the start. */
    private var written = 0L
    @Volatile private var running = true
    private val thread = Thread({ loop() }, "track-timeline").also { it.start() }

    /** `samples` of `track` (0 left, 1 right) that began at `atNs` (System.nanoTime). */
    fun put(track: Int, atNs: Long, samples: ShortArray, n: Int = samples.size) {
        if (!running || n <= 0) return
        val start = (atNs - startNs) * rate / 1_000_000_000L
        synchronized(pieces) { pieces += Piece(track, start, if (n == samples.size) samples.copyOf() else samples.copyOf(n)) }
    }

    private fun loop() {
        try {
            while (running) {
                Thread.sleep(100)
                val until = (System.nanoTime() - startNs - DELAY_NS) * rate / 1_000_000_000L
                emit(until)
            }
        } catch (_: InterruptedException) {
        }
    }

    /** Writes blocks of 100 ms up to `until` samples. */
    private fun emit(until: Long) {
        val block = rate / 10
        while (written + block <= until) {
            val l = ShortArray(block)
            val r = ShortArray(block)
            synchronized(pieces) {
                val it = pieces.iterator()
                while (it.hasNext()) {
                    val p = it.next()
                    val end = p.start + p.samples.size
                    if (end <= written) { it.remove(); continue }
                    val from = maxOf(p.start, written)
                    val to = minOf(end, written + block)
                    if (from >= to) continue
                    val dst = if (p.track == 0) l else r
                    for (k in from until to) {
                        val i = (k - written).toInt()
                        dst[i] = (dst[i] + p.samples[(k - p.start).toInt()]).coerceIn(-32768, 32767).toShort()
                    }
                }
            }
            recorder.right(r, block)
            recorder.left(l, block)
            written += block
        }
    }

    /** Writes what is left and ends the file; its address, or null. */
    fun finish(): android.net.Uri? {
        running = false
        thread.interrupt()
        thread.join(1000)
        val last = synchronized(pieces) { pieces.maxOfOrNull { it.start + it.samples.size } ?: 0L }
        emit(maxOf(last, (System.nanoTime() - startNs) * rate / 1_000_000_000L) + rate / 10)
        return recorder.finish()
    }

    companion object {
        /** How late a piece may come and still be written whole: the Russian is synthesized again, up to ~2 s. */
        const val DELAY_NS = 4_000_000_000L
    }
}

/** ShortArray + ShortArray, clipped. */
private operator fun Short.plus(o: Short): Int = this.toInt() + o.toInt()
