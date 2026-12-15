package com.markin.hebrewlive

import android.annotation.SuppressLint
import android.content.res.AssetManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import com.k2fsa.sherpa.onnx.EndpointConfig
import com.k2fsa.sherpa.onnx.EndpointRule
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import org.json.JSONObject
import java.io.File
import com.markin.hebrewlive.live.AppendLive
import com.markin.hebrewlive.live.Card
import com.markin.hebrewlive.live.ClauseMt
import com.markin.hebrewlive.live.ForeignWatch
import com.markin.hebrewlive.live.Genders
import com.markin.hebrewlive.live.Lexicon
import com.markin.hebrewlive.live.LiveSettings
import com.markin.hebrewlive.live.MicGain
import com.markin.hebrewlive.live.RawModel


/**
 * Microphone or call -> sherpa-onnx zipformer2 (ivrit.ai, CPU) -> words -> [AppendLive] -> Bergamot (Firefox's translator, CPU).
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
        fun onPartial(text: String?) {}
        /** The input of the session now: the microphone or the call stream (label), or null when none is open. */
        fun onInput(label: String?) {}
        /** Every card of session `name` got its last translation and final pass: nothing will change any more. */
        fun onSessionDone(name: String) {}
    }

    /** What a session listens to: the microphone (a talk nearby) or the other side of a phone call (via the app's shell process). */
    enum class Mode { MIC, CALL }

    /** Built on first use for the pause on the control panel; built again at a start after the pause was changed. */
    private var recognizerPause = 0.0
    private var builtRecognizer: OnlineRecognizer? = null
    private val recognizer: OnlineRecognizer
        get() = synchronized(this) {
            builtRecognizer ?: OnlineRecognizer(assets, recognizerConfig(LiveSettings.pause)).also {
                builtRecognizer = it
                recognizerPause = LiveSettings.pause
            }
        }
    @Volatile private var translator: BergamotEngine? = null

    /** The other side's English recognizer (0.25.0): its pack, set by the app; null or not downloaded: Hebrew only. */
    @Volatile var enPack: VoskPack? = null
    private var builtEnglish: OnlineRecognizer? = null

    /**
     * The recognizer for the other side's language now ([LiveSettings.otherLang]) and the language it hears: English
     * when its pack is here, else Hebrew.
     */
    private fun recognizerFor(lang: String): Pair<OnlineRecognizer, String> {
        if (lang == "en") {
            val pack = enPack
            if (pack != null && pack.isReady()) synchronized(this) {
                val r = builtEnglish ?: runCatching { OnlineRecognizer(null, englishConfig(pack, LiveSettings.pause)) }
                    .onFailure { Trace.error("recognizer_en", it) }.getOrNull()?.also { builtEnglish = it }
                if (r != null) return r to "en"
            }
        }
        return recognizer to "he"
    }

    private fun englishConfig(pack: VoskPack, pause: Double) = OnlineRecognizerConfig(
        featConfig = FeatureConfig(sampleRate = RATE, featureDim = 80, dither = 0f),
        modelConfig = OnlineModelConfig(
            transducer = OnlineTransducerModelConfig(
                encoder = pack.file(pack.spec.encoder).path,
                decoder = pack.file(pack.spec.decoder).path,
                joiner = pack.file(pack.spec.joiner).path,
            ),
            tokens = pack.file("tokens.txt").path,
            numThreads = 2,
            provider = "cpu",
        ),
        endpointConfig = EndpointConfig(
            rule1 = EndpointRule(false, 1000f, 0f),
            rule2 = EndpointRule(true, pause.toFloat(), 0f),
            rule3 = EndpointRule(false, 0f, 30f),
        ),
        enableEndpoint = true,
        decodingMethod = "greedy_search",
    )

    /** The language the other side's recognizer hears now: "he", or "en" (0.25.0). */
    @Volatile var hearing = "he"
        private set

    /** Words of Hebrew, English and Russian (assets/lex): what tells English and Russian from Hebrew. */
    val lexicon: Lexicon by lazy {
        try {
            Lexicon(listOf("he", "en", "ru").associate { lang ->
                Lexicon.parse(lang, assets.open("lex/$lang.txt").bufferedReader().use { it.readText() })
            })
        } catch (e: Exception) {
            Trace.error("lexicon", e)
            Lexicon.EMPTY
        }
    }

    /** The English/Russian recognizer of the language pack, null while it is not loaded. */
    @Volatile var foreignAsr: ForeignAsr? = null
    @Volatile private var watch: ForeignWatch? = null

    /** Held through each model call, so a translator is swapped (and the old one closed) only between calls. */
    private val callLock = Any()

    /** The model as [ClauseMt] sees it: the translator attached now, or none. */
    private val model = object : RawModel {
        @Volatile private var info: Map<String, Any?> = mapOf("stop" to "error")

        override fun chunk(text: String, forced: String, close: Boolean, upto: Int?, from: String, to: String): String? =
            call(text, forced, close, upto, from, to, final = false)

        /** The final pass: the same model as the drafts (0.32.2, Igor 11.12: «убери big»). */
        override fun finalChunk(text: String, forced: String, close: Boolean, upto: Int?, from: String, to: String): String? =
            call(text, forced, close, upto, from, to, final = true)

        private fun call(text: String, forced: String, close: Boolean, upto: Int?, from: String, to: String, final: Boolean): String? {
            awaitTranslator()
            return synchronized(callLock) {
                val t = translator ?: return@synchronized null
                val out = t.chunk(text, forced, close, upto, from, to, final)
                val s = t.lastStats
                lastStats = s
                speed.add(t.modelName, s)
                info = mapOf("stop" to s.stop, "tokens" to s.tokens, "gen_ms" to s.genMs, "model" to t.modelName) + t.info(final)
                out
            }
        }

        override fun lastCallInfo(): Map<String, Any?> = info
    }

    /**
     * The translator is being loaded for a session that has begun (0.19.0: models are loaded for a task): a call waits
     * for it up to [LOAD_WAIT_MS] instead of failing at once.
     */
    @Volatile var translatorLoading = false

    private fun awaitTranslator() {
        val until = SystemClock.elapsedRealtime() + LOAD_WAIT_MS
        while (translator == null && translatorLoading && SystemClock.elapsedRealtime() < until) Thread.sleep(50)
    }

    /** Speed of the model calls since the session began (0.19.0): the live screen's counter and the call's history. */
    val speed = SpeedMeter()

    /** Stats of the last model call, for the screen. */
    @Volatile var lastStats: MtStats? = null
        private set

    @Volatile private var live: AppendLive? = null
    val lags: List<Double> get() = live?.lagSnapshot() ?: emptyList()

    @Volatile private var recording = false
    /**
     * The session the audio loop belongs to. A loop stuck in a read when its session stopped (the call's audio stops
     * coming when the call ends, Pixel 29.11) must not go on into the next session: two loops opening the call's audio
     * in turn closed each other's stream every second, and the second call heard nothing.
     */
    @Volatile private var generation = 0
    /** The call's audio the loop reads now: stop() closes it, so a read waiting for audio that no longer comes returns. */
    @Volatile private var callInput: CallStream? = null
    private var audioThread: Thread? = null
    @Volatile var mode = Mode.MIC
        private set
    /** Every 100 ms block of the session's audio as heard (the call recording takes it); on the audio thread. */
    @Volatile var tap: ((ShortArray, Int) -> Unit)? = null
    /** False: «Пауза перевода», the audio still goes to [tap] but not to the recognizer. */
    @Volatile var translating = true
    /** Keep a WAV of every session's input for the journal. */
    @Volatile var keepWav = true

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
    fun attachTranslator(t: BergamotEngine?): BergamotEngine? {
        val old = synchronized(callLock) {
            val old = translator
            translator = t
            Trace.event("translator", "model" to t?.modelName, "info" to t?.info())
            old
        }
        if (old != null && old !== t) live?.forgetContext()
        return old
    }

    val isRecording: Boolean get() = recording

    /** The Hebrew recognizer is in memory now. */
    val recognizerLoaded: Boolean get() = synchronized(this) { builtRecognizer != null }

    fun warmUpRecognizer(): Long {
        val t0 = SystemClock.elapsedRealtime()
        recognizer.hashCode()
        return SystemClock.elapsedRealtime() - t0
    }

    private fun newLive(): AppendLive {
        val mt = ClauseMt(model) { fields ->
            val ev = fields["ev"] as String
            Trace.event(ev, *fields.filterKeys { it != "ev" }.map { it.key to it.value }.toTypedArray())
        }
        // a call: the other side speaks to me, its gender holds for the call (Igor 06.12); the microphone: anyone
        mt.genders = { if (mode == Mode.CALL) Genders(LiveSettings.otherGender(), LiveSettings.me, oneToOne = true) else Genders() }
        mt.onSpeaker = { g ->
            if (mode == Mode.CALL && LiveSettings.otherHeard.isEmpty()) {
                LiveSettings.otherHeard = g
                Trace.event("gender_heard", "side" to "other", "gender" to g, "audio_s" to audioS)
            }
        }
        return AppendLive(mt, object : AppendLive.Listener {
            override fun onCard(card: Card) {
                listener.onCard(card)
                if (card.closed) writeLog(card)
            }

            override fun trace(event: String, fields: Map<String, Any?>) {
                Trace.event(event, *(fields + ("audio_s" to audioS)).map { it.key to it.value }.toTypedArray())
            }

            override fun onPartial(text: String?) = listener.onPartial(text)
        }, now = { SystemClock.elapsedRealtimeNanos() / 1e9 })
    }

    /** A translator for whole sentences away from the live screen (the call history's second pass). */
    fun sentenceMt(): ClauseMt = ClauseMt(model) { fields ->
        val ev = fields["ev"] as String
        Trace.event("offline_$ev", *fields.filterKeys { it != "ev" }.map { it.key to it.value }.toTypedArray())
    }

    /** One phrase of a recording: Hebrew and where it is, in seconds. */
    class Phrase(val start: Double, val end: Double, val text: String)

    /**
     * The phrases of 16 kHz mono `samples` (a call recording's side), each ended by a pause as on the live screen.
     * Only while no session is running: it uses the same recognizer.
     */
    fun transcribe(samples: ShortArray, cancelled: () -> Boolean): List<Phrase> {
        check(!recording) { "a session is running" }
        val stream = recognizer.createStream("")
        val out = mutableListOf<Phrase>()
        var streamStart = 0.0
        val block = RATE / 10
        var at = 0
        try {
            while (at < samples.size && !cancelled()) {
                val n = minOf(block, samples.size - at)
                stream.acceptWaveform(FloatArray(n) { samples[at + it] / 32768f }, RATE)
                at += n
                while (recognizer.isReady(stream)) recognizer.decode(stream)
                if (recognizer.isEndpoint(stream) || at >= samples.size) {
                    if (at >= samples.size) {
                        stream.inputFinished()
                        while (recognizer.isReady(stream)) recognizer.decode(stream)
                    }
                    val r = recognizer.getResult(stream)
                    val text = r.text.trim()
                    if (text.isNotEmpty()) {
                        val first = r.timestamps.firstOrNull()?.toDouble() ?: 0.0
                        val last = r.timestamps.lastOrNull()?.toDouble() ?: 0.0
                        out += Phrase(streamStart + first, streamStart + last + .3, text)
                    }
                    recognizer.reset(stream)
                    streamStart = at.toDouble() / RATE
                }
            }
        } finally {
            stream.release()
        }
        return out
    }

    @SuppressLint("MissingPermission")
    fun start(mode: Mode = Mode.MIC, name: String? = null) {
        if (recording) return
        this.mode = mode
        sim = Sim.on
        LiveSettings.other = "f"; LiveSettings.otherHeard = ""   // a new call: a woman until switched (0.24.6, Igor 06.12)
        translating = true
        val gen = ++generation
        recording = true
        sessionsDir.mkdirs()
        synchronized(this) {
            if (builtRecognizer != null && recognizerPause != LiveSettings.pause) {
                builtRecognizer?.release()
                builtRecognizer = null
                Trace.event("recognizer_rebuilt", "pause" to LiveSettings.pause)
            }
        }
        val name = name ?: java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date())
        log = File(sessionsDir, "$name.jsonl").bufferedWriter()
        wav = if (keepWav) WavWriter(File(sessionsDir, "$name.wav"), RATE) else null
        sessionName = name
        live?.shutdown()
        watch?.shutdown()
        live = newLive().also { a ->
            watch = ForeignWatch(a, lexicon, { foreignAsr?.let { asr -> { samples: FloatArray -> asr.recognize(samples) } } },
                trace = { ev, fields -> Trace.event(ev, *(fields + ("audio_s" to audioS)).map { it.key to it.value }.toTypedArray()) })
        }
        Trace.event("session_start", "session" to name, "wav" to wav?.let { "$name.wav" }, "mode" to mode.name,
            "model" to translator?.modelName, "translator_info" to translator?.info(),
            "audio_mode" to audioManager.mode, "call_access" to callAudio?.state()?.name,
            "config" to mapOf(
                "rate" to RATE, "asr_threads" to 2, "screen" to "append-only (desktop append_live)",
                "pause_join_s" to AppendLive.PAUSE_JOIN, "settings" to LiveSettings.snapshot(),
                "endpoint" to "silence ${LiveSettings.pause} s after speech; phrase 30 s",
                "foreign" to (foreignAsr != null), "lexicon" to !lexicon.empty,
            ))
        Trace.system("session_start")
        audioThread = Thread({ audioLoop(gen) }, "asr").apply { start() }
    }

    fun stop() {
        if (!recording && audioThread == null) return
        recording = false
        callInput?.close()
        audioThread?.join(3000)
        if (audioThread?.isAlive == true) Trace.event("audio_thread_stuck", "session" to sessionName)
        audioThread = null
        Trace.event("session_stop", "session" to sessionName, "audio_s" to samplesTotal.toDouble() / RATE,
            "asr_rtf" to if (asrAudioSeconds > 0) asrComputeSeconds / asrAudioSeconds else null)
        wav?.close()
        wav = null
    }

    private fun recognizerConfig(pause: Double) = OnlineRecognizerConfig(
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
            // the word pieces of the model's bpe.model (ivrit-ai ee769a2), so terms typed in Hebrew become hotwords
            modelingUnit = "bpe",
            bpeVocab = "hotwords/bpe.vocab",
        ),
        endpointConfig = EndpointConfig(
            // The endpoint is the desktop's pause: 0.8 s of silence after speech. Sentences are no longer cut by
            // length (cards close at a sentence end), so the 8 s rule of 0.5.0 is off; 30 s bounds a stream.
            rule1 = EndpointRule(false, 1000f, 0f),
            rule2 = EndpointRule(true, pause.toFloat(), 0f),
            rule3 = EndpointRule(false, 0f, 30f),
        ),
        enableEndpoint = true,
        // 0.35.0: beam search over 4 paths with the meeting's terms (LiveSettings.terms) as hotwords; on the meetup of
        // 14.12, +25 % compute on 2 threads, the same WER and 110 terms right of 135 against 101 (asr-candidates.md).
        // blank_penalty stays 0: 0.5-2.0 cut lost words but added more inserted ones (WER 32.8-38.5 %).
        decodingMethod = "modified_beam_search",
        maxActivePaths = 4,
        hotwordsScore = 1.5f,
    )

    private fun traceTerms(terms: String) =
        Trace.event("asr_terms", "count" to if (terms.isEmpty()) 0 else terms.count { it == '/' } + 1, "audio_s" to audioS)

    private fun openMic(): AudioInput? = MicInput(audioManager).takeIf { it.ok } ?: run {
        listener.onStatus("Микрофон недоступен")
        null
    }

    /** The other side of the call via the app's shell process; null (and the status says why) while it cannot be opened. */
    private fun openCall(): AudioInput? {
        // «Пробный звонок» (0.26.0): the other side is a file
        if (sim) return Sim.input()
        val calls = callAudio
        if (calls == null || calls.state() == CallAudio.State.NOT_PAIRED) {
            listener.onStatus("Звук звонка не настроен: свяжи Hebrew Live с отладкой по Wi-Fi")
            return null
        }
        val call = calls.open()
        if (call == null) {
            listener.onStatus("Звук звонка не открылся: ${calls.lastError}")
            Trace.event("input", "source" to "call", "reason" to "call audio failed", "error" to calls.lastError, "audio_s" to audioS)
        }
        return call
    }

    private fun open(): AudioInput? = if (mode == Mode.CALL) openCall() else openMic()

    private var sessionName = ""
    /** This session is «Пробный звонок» (0.26.0): its other side is [Sim.input], never the call's audio. */
    @Volatile private var sim = false
    /** Samples written to the session WAV so far: the audio clock of every event. */
    @Volatile private var samplesTotal = 0L
    private val audioS: Double get() = samplesTotal.toDouble() / RATE

    private fun traceInput(input: AudioInput, reason: String, error: String? = null) {
        Trace.event("input", "source" to input.label, "reason" to reason, "audio_s" to audioS,
            "audio_mode" to audioManager.mode, "call_access" to callAudio?.state()?.name,
            "silenced" to input.silenced, "error" to error)
    }


    private fun audioLoop(gen: Int) {
        samplesTotal = 0L
        val append = live ?: return
        /** This loop's session still runs. */
        fun running() = recording && generation == gen
        fun opened(): AudioInput? = open()?.also { if (it is CallStream) callInput = it }
        var input: AudioInput? = null
        // a call's audio may take a moment (or the shell process a restart): try again every 2 s while the session runs
        while (running()) {
            input = opened()
            if (input != null || mode == Mode.MIC) break
            Thread.sleep(2000)
        }
        if (input == null) {
            if (generation == gen) recording = false
            listener.onInput(null)
            Thread({ append.finish("no input") ; listener.onSessionDone(sessionName) }, "append-finish").start()
            return
        }
        var (recognizer, heard) = recognizerFor(LiveSettings.otherLang)
        hearing = heard
        append.srcLang = heard
        /** The hotwords of the stream now: the meeting's terms for Hebrew, none for English (greedy, no word pieces). */
        fun hotwordsFor(lang: String) = if (lang == "he") LiveSettings.hotwords() else ""
        var streamTerms = hotwordsFor(heard)
        var stream = recognizer.createStream(streamTerms)
        traceTerms(streamTerms)
        /** +20 dB with a limiter on the microphone (0.35.0); kept for the session, so its gain goes on between chunks. */
        val gain = MicGain()
        /** The language asked for when this stream began: a switch during the call starts a new stream. */
        var asked = LiveSettings.otherLang
        Trace.event("recognizer_lang", "asked" to asked, "hearing" to heard, "audio_s" to audioS)
        /** Audio seconds where the stream began (it restarts at every endpoint). */
        var streamStart = 0.0
        val chunk = ShortArray(RATE / 10)
        var wasSilenced = false
        listener.onStatus("Слушаю ${input.label}")
        listener.onInput(input.label)
        traceInput(input, "start")
        append.setSource(input.label)
        var paused = false
        // Per-second audio summary for the journal.
        var secSamples = 0
        var secEnergy = 0.0
        var secPeakDb = -90.0
        var secCompute = 0.0
        var lastSystem = SystemClock.elapsedRealtime()
        fun restart() {
            val terms = hotwordsFor(hearing)
            if (terms != streamTerms) {
                // terms changed during the session: the next phrase gets a stream with them
                stream.release()
                stream = recognizer.createStream(terms)
                streamTerms = terms
                traceTerms(terms)
            } else recognizer.reset(stream)
            streamStart = audioS
            append.streamReset()
        }
        try {
            while (running()) {
                val n = input!!.read(chunk)
                if (n < 0) {
                    // The stream ended (the shell process stopped): open it again while the session runs.
                    input.close()
                    Trace.event("input_ended", "source" to input.label, "audio_s" to audioS)
                    listener.onStatus("Звук прервался, открываю снова")
                    listener.onInput(null)
                    var again: AudioInput? = null
                    while (running() && again == null) {
                        Thread.sleep(1000)
                        again = opened()
                    }
                    input = again ?: break
                    traceInput(input, "stream reopened")
                    listener.onInput(input.label)
                    listener.onStatus("Слушаю ${input.label}")
                    continue
                }
                silenced = input.silenced
                if (silenced != wasSilenced) {
                    wasSilenced = silenced
                    Trace.event("silenced", "value" to silenced, "source" to input.label, "audio_s" to audioS, "audio_mode" to audioManager.mode)
                    if (input is MicInput) listener.onStatus(
                        if (silenced) "⚠ Микрофон забрало другое приложение. Распознавание слышит тишину."
                        else "Слушаю ${input.label}"
                    )
                }
                if (n == 0) {
                    append.tick()
                    continue
                }
                wav?.write(chunk, n)
                tap?.invoke(chunk, n)
                // the language check tells Russian and English from Hebrew: an English call has no Hebrew to check
                watch?.feed(chunk, n, translating && hearing == "he")
                samplesTotal += n
                append.setClock(audioS)
                if (!translating) {
                    if (!paused) {
                        // «Пауза перевода»: what was heard gets its last call, then the recognizer hears nothing
                        paused = true
                        val r = recognizer.getResult(stream)
                        append.collect(r.tokens, r.timestamps, streamStart, false, final = true, reason = "paused")
                        Trace.event("translation_paused", "audio_s" to audioS)
                    }
                    append.tick()
                    continue
                }
                if (paused) {
                    paused = false
                    restart()
                    Trace.event("translation_resumed", "audio_s" to audioS)
                }
                if (LiveSettings.otherLang != asked) {
                    // the language switched during the call (0.25.0): what was heard closes, the new recognizer goes on
                    asked = LiveSettings.otherLang
                    val r = recognizer.getResult(stream)
                    append.collect(r.tokens, r.timestamps, streamStart, true, final = true, reason = "language")
                    stream.release()
                    val next = recognizerFor(asked)
                    recognizer = next.first
                    hearing = next.second
                    append.srcLang = hearing
                    streamTerms = hotwordsFor(hearing)
                    stream = recognizer.createStream(streamTerms)
                    streamStart = audioS
                    append.streamReset()
                    Trace.event("recognizer_lang", "asked" to asked, "hearing" to hearing, "audio_s" to audioS)
                }
                val samples = FloatArray(n) { chunk[it] / 32768f }
                var energy = 0.0
                for (v in samples) energy += v * v
                levelDb = 10 * Math.log10(energy / n + 1e-9)
                secSamples += n
                secEnergy += energy
                secPeakDb = maxOf(secPeakDb, levelDb)
                source = input.label
                // the level above is what the microphone heard; the recognizer hears it louder
                if (mode == Mode.MIC && LiveSettings.micGain) gain.process(samples)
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
            append.collect(r.tokens, r.timestamps, streamStart, true, final = true, reason = "stopped")
        } finally {
            input?.close()
            if (callInput === input) callInput = null
            stream.release()
            if (generation == gen) {   // a loop that outlived its session leaves the next one's screen alone
                listener.onInput(null)
                silenced = false
                levelDb = -90.0
                source = ""
                listener.onStatus("Пауза")
            }
        }
        // The rest of what was heard gets its last translation and final pass; the worker goes on after the stop.
        val name = sessionName
        val check = watch
        Thread({
            check?.finish(8_000)   // the last phrases' language first
            append.finish("stopped")
            listener.onSessionDone(name)
        }, "append-finish").start()
    }

    /** The owner's choice of a card's language on the live screen: "he", "ru" or "en". */
    fun setLanguage(cardId: Int, lang: String) {
        val w = watch
        if (w == null) {
            Trace.event("language_set_failed", "card" to cardId, "lang" to lang, "reason" to "no session")
            return
        }
        w.setLanguage(cardId, lang)
    }

    private fun writeLog(card: Card) {
        val line = JSONObject().apply {
            put("card", card.id)
            put("source", card.source)
            put("lang", card.lang)
            if (card.speech.isNotEmpty()) put("foreign", card.foreignText())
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
        /** How long a model call waits for a translator still loading (a call's start: about 2 s on the Pixel). */
        const val LOAD_WAIT_MS = 30_000L
    }
}

/** 16 kHz mono 16-bit audio: the microphone or, during a call, the call via the app's shell process. */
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
