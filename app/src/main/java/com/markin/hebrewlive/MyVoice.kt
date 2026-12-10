package com.markin.hebrewlive

import android.os.SystemClock
import com.k2fsa.sherpa.onnx.EndpointConfig
import com.k2fsa.sherpa.onnx.EndpointRule
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.markin.hebrewlive.live.LiveSettings
import com.markin.hebrewlive.live.MyText
import java.util.concurrent.Executors

/**
 * My Russian speech, in Hebrew, into the call (0.22, Igor 06.12: «Я говорю на русском -> моментальный перевод на иврит
 * и озвучка через TTS на иврите собеседнику. Мой голос оригинальный не слышит человек!»).
 *
 * The call goes through the app ([CallVoice.redirect], loudspeaker: the only output heard on the Pixel 06.12): the
 * other side hears only what the app plays into the call. My microphone ([CallAudio.openMine]) → Vosk small Russian
 * ([VoskPack]) → Bergamot ru→en→he, said to a man or a woman ([LiveEngine.translateMine]) → the phone's Hebrew voice
 * into the call ([CallVoice.toCall]).
 *
 * Modes: [Mode.OFF], the call as usual (the other side hears my own voice); [Mode.HOLD] while «Сказать» is on (10.12,
 * Igor: tap or hold, a second tap or the release ends it), only what is said while it is on goes out, after the
 * recognizer's last word. «Перевожу» (every phrase after a pause) is gone (Igor 10.12: «Удали совсем»).
 */
