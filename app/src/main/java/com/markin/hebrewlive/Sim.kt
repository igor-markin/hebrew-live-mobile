package com.markin.hebrewlive

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.nio.ByteOrder

/**
 * «Пробный звонок» (0.26.0, Igor 07.12: «мне нужна функция имитации звонка, чтобы я мог тестировать без реальных
 * звонков»): a call without a call. The other side is a file (a session's WAV, a call recording) read in real time
 * into the same live engine a call's audio goes to, and played to Igor as the call would be heard. Every journal
 * event of a sim has `"sim": true`.
 */
object Sim {
    /** A sim call runs now: [LiveEngine] and the menu take their sim branches. */
    @Volatile var on = false
        private set
    @Volatile var file: File? = null
        private set
    /** The file was given to the engine once; a second open (the engine reopens an ended stream) gives nothing. */
    @Volatile private var given = false
    /** The file ended: the sim call ends (Core). */
    @Volatile var ended: (() -> Unit)? = null
    /** The other side's sound to Igor (0..1); it goes to the speaker or the headphones as any app sound. */
    private const val OTHER_VOLUME = 0.7f

    fun start(f: File) {
        file = f
        given = false
        on = true
        Trace.event("sim_start", "file" to f.name, "bytes" to f.length())
    }

    fun stop(why: String) {
        if (!on) return
        on = false
        Trace.event("sim_stop", "why" to why, "file" to file?.name)
    }

    /** The other side for [LiveEngine]: the file once, then nothing. */
    fun input(): AudioInput? {
        val f = file ?: return null
        if (given) return null
        given = true
        return runCatching { FileInput(f) }.onFailure { Trace.error("sim_input", it, "file" to f.name) }.getOrNull()
    }

    /** Linear resampling of mono PCM. */
    fun resample(pcm: ShortArray, from: Int, to: Int): ShortArray {
        if (from == to || pcm.isEmpty()) return pcm
        val n = (pcm.size.toLong() * to / from).toInt()
        val out = ShortArray(n)
        val step = from.toDouble() / to
        for (i in 0 until n) {
            val x = i * step
            val a = x.toInt().coerceAtMost(pcm.size - 1)
            val b = (a + 1).coerceAtMost(pcm.size - 1)
            val f = x - a
            out[i] = (pcm[a] * (1 - f) + pcm[b] * f).toInt().toShort()
        }
        return out
    }

    /** The other side's file: decoded (WAV, OGG/Opus, M4A…), its first channel at 16 kHz, read in real time. */
    class FileInput(private val f: File) : AudioInput {
        private val pcm: ShortArray = decode(f)
        private var at = 0
        private val track: AudioTrack
        @Volatile private var closed = false

        init {
            val min = AudioTrack.getMinBufferSize(LiveEngine.RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(LiveEngine.RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(maxOf(min, LiveEngine.RATE / 5 * 2)).setTransferMode(AudioTrack.MODE_STREAM).build()
            track.setVolume(OTHER_VOLUME)
            track.play()
            Trace.event("sim_input", "file" to f.name, "seconds" to pcm.size.toDouble() / LiveEngine.RATE)
        }

        override val label: String get() = "пробный звонок: ${f.name}"
        override val silenced: Boolean get() = false

        /** The next 100 ms; the speaker's blocking write keeps it in real time. -1 at the end: the sim call ends. */
        override fun read(out: ShortArray): Int {
            if (closed) return -1
            if (at >= pcm.size) {
                close()
                ended?.invoke()
                return -1
            }
            val n = minOf(out.size, pcm.size - at)
            System.arraycopy(pcm, at, out, 0, n)
            at += n
            track.write(out, 0, n)
            return n
        }

        override fun close() {
            synchronized(this) {
                if (closed) return
                closed = true
            }
            runCatching { track.stop() }
            runCatching { track.release() }
        }
    }

    /** The first channel of `f` at 16 kHz. */
    fun decode(f: File): ShortArray {
        val ex = MediaExtractor()
        ex.setDataSource(f.path)
        try {
            val track = (0 until ex.trackCount).first { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
            ex.selectTrack(track)
            val format = ex.getTrackFormat(track)
            val mime = format.getString(MediaFormat.KEY_MIME)!!
            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val out = java.io.ByteArrayOutputStream()
            val codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            while (true) {
                if (!inputDone) {
                    val i = codec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val n = ex.readSampleData(codec.getInputBuffer(i)!!, 0)
                        if (n < 0) {
                            codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 10_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    codec.outputFormat.let { rate = it.getInteger(MediaFormat.KEY_SAMPLE_RATE); channels = it.getInteger(MediaFormat.KEY_CHANNEL_COUNT) }
                } else if (o >= 0) {
                    val buf = codec.getOutputBuffer(o)!!
                    val bytes = ByteArray(info.size)
                    buf.position(info.offset)
                    buf.get(bytes)
                    out.write(bytes)
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
            codec.stop()
            codec.release()
            val all = out.toByteArray()
            val shorts = ShortArray(all.size / 2)
            java.nio.ByteBuffer.wrap(all).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(shorts)
            return resample(firstChannel(shorts, channels), rate, LiveEngine.RATE)
        } finally {
            ex.release()
        }
    }

    fun firstChannel(pcm: ShortArray, channels: Int): ShortArray =
        if (channels <= 1) pcm else ShortArray(pcm.size / channels) { pcm[it * channels] }
}
