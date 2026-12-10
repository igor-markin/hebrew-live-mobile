package com.markin.hebrewlive

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaRecorder
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue

/**
 * «Пробный звонок» (0.26.0, Igor 07.12: «мне нужна функция имитации звонка, чтобы я мог тестировать без реальных
 * звонков»): a call without a call. The other side is a file (a session's WAV, a call recording, Hebrew phrases said by
 * the phone's voice) read in real time into the same live engine a call's audio goes to, and played to Igor as the
 * call would be heard. What would go into the call (my Hebrew, the intro) is played to Igor instead and goes into the
 * recording's right channel. My microphone is the phone's own. Every journal event of a sim has `"sim": true`.
 */
object Sim {
    /** A sim call runs now: [CallVoice], [MyVoice], [LiveEngine] and the menu take their sim branches. */
    @Volatile var on = false
        private set
    @Volatile var file: File? = null
        private set
    /** The file was given to the engine once; a second open (the engine reopens an ended stream) gives nothing. */
    @Volatile private var given = false
    /** The file ended: the sim call ends (Core). */
    @Volatile var ended: (() -> Unit)? = null
    /** Played into «the call», for the recording's right channel: 16 kHz blocks. */
    val uplink = LinkedBlockingQueue<ShortArray>()
    /** Something goes «into the call» now: my microphone is not listened to meanwhile (it would hear it from the speaker). */
    @Volatile var playing = false
        private set
    /** The other side's sound to Igor (0..1); it goes to the speaker or the headphones as any app sound. */
    @Volatile var otherVolume = 0.7f
    /** Below 1 while «Сказать» is on (the call's relayGain): the sim's other side is then silent, from the next 100 ms. */
    @Volatile var otherGain = 1f

    fun start(f: File) {
        file = f
        given = false
        uplink.clear()
        on = true
        Trace.event("sim_start", "file" to f.name, "bytes" to f.length())
    }

    fun stop(why: String) {
        if (!on) return
        on = false
        Trace.event("sim_stop", "why" to why, "file" to file?.name)
        uplink.clear()
    }

    /** The other side for [LiveEngine]: the file once, then nothing. */
    fun input(): AudioInput? {
        val f = file ?: return null
        if (given) return null
        given = true
        return runCatching { FileInput(f) }.onFailure { Trace.error("sim_input", it, "file" to f.name) }.getOrNull()
    }

    /**
     * What would go into the call: 16-bit mono PCM in `file` after `skip` bytes at `rate`, played to Igor (blocking,
     * as the shell's playToCall) and queued for the recording. Returns «ok: …» as playToCall does.
     */
    fun play(file: File, skip: Int, rate: Int): String {
        val pcm = RandomAccessFile(file, "r").use { raf ->
            val bytes = ByteArray((raf.length() - skip).toInt().coerceAtLeast(0))
            raf.seek(skip.toLong())
            raf.readFully(bytes)
            ShortArray(bytes.size / 2).also { java.nio.ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }
        }
        if (pcm.isEmpty()) return "пусто"
        for (block in blocks(resample(pcm, rate, LiveEngine.RATE), LiveEngine.RATE / 10)) uplink.offer(block)
        val t0 = System.nanoTime()
        playing = true
        try { playPcm(pcm, rate, 1f) } finally { playing = false }
        return "ok: sim, ${pcm.size * 1000L / rate} мс звука, ${(System.nanoTime() - t0) / 1_000_000} мс"
    }

    private fun playPcm(pcm: ShortArray, rate: Int, volume: Float) {
        val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(maxOf(min, rate / 5 * 2)).setTransferMode(AudioTrack.MODE_STREAM).build()
        try {
            track.setVolume(volume)
            track.play()
            var at = 0
            while (at < pcm.size) {
                val n = track.write(pcm, at, minOf(rate / 10, pcm.size - at))
                if (n <= 0) break
                at += n
            }
            // the tail still in the buffer
            Thread.sleep(maxOf(min, rate / 5 * 2) * 1000L / 2 / rate)
            track.stop()
        } finally {
            track.release()
        }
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

    /** `pcm` cut into blocks of `size` (the last one shorter). */
    fun blocks(pcm: ShortArray, size: Int): List<ShortArray> = (pcm.indices step size).map { pcm.copyOfRange(it, minOf(it + size, pcm.size)) }

    /**
     * The recording's right channel during a sim: every 100 ms the next block of what went «into the call», or
     * silence, so both sides stay in time.
     */
    fun nextUplink(): ShortArray = uplink.poll() ?: ShortArray(LiveEngine.RATE / 10)

    /** Mono 16-bit WAV at `rate` (the sim's phrases, said by the phone's voice). */
    fun writeWav(f: File, pcm: ShortArray, rate: Int) {
        val data = pcm.size * 2
        val b = java.nio.ByteBuffer.allocate(44 + data).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + data).put("WAVE".toByteArray()).put("fmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16).put("data".toByteArray()).putInt(data)
        for (s in pcm) b.putShort(s)
        f.writeBytes(b.array())
    }

    /** The other side's file: decoded (WAV, OGG/Opus, M4A…), its first channel at 16 kHz, read in real time. */
    class FileInput(private val f: File) : AudioInput {
        private val pcm: ShortArray = decode(f)
        private var at = 0
        private val track: AudioTrack
        @Volatile private var closed = false
        private var volume = otherVolume

        init {
            val min = AudioTrack.getMinBufferSize(LiveEngine.RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(LiveEngine.RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(maxOf(min, LiveEngine.RATE / 5 * 2)).setTransferMode(AudioTrack.MODE_STREAM).build()
            track.setVolume(otherVolume)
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
            // silent, not quieter: the loudspeaker is next to the microphone, and at 20 % the menu still came back
            // as my words (10.12 12:31:11)
            val v = if (otherGain < 1f) 0f else otherVolume
            if (v != volume) {
                volume = v
                runCatching { track.setVolume(v) }
                Trace.event("sim_volume", "volume" to v)
            }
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

    /** My microphone during a sim (no call, no shell): the phone's own, as [MicInput]. */
    @SuppressLint("MissingPermission")
    class SimMic : AudioInput {
        private val record = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, LiveEngine.RATE,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
            maxOf(AudioRecord.getMinBufferSize(LiveEngine.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), LiveEngine.RATE))
        val ok = record.state == AudioRecord.STATE_INITIALIZED
        init { if (ok) record.startRecording() }
        override val label: String get() = "пробный звонок: мой микрофон"
        override val silenced: Boolean get() = false
        override fun read(out: ShortArray): Int = record.read(out, 0, out.size).let { if (it < 0) -1 else it }
        override fun close() {
            runCatching { record.stop() }
            runCatching { record.release() }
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