class MyVoice(
    private val voice: CallVoice,
    private val calls: CallAudio,
    private val engine: LiveEngine,
    private val pack: VoskPack,
    private val listener: Listener,
    /** BlueTTS (0.23): my own voice or one of its men, when [voiceName] is «blue:…» and its models are on the phone. */
    private val blue: com.markin.hebrewlive.blue.BlueVoice? = null,
) {
    enum class Mode { OFF, HOLD }

    /** One phrase of mine: as heard, in Hebrew (null while translating), and what became of it. */
    data class Line(val id: Int, val ru: String, val he: String?, val status: String)

    interface Listener {
        fun onMode(mode: Mode, line: String)
        fun onLine(line: Line)
        fun onPartial(text: String?)
        /**
         * A phrase said while «Сказать» was on is over (10.12): it went into the call (`ok`), or there was nothing to
         * say, or it failed. The button waits for this before it lets the other side be heard again.
         */
        fun onDone(ok: Boolean, why: String) {}
    }

    @Volatile var mode = Mode.OFF
        private set
    /** The «Рация» button is held now. */
    @Volatile var held = false
    /** When a phrase last ended in the recognizer (elapsedRealtime): «Сказать» knows a release was heard. */
    @Volatile var lastHeardAt = 0L
    /**
     * Until when (elapsedRealtime) the microphone is not listened to after a press that stopped the Russian said to me
     * (0.25.0): 06.12 18:47 its «в вашем сервисе» was heard at −19…−34 dB, louder than my own voice (−30…−37 dB).
     */
    @Volatile var echoUntil = 0L
    /** When «Рация» was last pressed: the journal's «my_voice_press_db», the first [PRESS_LOG_MS] of the microphone. */
    @Volatile private var pressAt = 0L
    @Volatile private var pressEcho = false

    /** «Рация» is pressed; `stopped`: the phone was saying something to me then. */
    fun pressed(stopped: Boolean) {
        val now = SystemClock.elapsedRealtime()
        echoUntil = if (stopped) now + ECHO_MS else 0L
        pressEcho = stopped
        pressAt = now
    }
    /** True while the phone speaks to me (the other side in Russian): my microphone is not listened to then. */
    @Volatile var quiet: () -> Boolean = { false }
    /**
     * My microphone is off (0.24.5, Igor 06.12 «вкл/выкл микрофон»): nothing is heard, recognized or sent into the call.
     */
    @Volatile var muted = false
    /** Every block of my microphone as read (0.24.4: the call's recording of my side). */
    @Volatile var onMic: ((ShortArray, Int) -> Unit)? = null
    /** The Hebrew voice for the other side: BlueTTS's «blue:…» or the phone's ([CallVoice.voices]); empty: the phone's first. */
    @Volatile var voiceName = ""
    /** The phone's English voice for an English call (0.25.0); empty: the phone's first US one. */
    @Volatile var enVoice = ""

    private var recognizer: OnlineRecognizer? = null
    @Volatile private var input: AudioInput? = null
    @Volatile private var loop: Thread? = null
    @Volatile private var generation = 0
    private val speaker = Executors.newSingleThreadExecutor { Thread(it, "my-voice-speak") }
    private val ids = java.util.concurrent.atomic.AtomicInteger(1)

    /** Sets the mode; not on the main thread (the redirect and the recognizer take up to two seconds). */
    @Synchronized
    fun set(want: Mode) {
        if (want == mode) return
        Trace.event("my_voice_mode", "from" to mode.name, "to" to want.name)
        if (want == Mode.OFF) {
            stopLocked("выключено")
            return
        }
        val why = startLocked()
        if (why != null) {
            Trace.event("my_voice_failed", "why" to why)
            stopLocked(why)
            return
        }
        mode = want
        listener.onMode(want, line(want))
        if (!introduced) {
            introduced = true
            if (LiveSettings.english) speak(INTRO_RU, INTRO_EN) else speak(INTRO_RU, intro(LiveSettings.me))
        }
    }

    /**
     * The warning once a call, at the first switch to «Перевожу» or «Рация» (Igor 06.12: «здороваюсь сам, потом говорю
     * рега и надо воспроизвести что-то типа заготовки, очень коротко»).
     */
    @Volatile private var introduced = false

    /**
     * Loads the Russian recognizer ahead (10.12): at the call's start, so the first «Сказать» waits only for the
     * call's sound to switch (about 1.8 s), not for the recognizer too.
     */
    @Synchronized
    fun warm() {
        if (recognizer != null || !pack.isReady()) return
        val t0 = System.nanoTime()
        runCatching { recognizer = OnlineRecognizer(null, config()) }.onFailure { Trace.error("my_voice_warm", it) }
        Trace.event("my_voice_warm", "ms" to (System.nanoTime() - t0) / 1_000_000, "ok" to (recognizer != null))
    }

    /** A new call: its first switch says [INTRO] again. */
    fun newCall() {
        introduced = false
    }

    /** Says a ready Hebrew phrase into the call, in turn after the others. */
    private fun speak(ru: String, he: String) {
        val id = ids.getAndIncrement()
        listener.onLine(Line(id, ru, he, "говорю…"))
        speaker.execute {
            val (name, out) = when {
                mode == Mode.OFF -> voiceName to "звонок уже не через приложение"
                muted -> voiceName to "микрофон выключен"
                else -> if (LiveSettings.english) toCallEnglish(he) else toCall(he, LiveSettings.otherGender())
            }
            val ok = out.contains("; ok: ")
            listener.onLine(Line(id, ru, he, if (ok) "сказано" else "не сказано: ${out.substringAfter("; ")}"))
            Trace.event("my_voice_said", "ru" to ru, "he" to he, "voice" to name, "result" to out, "ready" to true)
        }
    }

    /**
     * Speaks `he` into the call in the chosen voice: BlueTTS for «blue:…» when its models are here (`other`, the other
     * side's gender, picks the Hebrew forms of «you»), else the phone's own; when BlueTTS fails, the phone's voice says
     * the phrase, so it is not lost. Returns the voice used and the result («…; ok: …» when it went into the call).
     */
    /** Speaks `en` into the call in the phone's English voice (0.25.0); BlueTTS is Hebrew here. */
    private fun toCallEnglish(en: String): Pair<String, String> {
        val all = voice.voices("en").filter { !it.isNetworkConnectionRequired && it.locale.country == "US" }
        val name = enVoice.takeIf { n -> all.any { it.name == n } }
            ?: CallVoice.EN_MALE.firstOrNull { n -> all.any { it.name == n } } ?: all.firstOrNull()?.name
            ?: return "" to "нет английского голоса на телефоне"
        return name to voice.toCall(en, name, 0)
    }

    private fun toCall(he: String, other: String?): Pair<String, String> {
        val chosen = voiceName
        val b = blue
        if (chosen.startsWith("blue:") && b != null && b.isReady()) {
            val out = b.toCall(he, chosen, other)
            if (!out.startsWith("BlueTTS:")) return chosen to out
            Trace.event("my_voice_blue_failed", "voice" to chosen, "result" to out)
        }
        val name = chosen.takeIf { n -> voice.voices("he").any { it.name == n } } ?: voice.voices("he").first().name
        return name to voice.toCall(he, name, 0)
    }

    /** The modes are not explained under the buttons any more (0.24.1, Igor 06.12: the screen is overloaded): only errors show. */
    @Suppress("UNUSED_PARAMETER") private fun line(m: Mode) = ""

    /** Null when everything started, else why not. */
    private fun startLocked(): String? {
        if (!pack.isReady()) return "Сначала скачай распознавание русского в настройках"
        if (!CallWatch.anyCall && !Sim.on) return "Приложение не видит звонка"
        if (engine.attached?.can("ru", "he") != true) return "Нет перевода с русского на иврит: скачай русский и иврит в настройках"
        val ttsStart = System.nanoTime()
        if (!voice.ready) {
            val came = java.util.concurrent.CountDownLatch(1)
            voice.start { came.countDown() }
            came.await(5, java.util.concurrent.TimeUnit.SECONDS)
            if (!voice.ready) return "Голос телефона не запустился: ${voice.line}"
        }
        if (voice.voices("he").isEmpty()) return "В телефоне нет голоса на иврите"
        val ttsMs = (System.nanoTime() - ttsStart) / 1_000_000
        // BlueTTS loads its models (seconds) while the rest starts, so the first phrase is not late
        val b = blue
        val chosen = voiceName
        if (chosen.startsWith("blue:") && b != null && b.isReady()) Thread({ b.warm(chosen) }, "blue-warm").start()
        // The Russian recognizer loads (2.5 s the first time in a process) while the call's sound switches (1.8 s):
        // in the call of 06.12 16:27 they went one after the other, 4.3 s (0.24.2)
        val asrStart = System.nanoTime()
        var asrMs = 0L
        val asr = java.util.concurrent.FutureTask {
            try { recognizer ?: OnlineRecognizer(null, config()).also { recognizer = it } } finally { asrMs = (System.nanoTime() - asrStart) / 1_000_000 }
        }
        Thread(asr, "my-voice-asr").start()
        val r = voice.redirect(true, 1)
        val redirectMs = (System.nanoTime() - asrStart) / 1_000_000
        val rec = try {
            asr.get()
        } catch (e: java.util.concurrent.ExecutionException) {
            Trace.error("my_voice_asr", e.cause ?: e)
            voice.redirect(false)
            return "Распознавание русского не загрузилось: ${(e.cause ?: e).message}"
        }
        Trace.event("my_voice_start_steps", "tts_ms" to ttsMs, "asr_ms" to asrMs, "redirect_ms" to redirectMs,
            "both_ms" to (System.nanoTime() - asrStart) / 1_000_000)
        if (!r.startsWith("вкл") && !r.startsWith("уже вкл")) return "Звонок через приложение не включился: $r"
        val stream: AudioInput = if (Sim.on) Sim.SimMic().takeIf { it.ok } ?: return "Микрофон не открылся (пробный звонок)"
            else calls.openMine() ?: return "Микрофон не открылся: ${calls.lastError}"
        input = stream
        val gen = ++generation
        loop = Thread({ listen(rec, stream, gen) }, "my-voice").also { it.start() }
        return null
    }

    /** The call ended or the owner turned it off. */
    @Synchronized
    fun stop(why: String) {
        if (mode != Mode.OFF || input != null) stopLocked(why)
    }

    private fun stopLocked(why: String) {
        generation++
        mode = Mode.OFF
        held = false
        input?.close()
        input = null
        loop = null
        val r = voice.redirect(false)
        Trace.event("my_voice_stop", "why" to why, "redirect" to r)
        listener.onPartial(null)
        listener.onMode(Mode.OFF, if (why == "выключено") line(Mode.OFF) else why)
    }

    /**
     * Reads my microphone into Vosk. A source that gives no sound for [DEAD_MS] (Pixel 06.12 13:26: VOICE_COMMUNICATION
     * gave only silence in MODE_CALL_REDIRECT, 0.22.0) is closed and the next one of [CallAudio.MINE_SOURCES] opened.
     */
    private fun listen(rec: OnlineRecognizer, first: AudioInput, gen: Int) {
        val current = java.util.concurrent.atomic.AtomicReference(first)
        var input = first
        val chunk = ShortArray(LiveEngine.RATE / 10)
        var stream: OnlineStream = rec.createStream("")
        var wasHeld = false
        var tailUntil = 0L
        var wasQuiet = false
        var heardMs = 0L
        var peakDb = -90.0
        var lastLog = SystemClock.elapsedRealtime()
        var secEnergy = 0.0
        var secSamples = 0
        var secZero = 0
        // the last block with sound in it; the watchdog closes a source that stays silent or stops giving blocks
        val lastSound = java.util.concurrent.atomic.AtomicLong(SystemClock.elapsedRealtime())
        val dead = java.util.concurrent.atomic.AtomicBoolean(false)
        val watchdog = Thread({
            try {
                while (generation == gen) {
                    Thread.sleep(500)
                    val silent = SystemClock.elapsedRealtime() - lastSound.get()
                    if (silent > DEAD_MS && dead.compareAndSet(false, true)) {
                        Trace.event("my_voice_source_dead", "source" to current.get().label, "silent_ms" to silent)
                        current.get().close()
                    }
                }
            } catch (_: InterruptedException) {
            }
        }, "my-voice-watch").also { it.start() }
        val pressDb = mutableListOf<Int>()
        fun finish(reason: String, flush: Boolean) {
            lastHeardAt = SystemClock.elapsedRealtime()
            if (flush) {
                stream.acceptWaveform(FloatArray(LiveEngine.RATE * 3 / 10), LiveEngine.RATE)   // the last word's tail
                stream.inputFinished()
            }
            while (rec.isReady(stream)) rec.decode(stream)
            val text = rec.getResult(stream).text.trim()
            if (flush) {
                stream.release()
                stream = rec.createStream("")
            } else rec.reset(stream)
            listener.onPartial(null)
            // silence long enough to reset the stream is not a phrase
            if (text.isNotEmpty() || reason != "pause")
                Trace.event("my_voice_heard", "reason" to reason, "text" to text, "speech_ms" to heardMs, "peak_db" to peakDb,
                    "source" to input.label)
            heardMs = 0
            peakDb = -90.0
            if (text.isNotEmpty()) say(text, released = reason == "released")
            else if (reason == "released") listener.onDone(false, "ничего не услышал")
        }
        try {
            while (generation == gen) {
                val n = input.read(chunk)
                if (n < 0) {
                    if (!dead.get() || generation != gen) break
                    // the watchdog closed a silent source: the next one
                    val next = (input as? CallStream)?.let { calls.openMine(after = it.source) }
                    Trace.event("my_voice_source", "from" to input.label, "to" to next?.label, "error" to if (next == null) calls.lastError else null)
                    if (next == null) {
                        listener.onMode(mode, "Микрофон не слышно ни через один источник: ${calls.lastError}")
                        break
                    }
                    input = next
                    current.set(next)
                    this.input = next
                    lastSound.set(SystemClock.elapsedRealtime())
                    dead.set(false)
                    continue
                }
                if (n == 0) continue
                if (muted) {
                    // the source gives silence now: it is not dead, and nothing of it is mine
                    lastSound.set(SystemClock.elapsedRealtime())
                    if (wasHeld || heardMs > 0) {
                        wasHeld = false
                        tailUntil = 0L
                        heardMs = 0
                        rec.reset(stream)
                        listener.onPartial(null)
                    }
                    continue
                }
                onMic?.invoke(chunk, n)
                // 0.26.0: a headset that mutes itself gives exact zeros, not quiet: how much of each second
                var zero = true
                for (i in 0 until n) if (chunk[i].toInt() != 0) { zero = false; break }
                if (zero) secZero += n
                var energy = 0.0
                for (i in 0 until n) energy += chunk[i].toDouble() * chunk[i] / (32768.0 * 32768.0)
                secEnergy += energy
                secSamples += n
                val db = 10 * Math.log10(energy / n + 1e-9)
                val now = SystemClock.elapsedRealtime()
                if (db > -85) lastSound.set(now)
                if (now - lastLog >= 1000) {
                    Trace.event("my_voice_audio", "mean_db" to 10 * Math.log10(secEnergy / maxOf(secSamples, 1) + 1e-9),
                        "blocks_ms" to secSamples * 1000L / LiveEngine.RATE, "zero_ms" to secZero * 1000L / LiveEngine.RATE,
                        "mode" to mode.name, "held" to held, "source" to input.label)
                    lastLog = now
                    secZero = 0
                    secEnergy = 0.0
                    secSamples = 0
                }
                val hold = mode == Mode.HOLD
                // the microphone's first moments after a press, block by block: how fast the stopped Russian goes quiet
                if (pressAt > 0) {
                    if (now - pressAt <= PRESS_LOG_MS) pressDb += db.toInt()
                    else {
                        Trace.event("my_voice_press_db", "db" to pressDb.toList(), "block_ms" to n * 1000L / LiveEngine.RATE,
                            "stopped_speech" to pressEcho, "skipped_ms" to if (pressEcho) ECHO_MS else 0L)
                        pressDb.clear()
                        pressAt = 0
                    }
                }
                // the phone speaks Russian to me from the loudspeaker: not my voice, never into the call. In a sim
                // call what goes «into the call» (the intro) plays from the loudspeaker too, so it is not heard even
                // while «Сказать» is on (10.12 12:30:53: the intro came back as «аним добергем»)
                if ((!hold || Sim.playing) && quiet()) {
                    lastSound.set(now)
                    if (!wasQuiet) {
                        wasQuiet = true
                        rec.reset(stream)
                        listener.onPartial(null)
                    }
                    continue
                }
                if (wasQuiet) {
                    wasQuiet = false
                    rec.reset(stream)
                }
                // After the release the microphone is heard TAIL_MS more (0.24.3): the last word ends as the finger
                // lifts («как хорошо меня слы», 06.12 16:48, «слышно» cut), and only then the phrase goes out
                if (hold && !held) {
                    if (wasHeld) {
                        if (tailUntil == 0L) tailUntil = now + TAIL_MS
                        if (now >= tailUntil) {
                            wasHeld = false
                            tailUntil = 0L
                            finish("released", flush = true)
                            continue
                        }
                    } else continue
                } else if (hold) {
                    if (now < echoUntil) continue
                    wasHeld = true
                    tailUntil = 0L
                }
                peakDb = maxOf(peakDb, db)
                heardMs += n * 1000L / LiveEngine.RATE
                stream.acceptWaveform(FloatArray(n) { chunk[it] / 32768f }, LiveEngine.RATE)
                while (rec.isReady(stream)) rec.decode(stream)
                val partial = rec.getResult(stream).text.trim()
                listener.onPartial(partial.ifEmpty { null })
                if (!hold && rec.isEndpoint(stream)) finish("pause", flush = false)
            }
        } catch (e: Throwable) {
            Trace.error("my_voice_listen", e)
        } finally {
            watchdog.interrupt()
            stream.release()
            input.close()
            listener.onPartial(null)
        }
    }

    /** Translates and speaks one phrase, in turn after the earlier ones. */
    private fun say(heard: String, released: Boolean = false) {
        val id = ids.getAndIncrement()
        val ru = MyText.sentence(heard)
        listener.onLine(Line(id, ru, null, "перевожу…"))
        speaker.execute {
            val other = LiveSettings.otherGender()
            val t0 = SystemClock.elapsedRealtime()
            // an English call (0.25.0): ru→en, said in the phone's English voice
            val english = LiveSettings.english
            val he = runCatching { if (english) engine.translateMineEnglish(ru) else engine.translateMine(ru, other) }
                .getOrElse { Trace.error("my_voice_mt", it); null }
            val mtMs = SystemClock.elapsedRealtime() - t0
            if (he.isNullOrBlank()) {
                listener.onLine(Line(id, ru, null, "не перевелось"))
                Trace.event("my_voice_said", "ru" to ru, "he" to he, "mt_ms" to mtMs, "result" to "no translation")
                if (released) listener.onDone(false, "не перевелось")
                return@execute
            }
            listener.onLine(Line(id, ru, he, "говорю…"))
            val (name, out) = when {
                mode == Mode.OFF -> voiceName to "звонок уже не через приложение"
                muted -> voiceName to "микрофон выключен"
                else -> if (english) toCallEnglish(he) else toCall(he, other)
            }
            // CallAudioService.playToCall answers «ok: …» when the whole phrase went into the call
            val ok = out.contains("; ok: ")
            listener.onLine(Line(id, ru, he, if (ok) "сказано" else "не сказано: ${out.substringAfter("; ")}"))
            Trace.event("my_voice_said", "ru" to ru, "he" to he, "other" to other, "mt_ms" to mtMs, "voice" to name,
                "result" to out)
            if (released) listener.onDone(ok, if (ok) "сказано" else out.substringAfter("; "))
        }
    }

    private fun config() = OnlineRecognizerConfig(
        featConfig = FeatureConfig(sampleRate = LiveEngine.RATE, featureDim = 80, dither = 0f),
        modelConfig = OnlineModelConfig(
            transducer = OnlineTransducerModelConfig(
                encoder = pack.file("encoder.int8.onnx").path,
                decoder = pack.file("decoder.onnx").path,
                joiner = pack.file("joiner.int8.onnx").path,
            ),
            tokens = pack.file("tokens.txt").path,
            numThreads = 2,
            provider = "cpu",
        ),
        endpointConfig = EndpointConfig(
            rule1 = EndpointRule(false, 2.4f, 0f),
            rule2 = EndpointRule(true, PAUSE, 0f),
            rule3 = EndpointRule(false, 0f, 20f),
        ),
        enableEndpoint = true,
        decodingMethod = "greedy_search",
    )

    companion object {
        /** «Я говорю через помощника с искусственным интеллектом, который переводит наш разговор. Возможны задержки на секунду-две.» */
        // as short as it can be (0.23.4, Igor 06.12: «фраза-приветствие при включении иврита должна быть максимально короткой»)
        const val INTRO = "אני מדבר דרך מתרגם."
        /** The same said by a woman (10.12, Olya). */
        const val INTRO_F = "אני מדברת דרך מתרגם."
        fun intro(me: String?): String = if (me == "f") INTRO_F else INTRO
        const val INTRO_RU = "Я говорю через переводчика."
        /** The same in an English call (0.25.0). */
        const val INTRO_EN = "I'm speaking through a translator."
        /** Seconds of silence after my words that send the phrase in «Перевожу». */
        const val PAUSE = 0.8f
        /** A microphone source with no sound for this long is replaced by the next one. */
        const val DEAD_MS = 2500L
        /** How long the microphone is heard after «Рация» is released (0.24.3). */
        const val TAIL_MS = 500L
        /** The stopped Russian's tail in the microphone, not listened to (0.25.0); see the journal's «my_voice_press_db». */
        const val ECHO_MS = 250L
        const val PRESS_LOG_MS = 800L
    }
}
