package com.markin.hebrewlive

import android.annotation.SuppressLint
import android.content.res.AssetManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import android.util.Log
import com.k2fsa.sherpa.onnx.EndpointConfig
import com.k2fsa.sherpa.onnx.EndpointRule
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import org.json.JSONObject
import java.io.File
import com.markin.hebrewlive.live.AppendLive
import com.markin.hebrewlive.live.Card
import com.markin.hebrewlive.live.ClauseMt
import com.markin.hebrewlive.live.LiveSettings
import com.markin.hebrewlive.live.RawModel
import com.markin.hebrewlive.live.Vocabulary


/**
 * Microphone or call -> sherpa-onnx zipformer2 (ivrit.ai, CPU) -> words -> [AppendLive] -> MiLMMT (llama.cpp, CPU).
 * The screen is append-only, as the desktop's: shown Hebrew and shown Russian are never rewritten.
 */
class LiveEngine(
    private val assets: AssetManager,
    private val audioManager: AudioManager,
    private val callAudio: CallAudio?,
    private val sessionsDir: File,
    private val listener: Listener,
) {
    interface Listener {
        fun onCard(card: Card)
        fun onStatus(text: String)
    }

    private val recognizer: OnlineRecognizer by lazy { OnlineRecognizer(assets, recognizerConfig()) }
    @Volatile private var translator: MtEngine? = null

    /** The owner's words from the desktop app, built into the APK (assets/vocabulary.json, not in the repository). */
    val vocabulary: Vocabulary by lazy {
        val v = try {
            Vocabulary.parse(assets.open("vocabulary.json").bufferedReader().use { it.readText() })
        } catch (_: Exception) {
            Vocabulary.EMPTY
        }
        Trace.event("vocabulary", "entries" to v.entries.size)
        v
    }

    /** Held through each model call, so a translator is swapped (and the old one closed) only between calls. */
    private val callLock = Any()

    /** The model as [ClauseMt] sees it: the translator attached now, or none. */
    private val model = object : RawModel {
        @Volatile private var info: Map<String, Any?> = mapOf("stop" to "error")

        override fun generateRaw(prompt: String, maxTokens: Int, bounds: IntArray?, upto: Int, onText: (String, Boolean) -> Boolean): String =
            synchronized(callLock) {
                val t = translator ?: throw IllegalStateException("no translation model")
                // Switched here, on the translator's thread, between calls: a switch builds a new context.
                if (t is Translator && t.attention != LiveSettings.alignAtt) {
                    t.attention = LiveSettings.alignAtt
                    Trace.event("alignatt", "on" to t.attention)
                    if (LiveSettings.alignAtt && !t.attention) LiveSettings.alignAtt = false   // no context for it: the word count
                }
                try {
                    t.generateRaw(prompt, maxTokens, bounds, upto, onText)
                } finally {
                    val s = t.lastStats
                    lastStats = s
                    info = mapOf("stop" to s.stop, "prompt_tokens" to s.promptTokens, "reused_tokens" to s.reusedTokens,
                        "prompt_ms" to s.promptMs, "tokens" to s.tokens, "gen_ms" to s.genMs, "first_token_ms" to s.firstTokenMs,
                        "tok_per_s" to s.tokensPerSecond, "model" to t.modelName, "budget" to t.lastBudget,
                        "alignatt" to t.attention, "aligned" to s.aligned, "mass" to s.mass, "accessible" to s.accessible,
                        "hebrew_tokens" to s.hebrewTokens, "checks" to s.checks) + t.info()
                }
            }

        override fun lastCallInfo(): Map<String, Any?> = info
    }

    /** Stats of the last model call, for the screen. */
    @Volatile var lastStats: MtStats? = null
        private set

    @Volatile private var live: AppendLive? = null
    val lags: List<Double> get() = live?.lagSnapshot() ?: emptyList()

    @Volatile private var recording = false
    private var audioThread: Thread? = null

    /** Loudness of the last 100 ms, dBFS (-90 = silence). */
    @Volatile var levelDb = -90.0
    /** Android silences the current input (another app took the microphone, or a call started). */
    @Volatile var silenced = false
    /** What is being listened to now: the microphone or the call. */
    @Volatile var source = ""

    // Recognizer cost: seconds of compute per second of audio.
    @Volatile var asrAudioSeconds = 0.0
    @Volatile var asrComputeSeconds = 0.0
    private var log: java.io.Writer? = null
    private var wav: WavWriter? = null

    /** Puts `t` in place of the translator now attached, between two calls; returns the old one, no longer in use. */
    fun attachTranslator(t: MtEngine?): MtEngine? = synchronized(callLock) {
        val old = translator
        translator = t
        if (t != null) LiveSettings.attentionAvailable = t is Translator
        Trace.event("translator", "model" to t?.modelName, "attention" to LiveSettings.attentionAvailable, "info" to t?.info())
        old
    }

    val isRecording: Boolean get() = recording

    fun warmUpRecognizer(): Long {
        val t0 = SystemClock.elapsedRealtime()
        recognizer.hashCode()
        vocabulary.hashCode()
        return SystemClock.elapsedRealtime() - t0
    }

    private fun newLive(): AppendLive {
        val mt = ClauseMt(model, { vocabulary }) { fields ->
            val ev = fields["ev"] as String
            Trace.event(ev, *fields.filterKeys { it != "ev" }.map { it.key to it.value }.toTypedArray())
        }
        return AppendLive(mt, object : AppendLive.Listener {
            override fun onCard(card: Card) {
                listener.onCard(card)
                if (card.closed) writeLog(card)
            }

            override fun trace(event: String, fields: Map<String, Any?>) {
                Trace.event(event, *(fields + ("audio_s" to audioS)).map { it.key to it.value }.toTypedArray())
            }
        }, now = { SystemClock.elapsedRealtimeNanos() / 1e9 })
    }

    @SuppressLint("MissingPermission")
    fun start() {
        if (recording) return
        recording = true
        sessionsDir.mkdirs()
        val name = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date())
        log = File(sessionsDir, "$name.jsonl").bufferedWriter()
        wav = WavWriter(File(sessionsDir, "$name.wav"), RATE)
        sessionName = name
        live?.shutdown()
        live = newLive()
        Trace.event("session_start", "session" to name, "wav" to "$name.wav",
            "model" to translator?.modelName, "translator_info" to translator?.info(),
            "audio_mode" to audioManager.mode, "shizuku" to callAudio?.state()?.name,
            "config" to mapOf(
                "rate" to RATE, "asr_threads" to 2, "screen" to "append-only (desktop append_live)",
                "pause_join_s" to AppendLive.PAUSE_JOIN, "settings" to LiveSettings.snapshot(),
                "endpoint" to "silence 0.8 s after speech; phrase 30 s", "vocabulary_entries" to vocabulary.entries.size,
            ))
        Trace.system("session_start")
        audioThread = Thread({ audioLoop() }, "asr").apply { start() }
    }

    fun stop() {
        recording = false
        audioThread?.join(3000)
        audioThread = null
        Trace.event("session_stop", "session" to sessionName, "audio_s" to samplesTotal.toDouble() / RATE,
            "asr_rtf" to if (asrAudioSeconds > 0) asrComputeSeconds / asrAudioSeconds else null)
        wav?.close()
        wav = null
    }

    fun clear() {}

    private fun recognizerConfig() = OnlineRecognizerConfig(
        featConfig = FeatureConfig(sampleRate = RATE, featureDim = 80, dither = 0f),
        modelConfig = OnlineModelConfig(
            transducer = OnlineTransducerModelConfig(
                encoder = "asr/encoder.int8.onnx",
                decoder = "asr/decoder.int8.onnx",
                joiner = "asr/joiner.int8.onnx",
            ),
            tokens = "asr/tokens.txt",
            numThreads = 2,
            modelType = "zipformer2",
            provider = "cpu",
        ),
        endpointConfig = EndpointConfig(
            // The endpoint is the desktop's pause: 0.8 s of silence after speech. Sentences are no longer cut by
            // length (cards close at a sentence end), so the 8 s rule of 0.5.0 is off; 30 s bounds a stream.
            rule1 = EndpointRule(false, 1000f, 0f),
            rule2 = EndpointRule(true, 0.8f, 0f),
            rule3 = EndpointRule(false, 0f, 30f),
        ),
        enableEndpoint = true,
        decodingMethod = "greedy_search",
    )

    private fun inCall() = audioManager.mode == AudioManager.MODE_IN_CALL

    private fun openMic(): AudioInput? = MicInput(audioManager).takeIf { it.ok } ?: run {
        listener.onStatus("Микрофон недоступен")
        null
    }

    /** During a phone call Android silences the microphone of ordinary apps: switch to call audio via Shizuku and back. */
    private fun switchIfNeeded(input: AudioInput, now: Long): AudioInput {
        if (now - lastSwitchCheck < 1000) return input
        lastSwitchCheck = now
        val calls = callAudio
        if (input is MicInput && inCall()) {
            if (calls == null || calls.state() != CallAudio.State.READY) {
                if (!warnedNoShizuku) {
                    warnedNoShizuku = true
                    traceInput(input, "call without Shizuku")
                    listener.onStatus("⚠ Идёт звонок: Android заглушил микрофон. Для звука звонка нужен Shizuku с разрешением для Hebrew Live.")
                }
                return input
            }
            if (now - lastCallAttempt < 10_000) return input
            lastCallAttempt = now
            val call = calls.open()
            if (call == null) {
                traceInput(input, "call audio failed", calls.lastError)
                listener.onStatus("⚠ Идёт звонок, а звук звонка не открылся: ${calls.lastError}")
                return input
            }
            input.close()
            traceInput(call, "call started")
            listener.onStatus("Звонок: слушаю ${call.label}")
            return call
        }
        if (input is CallStream && !inCall()) {
            input.close()
            warnedNoShizuku = false
            val mic = openMic() ?: return input
            traceInput(mic, "call ended")
            listener.onStatus("Звонок закончился, слушаю микрофон")
            return mic
        }
        return input
    }

    private var sessionName = ""
    /** Samples written to the session WAV so far: the audio clock of every event. */
    @Volatile private var samplesTotal = 0L
    private val audioS: Double get() = samplesTotal.toDouble() / RATE

    private fun traceInput(input: AudioInput, reason: String, error: String? = null) {
        Trace.event("input", "source" to input.label, "reason" to reason, "audio_s" to audioS,
            "audio_mode" to audioManager.mode, "shizuku" to callAudio?.state()?.name,
            "silenced" to input.silenced, "error" to error)
    }

    private var lastSwitchCheck = 0L
    private var lastCallAttempt = 0L
    private var warnedNoShizuku = false

    private fun audioLoop() {
        lastSwitchCheck = 0L
        lastCallAttempt = 0L
        warnedNoShizuku = false
        samplesTotal = 0L
        val append = live ?: return
        var input: AudioInput = openMic() ?: run {
            recording = false
            return
        }
        val stream = recognizer.createStream("")
        /** Audio seconds where the stream began (it restarts at every endpoint). */
        var streamStart = 0.0
        val chunk = ShortArray(RATE / 10)
        var wasSilenced = false
        listener.onStatus("Слушаю ${input.label}")
        traceInput(input, "start")
        append.setSource(input.label)
        // Per-second audio summary for the journal.
        var secSamples = 0
        var secEnergy = 0.0
        var secPeakDb = -90.0
        var secCompute = 0.0
        var lastSystem = SystemClock.elapsedRealtime()
        fun restart() {
            recognizer.reset(stream)
            streamStart = audioS
            append.streamReset()
        }
        try {
            while (recording) {
                val before = input
                input = switchIfNeeded(input, SystemClock.elapsedRealtime())
                if (input !== before) {
                    // A new input: what was heard on the old one ends there, the stream starts again.
                    val r = recognizer.getResult(stream)
                    append.collect(r.tokens, r.timestamps, streamStart, false, final = true, reason = "input")
                    restart()
                    append.setSource(input.label)
                }
                val n = input.read(chunk)
                if (n < 0) {
                    // The call stream ended (the shell process stopped): back to the microphone.
                    input.close()
                    Trace.event("input_ended", "source" to input.label, "audio_s" to audioS)
                    input = openMic() ?: break
                    traceInput(input, "call stream ended")
                    listener.onStatus("Звук звонка прервался, слушаю микрофон")
                    append.setSource(input.label)
                    continue
                }
                silenced = input.silenced
                if (silenced != wasSilenced) {
                    wasSilenced = silenced
                    Trace.event("silenced", "value" to silenced, "source" to input.label, "audio_s" to audioS, "audio_mode" to audioManager.mode)
                    if (input is MicInput && !inCall()) listener.onStatus(
                        if (silenced) "⚠ Микрофон забрало другое приложение. Распознавание слышит тишину."
                        else "Слушаю ${input.label}"
                    )
                }
                if (n == 0) {
                    append.tick()
                    continue
                }
                wav?.write(chunk, n)
                samplesTotal += n
                append.setClock(audioS)
                val samples = FloatArray(n) { chunk[it] / 32768f }
                var energy = 0.0
                for (v in samples) energy += v * v
                levelDb = 10 * Math.log10(energy / n + 1e-9)
                secSamples += n
                secEnergy += energy
                secPeakDb = maxOf(secPeakDb, levelDb)
                source = input.label
                val t0 = System.nanoTime()
                stream.acceptWaveform(samples, RATE)
                var decoded = false
                while (recognizer.isReady(stream)) {
                    recognizer.decode(stream)
                    decoded = true
                }
                val result = recognizer.getResult(stream)
                val endpoint = recognizer.isEndpoint(stream)
                val compute = (System.nanoTime() - t0) / 1e9
                asrComputeSeconds += compute
                asrAudioSeconds += n.toDouble() / RATE
                secCompute += compute
                if (secSamples >= RATE) {
                    Trace.event("audio", "audio_s" to audioS, "source" to input.label,
                        "mean_db" to 10 * Math.log10(secEnergy / secSamples + 1e-9), "peak_db" to secPeakDb,
                        "asr_rtf" to secCompute * RATE / secSamples, "silenced" to silenced)
                    secSamples = 0
                    secEnergy = 0.0
                    secPeakDb = -90.0
                    secCompute = 0.0
                }
                val nowMs = SystemClock.elapsedRealtime()
                if (nowMs - lastSystem >= 5000) {
                    lastSystem = nowMs
                    Trace.system("listening")
                }
                if (endpoint) {
                    append.collect(result.tokens, result.timestamps, streamStart, decoded, final = true, reason = "silence", pause = true)
                    Trace.event("asr_endpoint", "audio_s" to audioS, "text" to result.text.trim())
                    restart()
                } else {
                    append.collect(result.tokens, result.timestamps, streamStart, decoded)
                }
                append.tick()
            }
            stream.inputFinished()
            while (recognizer.isReady(stream)) recognizer.decode(stream)
            val r = recognizer.getResult(stream)
            append.collect(r.tokens, r.timestamps, streamStart, true, final = true, reason = "pause pressed")
        } finally {
            input.close()
            silenced = false
            levelDb = -90.0
            source = ""
            stream.release()
            listener.onStatus("Пауза")
        }
        // The rest of what was heard gets its last translation; the worker goes on after the screen paused.
        Thread({ append.finish("pause pressed") }, "append-finish").start()
    }

    private fun writeLog(card: Card) {
        val line = JSONObject().apply {
            put("card", card.id)
            put("source", card.source)
            put("he", card.hebrewText())
            put("ru", card.russianText())
            put("reason", card.reason)
            put("start_audio_s", card.start)
            put("end_audio_s", card.words.lastOrNull()?.end ?: JSONObject.NULL)
            put("asr_rtf", if (asrAudioSeconds > 0) asrComputeSeconds / asrAudioSeconds else JSONObject.NULL)
            put("settings", JSONObject(LiveSettings.snapshot()))
        }
        synchronized(this) {
            log?.apply {
                write(line.toString())
                write("\n")
                flush()
            }
        }
    }

    companion object {
        const val RATE = 16000
        private const val TAG = "HebrewLive"
    }
}

