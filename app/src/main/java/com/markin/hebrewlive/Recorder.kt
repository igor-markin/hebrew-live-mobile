package com.markin.hebrewlive

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * The call recording: stereo, the other side on the left and me on the right, 16 kHz, Opus in an Ogg file
 * (MediaCodec + MediaMuxer, Android 10+); AAC in .m4a where the phone has no Opus encoder. About 2.4 MB in
 * 10 minutes. 32 kbit/s (0.24.4): at 16 kbit/s Opus made the two sides one (the call of 06.12 16:46: the channels
 * were equal sample for sample; libopus on a computer does the same at 16 and keeps them apart at 32). The file goes to Recordings/HebrewLive, or to the app's own folder if that fails.
 *
 * [left] is fed by the live engine's audio thread, [right] by its own reader; the right side is lined up with
 * the left by sample count (a gap is silence, more than a second ahead is dropped).
 */
class Recorder(private val context: Context, private val name: String) {
    private val rate = LiveEngine.RATE
    private val blocks = LinkedBlockingQueue<ShortArray>()
    @Volatile private var closing = false
    private var thread: Thread? = null

    // the right side, waiting for the left
    private val rightLock = Object()
    private var rightBuf = ShortArray(rate * 2)
    private var rightLen = 0
    @Volatile var hasRight = false
        private set

    // loudness lanes
    private val quarter = rate / 4
    private var qLeft = 0
    private var qRight = 0
    private var qCount = 0
    private val peaksL = java.io.ByteArrayOutputStream()
    private val peaksR = java.io.ByteArrayOutputStream()
    @Volatile var loudestDb = -90.0
        private set

    var uri: Uri? = null
        private set
    var error: String? = null
        private set
    var mime = "audio/ogg"
        private set
    private var pfd: ParcelFileDescriptor? = null
    private var codec: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var track = -1
    private var samplesIn = 0L

