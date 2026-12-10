package com.markin.hebrewlive.blue

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaRecorder
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import com.markin.hebrewlive.shell.ShellLink
import com.markin.hebrewlive.Trace
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * BlueTTS in the app (0.23): the models in the app's external `models/bluev3` folder (put there from the Mac, about
 * 0.6 GB), the voices to choose (my own recorded one, «Мой голос», and the bundle's men), Hebrew into the call through
 * the shell process like the phone's TTS ([com.markin.hebrewlive.CallVoice.toCall]), a sample to me, and the recording
 * of my voice (Igor 06.12 14:27: «я записываю чистый звук в настройках … 15 секунд, заготовленный текст, чистка звука,
 * нормализация громкости нашими силами»).
 */
class BlueVoice(private val context: Context) {
    val dir: File = File(File(context.getExternalFilesDir(null), "models"), "bluev3")
    /** My voice: the style tokens from my recording, and the cleaned recording itself. */
    val meFile = File(dir, "me.json")
    private val meWav = File(dir, "me.wav")

    @Volatile private var tts: BlueTts? = null
    /** How fast my voice speaks, 1 as recorded (Igor 10.12: «Добавь ползунок в настройки»). */
    @Volatile var speed = 1f
    private val voices = HashMap<String, BlueTts.Voice>()

    fun isReady(): Boolean = REQUIRED.all { File(dir, it).isFile }

    /** What is missing, for the settings; empty when ready. */
    fun missing(): List<String> = REQUIRED.filter { !File(dir, it).isFile }

    /** The voices to choose, mine first: `blue:me`, `blue:adam`, … */
    fun choices(): List<String> {
        if (!isReady()) return emptyList()
        return (if (meFile.isFile) listOf(ME) else emptyList()) + MEN.filter { File(dir, "voices/$it.json").isFile }.map { "blue:$it" }
    }

    /** The engine, loaded on first use (seconds: about 0.6 GB of models). Not on the main thread. */
    @Synchronized
    fun engine(): BlueTts = tts ?: run {
        val t0 = SystemClock.elapsedRealtime()
        BlueTts(dir, threads = THREADS).also {
            tts = it
            Trace.event("blue_load", "ms" to SystemClock.elapsedRealtime() - t0)
        }
    }

    @Synchronized
    private fun voice(name: String): BlueTts.Voice = voices.getOrPut(name) {
        if (name == ME) BlueTts.Voice.fromJson(JSONObject(meFile.readText())) else engine().stockVoice(name.removePrefix("blue:"))
    }

    /** Loads the engine and the voice ahead of the first phrase, so it is not late. */
    fun warm(name: String) {
        runCatching { engine(); voice(name) }.onFailure { Trace.error("blue_load", it) }
    }

    /** Hebrew `text` in `name` at [CALL_RATE] Hz, 16-bit. `other`: the other side's gender ("f", "m", null). */
    fun synth(text: String, name: String, other: String?): Pair<ShortArray, String> {
        val e = engine()
        val v = voice(name)
        val target = when (other) { "f" -> 2; "m" -> 1; else -> 0 }
        val r = e.synthesize(text, v, speed = speed, speaker = 1, target = target)
        val pcm = toPcm(resample(r.wav, e.sampleRate, CALL_RATE))
        val info = "g2p ${r.g2pMs} мс, модель ${r.modelMs} мс, звук ${"%.1f".format(r.wav.size / e.sampleRate.toFloat())} с"
        Trace.event("blue_say", "voice" to name, "text" to text, "ipa" to r.ipa.joinToString(" | "), "g2p_ms" to r.g2pMs,
            "model_ms" to r.modelMs, "speed" to speed, "audio_s" to r.wav.size / e.sampleRate.toFloat(), "other" to other)
        return pcm to info
    }

    /** Speaks `text` into the call; the result reads like [com.markin.hebrewlive.CallVoice.toCall]'s («…; ok: …»). */
    fun toCall(text: String, name: String, other: String?): String {
        val s = ShellLink.service?.takeIf { it.asBinder().pingBinder() }
        if (s == null && !com.markin.hebrewlive.Sim.on) return "нет служебного процесса"
        val t0 = SystemClock.elapsedRealtime()
        val (pcm, info) = runCatching { synth(text, name, other) }.getOrElse { Trace.error("blue_say", it); return "BlueTTS: ${it.message}" }
        val synthMs = SystemClock.elapsedRealtime() - t0
        val file = File(context.cacheDir, "blue-call.wav")
        writeWav(file, pcm, CALL_RATE)
        val out = if (com.markin.hebrewlive.Sim.on) runCatching { com.markin.hebrewlive.Sim.play(file, 44, CALL_RATE) }.getOrElse { "sim: ${it.message}" }
        else ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            runCatching { s!!.playToCall(fd, 44, CALL_RATE, 0) }.getOrElse { "binder: ${it.message}" }
        }
        val result = "синтез $synthMs мс ($info); $out"
        Trace.event("call_voice", "how" to 0, "voice" to name, "text" to text, "result" to result)
        return result
    }

    /**
     * Plays `text` in `name` to me only (the ▶ of the settings) and says how long it took, the models' load apart, so
     * the speed is seen on the phone. Not on the main thread.
     */
    fun hear(text: String, name: String): String {
        val t0 = SystemClock.elapsedRealtime()
        val loaded = tts != null
        runCatching { engine() }.getOrElse { Trace.error("blue_load", it); return "BlueTTS не загрузился: ${it.message}" }
        val loadMs = SystemClock.elapsedRealtime() - t0
        val t1 = SystemClock.elapsedRealtime()
        val (pcm, info) = runCatching { synth(text, name, null) }.getOrElse { Trace.error("blue_hear", it); return "BlueTTS: ${it.message}" }
        val synthMs = SystemClock.elapsedRealtime() - t1
        play(pcm, CALL_RATE)
        return "${label(name)}: фраза готова за $synthMs мс ($info)" + if (loaded) "" else "; загрузка моделей $loadMs мс, один раз"
    }

    @Volatile var recording = false
        private set
    @Volatile private var stopRecording = false

    fun stopRecording() { stopRecording = true }

    /**
     * Records my voice for up to [RECORD_S] s at 44.1 kHz, cleans it (rumble below 70 Hz cut, silence at the ends cut,
     * loudness to −20 dBFS with peaks under −2 dBFS) and takes my style tokens from it. `progress(seconds, level dB)`
     * while it records. Returns what happened, for the settings.
     */
    @SuppressLint("MissingPermission")
    fun recordMe(progress: (Float, Float) -> Unit): Pair<Boolean, String> {
        if (!isReady()) return false to "Модели BlueTTS ещё не на телефоне"
        val rate = RATE
        val rec = AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.MIC)
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
            .setBufferSizeInBytes(rate * 2).build()
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); return false to "Микрофон не открылся" }
        recording = true
        stopRecording = false
        val all = ShortArray(rate * RECORD_S)
        var got = 0
        try {
            rec.startRecording()
            val block = rate / 10
            while (got < all.size && !stopRecording) {
                val n = rec.read(all, got, min(block, all.size - got))
                if (n <= 0) break
                var sum = 0.0
                for (i in got until got + n) sum += all[i].toDouble() * all[i]
                got += n
                progress(got / rate.toFloat(), 10 * log10(max(sum / n, 1e-9) / (32768.0 * 32768.0)).toFloat())
            }
        } finally {
            runCatching { rec.stop() }
            rec.release()
            recording = false
        }
        return cloneFrom(FloatArray(got) { all[it] / 32768f }, rate, "микрофон")
    }

    /**
     * My voice from a ready recording (Igor 06.12 15:02: «нужна возможность выбрать файл с предзаписанным голосом»):
     * any sound file Android decodes (WAV, MP3, M4A, OGG/Opus of a voice message, …), its first [FILE_S] s, cleaned like
     * a recording; or a voice file of BlueTTS itself (`.json` with `style_ttl` and `style_dp`).
     */
    fun importMe(uri: Uri): Pair<Boolean, String> {
        if (!isReady()) return false to "Модели BlueTTS ещё не на телефоне"
        val head = runCatching { context.contentResolver.openInputStream(uri)?.use { s -> ByteArray(16).let { it.copyOf(max(0, s.read(it))) } } }.getOrNull()
        if (head != null && head.decodeToString().trimStart('\uFEFF', ' ', '\n', '\r', '\t').startsWith("{")) {
            val v = runCatching {
                BlueTts.Voice.fromJson(JSONObject(context.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() }))
            }.getOrElse { return false to "Это не голос BlueTTS: ${it.message}" }
            dir.mkdirs()
            meFile.writeText(v.toJson(JSONObject().put("imported", System.currentTimeMillis())).toString())
            meWav.delete()
            synchronized(this) { voices.remove(ME) }
            Trace.event("blue_clone", "from" to "json")
            return true to "Голос взят из файла BlueTTS"
        }
        val (x, rate) = runCatching { decode(uri, FILE_S + 5) }.getOrElse {
            Trace.error("blue_decode", it)
            return false to "Файл не прочитался как звук: ${it.message}"
        }
        return cloneFrom(resample(x, rate, RATE), RATE, "файл")
    }

    /** Cleans `raw`, takes the style tokens from up to [FILE_S] s of it and keeps them as «Мой голос». */
    private fun cloneFrom(raw: FloatArray, rate: Int, from: String): Pair<Boolean, String> {
        var clean = clean(raw, rate)
        if (clean.size > rate * FILE_S) clean = clean.copyOf(rate * FILE_S)
        Trace.event("blue_record", "from" to from, "raw_s" to raw.size / rate.toFloat(), "clean_s" to clean.size / rate.toFloat())
        if (clean.size < rate * 3) return false to "Слишком коротко: ${"%.1f".format(clean.size / rate.toFloat())} с речи, нужно хотя бы 3 с (лучше 8–15)"
        val t0 = SystemClock.elapsedRealtime()
        val v = runCatching { engine().voiceFromWav(clean) }.getOrElse { Trace.error("blue_clone", it); return false to "Голос не снялся: ${it.message}" }
        dir.mkdirs()
        meFile.writeText(v.toJson(JSONObject().put("recorded", System.currentTimeMillis()).put("from", from)
            .put("seconds", clean.size / rate.toDouble())).toString())
        writeWav(meWav, toPcm(clean), rate)
        synchronized(this) { voices.remove(ME) }
        Trace.event("blue_clone", "from" to from, "ms" to SystemClock.elapsedRealtime() - t0, "seconds" to clean.size / rate.toFloat())
        return true to "Голос снят (${from}): ${"%.1f".format(clean.size / rate.toFloat())} с речи"
    }

    /** The first `maxS` seconds of the file's sound track, mono, and its rate: MediaExtractor and the phone's decoders. */
    private fun decode(uri: Uri, maxS: Int): Pair<FloatArray, Int> {
        val ex = MediaExtractor()
        try {
            context.contentResolver.openFileDescriptor(uri, "r")!!.use { ex.setDataSource(it.fileDescriptor) }
            val track = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
                ?: error("в файле нет звука")
            ex.selectTrack(track)
            val format = ex.getTrackFormat(track)
            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var float = false
            val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            var out = FloatArray(rate * 10)
            var n = 0
            try {
                codec.configure(format, null, null, 0)
                codec.start()
                val info = MediaCodec.BufferInfo()
                var inDone = false
                var outDone = false
                while (!outDone) {
                    if (!inDone) {
                        val i = codec.dequeueInputBuffer(10_000)
                        if (i >= 0) {
                            val size = ex.readSampleData(codec.getInputBuffer(i)!!, 0)
                            if (size < 0) {
                                codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inDone = true
                            } else {
                                codec.queueInputBuffer(i, 0, size, ex.sampleTime, 0)
                                ex.advance()
                            }
                        }
                    }
                    val o = codec.dequeueOutputBuffer(info, 10_000)
                    if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val f = codec.outputFormat
                        rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        float = f.containsKey(MediaFormat.KEY_PCM_ENCODING) && f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                    } else if (o >= 0) {
                        val b = codec.getOutputBuffer(o)!!.order(ByteOrder.LITTLE_ENDIAN)
                        b.position(info.offset); b.limit(info.offset + info.size)
                        val frames = info.size / (channels * if (float) 4 else 2)
                        if (n + frames > out.size) out = out.copyOf(max(out.size * 2, n + frames))
                        val fb = if (float) b.slice().order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer() else null
                        val sb = if (float) null else b.slice().order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                        for (k in 0 until frames) {
                            var s = 0f
                            for (c in 0 until channels) s += fb?.get(k * channels + c) ?: (sb!!.get(k * channels + c) / 32768f)
                            out[n++] = s / channels
                        }
                        codec.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0 || n >= rate * maxS) outDone = true
                    }
                }
            } finally {
                runCatching { codec.stop() }
                codec.release()
            }
            if (n == 0) error("звук пустой")
            return out.copyOf(min(n, rate * maxS)) to rate
        } finally {
            ex.release()
        }
    }

    fun close() {
        synchronized(this) { tts?.close(); tts = null; voices.clear() }
    }

    companion object {
        const val ME = "blue:me"
        /** The bundle's men's voices (README: «male adam, daniel, david, jonathan, ethan, michael, ariel»). */
        val MEN = listOf("adam", "daniel", "david", "michael", "ethan", "jonathan", "ariel")
        val REQUIRED = listOf(
            "onnx/duration_predictor_style.onnx", "onnx/text_encoder.onnx", "onnx/vector_estimator.int8.onnx",
            "onnx/vocoder.onnx", "onnx/reference_encoder.onnx", "onnx/vocab.json", "onnx/tts.json",
            "frontend/renikud/model.int8.onnx",
        )
        /** What the call track gets: the phone's own Hebrew voice came at 24 kHz and played. */
        const val CALL_RATE = 24_000
        const val RECORD_S = 15
        /** The most of a chosen file that goes into the voice: the reference encoder needs no more. */
        const val FILE_S = 20
        /** BlueTTS's rate: the reference encoder takes it, the model gives it. */
        const val RATE = 44_100
        const val THREADS = 4

        /** What I read for the recording (06.12: the text I was given in the thread). */
        const val SAMPLE_TEXT = "Привет, это Игорь. Я записываю свой голос, чтобы программа могла говорить им на иврите. " +
            "Сегодня воскресенье, за окном тепло, а вечером я хочу погулять с семьёй и выпить кофе."

        fun label(name: String): String = when (name) {
            ME -> "Мой голос"
            else -> "BlueTTS · " + name.removePrefix("blue:")
        }

        /** Rumble below 70 Hz out, silence at the ends cut (−45 dBFS in 20 ms frames), −20 dBFS RMS, peaks ≤ −2 dBFS. */
        fun clean(x: FloatArray, rate: Int): FloatArray {
            val y = highpass(x, rate, 70.0)
            val frame = rate / 50
            fun loud(i: Int): Boolean {
                var s = 0.0
                val end = min(y.size, i + frame)
                for (k in i until end) s += y[k].toDouble() * y[k]
                return 10 * log10(max(s / max(1, end - i), 1e-12)) > -45
            }
            var a = 0
            while (a < y.size && !loud(a)) a += frame
            var b = y.size
            while (b - frame > a && !loud(b - frame)) b -= frame
            // a little air around the speech
            a = max(0, a - rate / 20); b = min(y.size, b + rate / 10)
            if (b <= a) return FloatArray(0)
            val z = y.copyOfRange(a, b)
            var sum = 0.0
            for (v in z) sum += v.toDouble() * v
            val rms = sqrt(sum / z.size)
            val peak = z.maxOf { abs(it) }.toDouble()
            if (rms < 1e-6) return z
            val gain = min(0.1 / rms, 0.794 / max(peak, 1e-9))
            for (i in z.indices) z[i] = (z[i] * gain).toFloat()
            return z
        }

        /** Second-order Butterworth high-pass (RBJ cookbook). */
        fun highpass(x: FloatArray, rate: Int, hz: Double): FloatArray {
            val w = 2 * PI * hz / rate
            val q = 1 / sqrt(2.0)
            val alpha = sin(w) / (2 * q)
            val c = cos(w)
            val b0 = (1 + c) / 2; val b1 = -(1 + c); val b2 = (1 + c) / 2
            val a0 = 1 + alpha; val a1 = -2 * c; val a2 = 1 - alpha
            val y = FloatArray(x.size)
            var x1 = 0.0; var x2 = 0.0; var y1 = 0.0; var y2 = 0.0
            for (i in x.indices) {
                val v = (b0 * x[i] + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2) / a0
                x2 = x1; x1 = x[i].toDouble(); y2 = y1; y1 = v
                y[i] = v.toFloat()
            }
            return y
        }

        /** Windowed-sinc resampling (Hann, 16 zero crossings each side), low-passed at the lower Nyquist. */
        fun resample(x: FloatArray, from: Int, to: Int): FloatArray {
            if (from == to) return x
            val ratio = to.toDouble() / from
            val n = (x.size * ratio).toInt()
            val cutoff = min(1.0, ratio) * 0.95
            val half = 16 / cutoff
            val y = FloatArray(n)
            for (i in 0 until n) {
                val t = i / ratio
                val lo = max(0, kotlin.math.ceil(t - half).toInt())
                val hi = min(x.size - 1, kotlin.math.floor(t + half).toInt())
                var acc = 0.0
                for (k in lo..hi) {
                    val d = k - t
                    val s = if (abs(d) < 1e-9) cutoff else sin(PI * cutoff * d) / (PI * d)
                    val win = 0.5 + 0.5 * cos(PI * d / half)
                    acc += x[k] * s * win
                }
                y[i] = acc.toFloat()
            }
            return y
        }

        fun toPcm(x: FloatArray): ShortArray = ShortArray(x.size) { (x[it].coerceIn(-1f, 1f) * 32767f).toInt().toShort() }

        fun writeWav(f: File, pcm: ShortArray, rate: Int) {
            f.parentFile?.mkdirs()
            val data = ByteBuffer.allocate(pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN).also { b -> pcm.forEach { b.putShort(it) } }.array()
            RandomAccessFile(f, "rw").use { r ->
                r.setLength(0)
                val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
                h.put("RIFF".toByteArray()).putInt(36 + data.size).put("WAVE".toByteArray()).put("fmt ".toByteArray())
                    .putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
                    .put("data".toByteArray()).putInt(data.size)
                r.write(h.array()); r.write(data)
            }
        }

        fun play(pcm: ShortArray, rate: Int) {
            val track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(pcm.size * 2).build()
            try {
                track.write(pcm, 0, pcm.size)
                track.play()
                Thread.sleep(pcm.size * 1000L / rate + 200)
                track.stop()
            } finally {
                track.release()
            }
        }
    }
}