/** 16 kHz mono 16-bit audio: the microphone or, during a call, the call via Shizuku. */
interface AudioInput {
    val label: String
    val silenced: Boolean
    /** Fills `out` with up to 100 ms of samples; -1 when the input has ended. */
    fun read(out: ShortArray): Int
    fun close()
}

@SuppressLint("MissingPermission")
class MicInput(private val audioManager: AudioManager) : AudioInput {
    private val record = AudioRecord(
        MediaRecorder.AudioSource.VOICE_RECOGNITION, LiveEngine.RATE,
        AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
        maxOf(AudioRecord.getMinBufferSize(LiveEngine.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), LiveEngine.RATE * 2),
    )
    val ok = record.state == AudioRecord.STATE_INITIALIZED
    private val session = record.audioSessionId
    @Volatile override var silenced = false
        private set
    private val watcher = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
            configs.firstOrNull { it.clientAudioSessionId == session }?.let { silenced = it.isClientSilenced }
        }
    }

    init {
        if (ok) {
            audioManager.registerAudioRecordingCallback(watcher, null)
            record.startRecording()
            silenced = audioManager.activeRecordingConfigurations.firstOrNull { it.clientAudioSessionId == session }?.isClientSilenced == true
        } else {
            record.release()
        }
    }

    override val label = "микрофон"

    override fun read(out: ShortArray): Int = record.read(out, 0, out.size).let { if (it < 0) 0 else it }

    private var closed = false

    override fun close() {
        if (!ok || closed) return
        closed = true
        audioManager.unregisterAudioRecordingCallback(watcher)
        try {
            record.stop()
        } catch (_: Throwable) {
        }
        record.release()
    }
}

/** 16-bit mono WAV of the session, for checking recognition later. */
class WavWriter(private val file: File, private val rate: Int) {
    private val out = java.io.RandomAccessFile(file, "rw").apply {
        setLength(0)
        write(ByteArray(44))
    }
    private var bytes = 0L
    private val buffer = java.nio.ByteBuffer.allocate(RATE_CHUNK * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN)

    @Synchronized
    fun write(samples: ShortArray, n: Int) {
        buffer.clear()
        for (i in 0 until n) buffer.putShort(samples[i])
        out.write(buffer.array(), 0, n * 2)
        bytes += n * 2
    }

    @Synchronized
    fun close() {
        val h = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()).putInt((36 + bytes).toInt()).put("WAVE".toByteArray())
        h.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2)
        h.putShort(2).putShort(16).put("data".toByteArray()).putInt(bytes.toInt())
        out.seek(0)
        out.write(h.array())
        out.close()
    }

    companion object {
        private const val RATE_CHUNK = 16000
    }
}