    /** Opens the file and the encoder; false (with [error]) when neither Opus nor AAC can be written. */
    fun start(): Boolean {
        val opus = hasEncoder(MediaFormat.MIMETYPE_AUDIO_OPUS)
        mime = if (opus) "audio/ogg" else "audio/mp4"
        val ext = if (opus) "ogg" else "m4a"
        try {
            val fd = openTarget("$name.$ext") ?: return false
            pfd = fd
            muxer = MediaMuxer(fd.fileDescriptor, if (opus) MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG else MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val format = MediaFormat.createAudioFormat(if (opus) MediaFormat.MIMETYPE_AUDIO_OPUS else MediaFormat.MIMETYPE_AUDIO_AAC, rate, 2).apply {
                setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, rate * 2 * 2)
                if (!opus) setInteger(MediaFormat.KEY_AAC_PROFILE, android.media.MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            }
            codec = MediaCodec.createEncoderByType(format.getString(MediaFormat.KEY_MIME)!!).apply {
                configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                start()
            }
        } catch (e: Throwable) {
            error = e.toString()
            Trace.error("recorder_start", e)
            release(false)
            return false
        }
        thread = Thread({ encodeLoop() }, "recorder").apply { start() }
        Trace.event("recorder_start", "mime" to mime, "uri" to uri?.toString())
        return true
    }

    /** The other side's 100 ms block (from the live engine). */
    fun left(samples: ShortArray, n: Int) {
        if (closing || n <= 0) return
        val out = ShortArray(n * 2)
        synchronized(rightLock) {
            val take = minOf(n, rightLen)
            for (i in 0 until n) {
                out[2 * i] = samples[i]
                out[2 * i + 1] = if (i < take) rightBuf[i] else 0
            }
            System.arraycopy(rightBuf, take, rightBuf, 0, rightLen - take)
            rightLen -= take
        }
        lanes(out, n)
        blocks.add(out)
    }

    /** My side's block (its own reader thread). */
    fun right(samples: ShortArray, n: Int) {
        if (closing || n <= 0) return
        hasRight = true
        synchronized(rightLock) {
            if (rightLen + n > rightBuf.size) {
                // more than a second ahead of the other side: the oldest goes
                val drop = rightLen + n - rightBuf.size
                System.arraycopy(rightBuf, drop, rightBuf, 0, rightLen - drop)
                rightLen -= drop
            }
            System.arraycopy(samples, 0, rightBuf, rightLen, n)
            rightLen += n
        }
    }

    @Synchronized private fun lanes(stereo: ShortArray, n: Int) {
        for (i in 0 until n) {
            qLeft = maxOf(qLeft, Math.abs(stereo[2 * i].toInt()))
            qRight = maxOf(qRight, Math.abs(stereo[2 * i + 1].toInt()))
            if (++qCount == quarter) {
                peaksL.write(level(qLeft))
                peaksR.write(level(qRight))
                val db = 20 * Math.log10(qLeft / 32768.0 + 1e-9)
                if (db > loudestDb) loudestDb = db
                qLeft = 0; qRight = 0; qCount = 0
            }
        }
    }

    private fun level(peak: Int): Int {
        val db = 20 * Math.log10(peak / 32768.0 + 1e-9)
        return ((db + 60) / 60 * 100).coerceIn(0.0, 100.0).toInt()
    }

    fun peaksLeft(): ByteArray = synchronized(this) { peaksL.toByteArray() }
    fun peaksRight(): ByteArray = synchronized(this) { peaksR.toByteArray() }

    /** Ends the file; the recording's address, or null when nothing was written. */
    fun finish(): Uri? {
        closing = true
        blocks.add(ShortArray(0))   // the end
        thread?.join(5000)
        thread = null
        val ok = track >= 0
        release(ok)
        Trace.event("recorder_stop", "ok" to ok, "seconds" to samplesIn.toDouble() / rate, "right" to hasRight, "error" to error)
        return if (ok) uri else null
    }

    private fun encodeLoop() {
        val c = codec ?: return
        val info = MediaCodec.BufferInfo()
        var ended = false
        var pending: ShortArray? = null
        var offset = 0
        try {
            while (true) {
                if (!ended) {
                    val block = pending ?: blocks.poll(20, TimeUnit.MILLISECONDS)
                    if (block != null) {
                        val i = c.dequeueInputBuffer(10_000)
                        if (i >= 0) {
                            val buf = c.getInputBuffer(i)!!
                            buf.clear()
                            if (block.isEmpty()) {
                                c.queueInputBuffer(i, 0, 0, time(), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                ended = true
                                pending = null
                            } else {
                                val room = buf.remaining() / 2
                                val count = minOf(room, block.size - offset)
                                val bytes = java.nio.ByteBuffer.allocate(count * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                                for (k in 0 until count) bytes.putShort(block[offset + k])
                                buf.put(bytes.array())
                                c.queueInputBuffer(i, 0, count * 2, time(), 0)
                                samplesIn += count / 2
                                offset += count
                                if (offset >= block.size) { pending = null; offset = 0 } else pending = block
                            }
                        } else pending = block
                    }
                }
                var o = c.dequeueOutputBuffer(info, if (ended) 10_000 else 0)
                while (o != MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        track = muxer!!.addTrack(c.outputFormat)
                        muxer!!.start()
                    } else if (o >= 0) {
                        val out = c.getOutputBuffer(o)!!
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0 && track >= 0) {
                            out.position(info.offset)
                            out.limit(info.offset + info.size)
                            muxer!!.writeSampleData(track, out, info)
                        }
                        c.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                    }
                    o = c.dequeueOutputBuffer(info, 0)
                }
            }
        } catch (e: Throwable) {
            error = e.toString()
            Trace.error("recorder_encode", e)
        }
    }

    private fun time() = samplesIn * 1_000_000L / rate

    private fun release(keep: Boolean) {
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        codec = null
        runCatching { if (track >= 0) muxer?.stop() }
        runCatching { muxer?.release() }
        muxer = null
        runCatching { pfd?.close() }
        pfd = null
        val u = uri ?: return
        if (u.scheme == "content") {
            if (keep) {
                runCatching { context.contentResolver.update(u, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null) }
            } else {
                runCatching { context.contentResolver.delete(u, null, null) }
                uri = null
            }
        } else if (!keep) {
            u.path?.let { File(it).delete() }
            uri = null
        }
    }

    /** Recordings/HebrewLive/`file`, or the app's own recordings folder. */
    private fun openTarget(file: String): ParcelFileDescriptor? {
        try {
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, file)
                put(MediaStore.Audio.Media.MIME_TYPE, mime)
                put(MediaStore.Audio.Media.RELATIVE_PATH, "Recordings/HebrewLive")
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
            val u = context.contentResolver.insert(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
            if (u != null) {
                val fd = context.contentResolver.openFileDescriptor(u, "rw")
                if (fd != null) {
                    uri = u
                    return fd
                }
                context.contentResolver.delete(u, null, null)
            }
        } catch (e: Throwable) {
            Trace.error("recorder_mediastore", e)
        }
        return try {
            val dir = File(context.getExternalFilesDir(null), "recordings").apply { mkdirs() }
            val f = File(dir, file)
            uri = Uri.fromFile(f)
            ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE)
        } catch (e: Throwable) {
            error = e.toString()
            null
        }
    }

