package com.markin.hebrewlive

import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 16-bit PCM WAV of whole sample arrays, for «Сохранить запись (.wav)» (0.19.3). */
object Wav {
    /**
     * Writes `left` (and `right`, when given, as the second channel) at `rate` to `out`; returns the bytes written.
     * The shorter channel is padded with silence.
     */
    fun write(out: OutputStream, rate: Int, left: ShortArray, right: ShortArray? = null): Long {
        val channels = if (right != null) 2 else 1
        val frames = maxOf(left.size, right?.size ?: 0)
        val data = frames.toLong() * channels * 2
        require(data + 36 <= 0xFFFF_FFFFL) { "запись длиннее, чем помещается в WAV" }
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()).putInt((36 + data).toInt()).put("WAVE".toByteArray())
        h.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(channels.toShort()).putInt(rate).putInt(rate * channels * 2)
        h.putShort((channels * 2).toShort()).putShort(16).put("data".toByteArray()).putInt(data.toInt())
        out.write(h.array())
        val chunk = ByteBuffer.allocate(4096 * channels * 2).order(ByteOrder.LITTLE_ENDIAN)
        var i = 0
        while (i < frames) {
            chunk.clear()
            val end = minOf(frames, i + 4096)
            for (k in i until end) {
                chunk.putShort(if (k < left.size) left[k] else 0)
                if (right != null) chunk.putShort(if (k < right.size) right[k] else 0)
            }
            out.write(chunk.array(), 0, chunk.position())
            i = end
        }
        out.flush()
        return 44 + data
    }

    /**
     * Both sides as one track (0.34.0, Igor 13.12: «склеить финальную запись»): the other side and me added sample by
     * sample, clipped to 16 bits; the shorter side ends in silence. Each side is a separate microphone of the call, so
     * adding them is what a listener of the call heard.
     */
    fun mix(left: ShortArray, right: ShortArray): ShortArray =
        ShortArray(maxOf(left.size, right.size)) { k ->
            val v = (if (k < left.size) left[k].toInt() else 0) + (if (k < right.size) right[k].toInt() else 0)
            v.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
}
