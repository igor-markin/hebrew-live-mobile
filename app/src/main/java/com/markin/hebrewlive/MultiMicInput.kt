package com.markin.hebrewlive

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.sqrt

/**
 * Trial of 17.12 (Igor: «писать с трёх микрофонов»): the Pixel's built-in microphones as three separate channels at
 * 48 kHz (channel index mask 0x7: the phone's audio policy lists 0x80000007 for "microphones"), mixed to one 16 kHz
 * channel for the Mac. Each channel also goes to a local 3-channel WAV (files/mics, never sent anywhere) to compare
 * the microphones and a beamformer later. [open] gives null when the phone refuses three channels; the caller then
 * takes the usual [MicInput].
 *
 * The sound lab (18.12) also takes one channel alone, or the three [ALIGNED]: each later channel is shifted by its
 * delay to the first (cross-correlation over ±[MAX_LAG] frames of loud blocks), then they are averaged.
 */
@SuppressLint("MissingPermission")
class MultiMicInput private constructor(
    private val record: AudioRecord,
    val sourceName: String,
    private val wavFile: File?,
    private val pick: Int,
    private val onLags: ((String) -> Unit)?,
) : AudioInput {
    override val label = when (pick) { MIX -> "3 микрофона"; ALIGNED -> "3 микрофона, выровнены"; else -> "микрофон ${pick + 1} из 3" }
    override val silenced = false
    val session: Int get() = record.audioSessionId
    private val lag = IntArray(CHANNELS)
    private var hist = ShortArray(0)            // the last 2·MAX_LAG frames before this block, all channels
    private var ext = ShortArray(0)

    private val wav = wavFile?.let { BufferedOutputStream(FileOutputStream(it), 1 shl 16) }
    private var wavBytes = 0L
    private var buf = ShortArray(0)
    private var bytes = ByteArray(0)
    private var closed = false

    init {
        wav?.write(header(0))
        record.startRecording()
        Trace.event("mic_array_open", "source" to sourceName, "channels" to record.channelCount, "rate" to record.sampleRate,
            "wav" to wavFile?.name)
    }

    override fun read(out: ShortArray): Int {
        val frames = out.size * FACTOR
        if (buf.size != frames * CHANNELS) buf = ShortArray(frames * CHANNELS)
        var got = 0
        while (got < buf.size) {
            val n = record.read(buf, got, buf.size - got)
            if (n <= 0) break
            got += n
        }
        val whole = got / (CHANNELS * FACTOR)
        save(got)
        when (pick) {
            MIX -> out.indices.forEach { if (it < whole) out[it] = mix(buf, it) }
            ALIGNED -> aligned(out, whole)
            else -> out.indices.forEach { if (it < whole) out[it] = one(buf, it, pick) }
        }
        return whole
    }

    /** Frames are taken MAX_LAG late, so a channel heard up to MAX_LAG frames later or earlier is still in reach. */
    private fun aligned(out: ShortArray, whole: Int) {
        val frames = whole * FACTOR
        val h = 2 * MAX_LAG
        if (hist.size != h * CHANNELS) hist = ShortArray(h * CHANNELS)
        if (ext.size != (h + frames) * CHANNELS) ext = ShortArray((h + frames) * CHANNELS)
        System.arraycopy(hist, 0, ext, 0, h * CHANNELS)
        System.arraycopy(buf, 0, ext, h * CHANNELS, frames * CHANNELS)
        measure(ext, h + frames)
        for (i in 0 until whole) {
            var s = 0
            for (k in 0 until FACTOR) {
                val f = h - MAX_LAG + i * FACTOR + k
                for (c in 0 until CHANNELS) s += ext[(f + lag[c]) * CHANNELS + c]
            }
            out[i] = (s / (FACTOR * CHANNELS)).toShort()
        }
        System.arraycopy(ext, frames * CHANNELS, hist, 0, h * CHANNELS)
    }

    /** Each channel's delay to the first, from a loud stretch only (speech, not the room's hum); kept between blocks. */
    private fun measure(x: ShortArray, frames: Int) {
        val n = minOf(frames - 2 * MAX_LAG, 4800)
        if (n < 960) return
        var e0 = 0.0
        for (f in 0 until n) { val v = x[(MAX_LAG + f) * CHANNELS].toDouble(); e0 += v * v }
        if (e0 / n < 300.0 * 300.0) return                       // under about -40 dBFS: nothing to align on
        var changed = false
        for (c in 1 until CHANNELS) {
            var best = 0.0; var bestL = lag[c]; var ec = 0.0
            for (f in 0 until n) { val v = x[(MAX_LAG + f) * CHANNELS + c].toDouble(); ec += v * v }
            for (l in -MAX_LAG..MAX_LAG) {
                var s = 0.0
                for (f in 0 until n) s += x[(MAX_LAG + f) * CHANNELS].toDouble() * x[(MAX_LAG + f + l) * CHANNELS + c]
                if (s > best) { best = s; bestL = l }
            }
            if (best / sqrt(e0 * ec + 1.0) > 0.3 && bestL != lag[c]) { lag[c] = bestL; changed = true }
        }
        if (changed) onLags?.invoke((1 until CHANNELS).joinToString(" · ") { "мик ${it + 1}: ${"%+.2f".format(lag[it] * 1000.0 / RATE)} мс" })
    }

    private fun save(samples: Int) {
        val w = wav ?: return
        if (bytes.size != samples * 2) bytes = ByteArray(samples * 2)
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(buf, 0, samples)
        try { w.write(bytes, 0, samples * 2); wavBytes += samples * 2 } catch (_: Throwable) {}
    }

    override fun close() {
        if (closed) return
        closed = true
        try { record.stop() } catch (_: Throwable) {}
        record.release()
        try {
            wav?.close()
            wavFile?.let { RandomAccessFile(it, "rw").use { f -> f.seek(0); f.write(header(wavBytes)) } }
        } catch (_: Throwable) {}
        Trace.event("mic_array_close", "wav_s" to wavBytes / (2.0 * CHANNELS * RATE))
    }

    companion object {
        const val CHANNELS = 3
        const val RATE = 48000
        const val FACTOR = RATE / AudioInput.RATE
        const val MIX = -1
        const val ALIGNED = -2
        /** ±1 ms at 48 kHz: farther than sound goes between the Pixel's microphones (about 15 cm, 0.45 ms). */
        const val MAX_LAG = 48

        fun one(buf: ShortArray, i: Int, c: Int): Short {
            var s = 0
            val at = i * FACTOR * CHANNELS
            for (k in 0 until FACTOR) s += buf[at + k * CHANNELS + c]
            return (s / FACTOR).toShort()
        }

        /** One 16 kHz sample out of FACTOR frames of three channels: the plain mean of the nine samples. */
        fun mix(buf: ShortArray, i: Int): Short {
            var s = 0
            val at = i * FACTOR * CHANNELS
            for (k in 0 until FACTOR * CHANNELS) s += buf[at + k]
            return (s / (FACTOR * CHANNELS)).toShort()
        }

        fun header(dataBytes: Long): ByteArray = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt((36 + dataBytes).toInt()); put("WAVE".toByteArray())
            put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(CHANNELS.toShort()); putInt(RATE)
            putInt(RATE * CHANNELS * 2); putShort((CHANNELS * 2).toShort()); putShort(16)
            put("data".toByteArray()); putInt(dataBytes.toInt())
        }.array()

        fun open(context: Context, am: AudioManager, pick: Int = MIX, keepWav: Boolean = true,
                 onLags: ((String) -> Unit)? = null): MultiMicInput? {
            val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE)
                .setChannelIndexMask(0x7).build()
            val sources = listOf(
                "unprocessed" to MediaRecorder.AudioSource.UNPROCESSED,
                "voice_recognition" to MediaRecorder.AudioSource.VOICE_RECOGNITION,
                "mic" to MediaRecorder.AudioSource.MIC,
            )
            for ((name, src) in sources) {
                if (src == MediaRecorder.AudioSource.UNPROCESSED &&
                    am.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) != "true") continue
                val r = try {
                    AudioRecord.Builder().setAudioSource(src).setAudioFormat(format)
                        .setBufferSizeInBytes(RATE * CHANNELS * 2).build()
                } catch (e: Throwable) {
                    Trace.event("mic_array_refused", "source" to name, "why" to e.toString().take(120)); null
                } ?: continue
                if (r.state != AudioRecord.STATE_INITIALIZED || r.channelCount != CHANNELS || r.sampleRate != RATE) {
                    Trace.event("mic_array_refused", "source" to name, "channels" to r.channelCount, "rate" to r.sampleRate)
                    r.release(); continue
                }
                val dir = if (keepWav) context.getExternalFilesDir("mics") else null
                val file = dir?.let { File(it, SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + "-3ch.wav") }
                return MultiMicInput(r, name, file, pick, onLags)
            }
            return null
        }
    }
}