    companion object {
        const val BIT_RATE = 32_000

        /**
         * Encodes one second with a tone on the left and silence on the right as a recording would, decodes it and
         * says how loud each side came out (0.24.4): the journal's «recorder_check», at every start.
         */
        fun stereoCheck(): String {
            val rate = LiveEngine.RATE
            if (!hasEncoder(MediaFormat.MIMETYPE_AUDIO_OPUS)) return "нет Opus"
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, rate, 2).apply {
                setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, rate * 2 * 2)
            }
            val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
            val packets = mutableListOf<Pair<ByteArray, Long>>()
            var outFormat: MediaFormat? = null
            try {
                enc.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                enc.start()
                val pcm = ShortArray(rate * 2 * 2) { i -> if (i % 2 == 0) (8000 * Math.sin(2 * Math.PI * 440 * (i / 2) / rate)).toInt().toShort() else 0 }
                var fed = 0
                var ended = false
                val info = MediaCodec.BufferInfo()
                val t0 = System.nanoTime()
                while (System.nanoTime() - t0 < 5_000_000_000L) {
                    if (!ended) {
                        val i = enc.dequeueInputBuffer(10_000)
                        if (i >= 0) {
                            val buf = enc.getInputBuffer(i)!!
                            buf.clear()
                            val count = minOf(buf.remaining() / 2, pcm.size - fed, rate / 10 * 2)
                            if (count <= 0) {
                                enc.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); ended = true
                            } else {
                                val b = java.nio.ByteBuffer.allocate(count * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                                for (k in 0 until count) b.putShort(pcm[fed + k])
                                buf.put(b.array())
                                enc.queueInputBuffer(i, 0, count * 2, fed / 2 * 1_000_000L / rate, 0)
                                fed += count
                            }
                        }
                    }
                    val o = enc.dequeueOutputBuffer(info, 10_000)
                    if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) outFormat = enc.outputFormat
                    else if (o >= 0) {
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) {
                            val out = enc.getOutputBuffer(o)!!
                            out.position(info.offset); out.limit(info.offset + info.size)
                            packets += ByteArray(info.size).also { out.get(it) } to info.presentationTimeUs
                        }
                        enc.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                }
            } finally {
                runCatching { enc.stop() }; runCatching { enc.release() }
            }
            val f = outFormat ?: return "нет формата"
            val dec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
            var sumL = 0.0; var sumR = 0.0; var n = 0; var same = 0
            try {
                dec.configure(f, null, null, 0)
                dec.start()
                val info = MediaCodec.BufferInfo()
                var p = 0
                var channels = 2
                var inDone = false
                val t0 = System.nanoTime()
                while (System.nanoTime() - t0 < 5_000_000_000L) {
                    if (!inDone) {
                        val i = dec.dequeueInputBuffer(10_000)
                        if (i >= 0) {
                            if (p >= packets.size) { dec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inDone = true }
                            else { dec.getInputBuffer(i)!!.put(packets[p].first); dec.queueInputBuffer(i, 0, packets[p].first.size, packets[p].second, 0); p++ }
                        }
                    }
                    val o = dec.dequeueOutputBuffer(info, 10_000)
                    if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) channels = dec.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    else if (o >= 0) {
                        val sb = dec.getOutputBuffer(o)!!.order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                        while (sb.remaining() >= channels) {
                            val l = sb.get().toDouble(); val r = if (channels > 1) sb.get().toDouble() else l
                            sumL += l * l; sumR += r * r; n++; if (l == r) same++
                        }
                        dec.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                }
            } finally {
                runCatching { dec.stop() }; runCatching { dec.release() }
            }
            fun db(x: Double) = 10 * Math.log10(x / maxOf(n, 1) / (32768.0 * 32768.0) + 1e-12)
            return String.format(java.util.Locale.US, "слева %.1f dBFS, справа %.1f dBFS, одинаковых отсчётов %d из %d", db(sumL), db(sumR), same, n)
        }

        fun hasEncoder(mime: String): Boolean = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
            info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
        }

        /** Deletes a recording the history no longer keeps. */
        fun delete(context: Context, address: String) {
            runCatching {
                val u = Uri.parse(address)
                if (u.scheme == "content") context.contentResolver.delete(u, null, null) else u.path?.let { File(it).delete() }
            }
        }

        /**
         * Both sides of a recording as 16 kHz mono PCM (left, right), for the second pass over a call. Null when it
         * cannot be read.
         */
        fun decode(context: Context, address: String, cancelled: () -> Boolean = { false }): Pair<ShortArray, ShortArray>? {
            val ex = android.media.MediaExtractor()
            try {
                val u = Uri.parse(address)
                if (u.scheme == "content") ex.setDataSource(context, u, null) else ex.setDataSource(u.path!!)
                val t = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true } ?: return null
                ex.selectTrack(t)
                val format = ex.getTrackFormat(t)
                val dec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
                dec.configure(format, null, null, 0)
                dec.start()
                var outRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                val left = ShortStream()
                val right = ShortStream()
                val info = MediaCodec.BufferInfo()
                var inDone = false
                var acc = 0
                var sumL = 0
                var sumR = 0
                try {
                    while (!cancelled()) {
                        if (!inDone) {
                            val i = dec.dequeueInputBuffer(10_000)
                            if (i >= 0) {
                                val n = ex.readSampleData(dec.getInputBuffer(i)!!, 0)
                                if (n < 0) {
                                    dec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    inDone = true
                                } else {
                                    dec.queueInputBuffer(i, 0, n, ex.sampleTime, 0)
                                    ex.advance()
                                }
                            }
                        }
                        val o = dec.dequeueOutputBuffer(info, 10_000)
                        if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                            outRate = dec.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            channels = dec.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        } else if (o >= 0) {
                            val buf = dec.getOutputBuffer(o)!!.order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                            val factor = maxOf(1, outRate / LiveEngine.RATE)
                            while (buf.remaining() >= channels) {
                                val l = buf.get().toInt()
                                val r = if (channels > 1) buf.get().toInt() else l
                                for (k in 2 until channels) buf.get()
                                sumL += l; sumR += r
                                if (++acc == factor) {
                                    left.add((sumL / factor).toShort()); right.add((sumR / factor).toShort())
                                    acc = 0; sumL = 0; sumR = 0
                                }
                            }
                            dec.releaseOutputBuffer(o, false)
                            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                        }
                    }
                } finally {
                    runCatching { dec.stop() }
                    dec.release()
                }
                return left.toArray() to right.toArray()
            } catch (e: Throwable) {
                Trace.error("recording_decode", e)
                return null
            } finally {
                ex.release()
            }
        }
    }
}

/** A growing ShortArray. */
class ShortStream {
    private var data = ShortArray(1 shl 16)
    var size = 0
        private set

    fun add(v: Short) {
        if (size == data.size) data = data.copyOf(data.size * 2)
        data[size++] = v
    }

    fun toArray(): ShortArray = data.copyOf(size)
}
