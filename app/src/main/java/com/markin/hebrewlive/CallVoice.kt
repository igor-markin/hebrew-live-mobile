package com.markin.hebrewlive

import android.content.Context
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.markin.hebrewlive.shell.ShellLink
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A phone call is on: MODE_IN_CALL, or MODE_CALL_REDIRECT (5, API 33) while the call goes through the app
 * («Звонок через приложение», 0.21.1). Pixel 06.12 12:20: the session ended when the mode became 5.
 */
fun inCall(mode: Int): Boolean = mode == android.media.AudioManager.MODE_IN_CALL || mode == 5

/**
 * The phone's own text-to-speech for a call (0.21.0 probe, Igor 06.12: «Я говорю на русском -> моментальный перевод на
 * иврит и озвучка через TTS на иврите собеседнику. Мой голос оригинальный не слышит человек»).
 *
 * The probe answers three questions on the Pixel before the feature is built: which Hebrew and Russian voices the
 * phone has (a male one for Igor), whether speech played by the shell process reaches the other side of a call, and
 * whether muting the microphone keeps that speech while hiding Igor's voice and still lets the app hear him.
 */
class CallVoice(private val context: Context) {
    @Volatile private var tts: TextToSpeech? = null
    /** How fast my voice goes into the call and plays at ▶ of a Hebrew voice (10.12), 1 the phone's own pace. */
    @Volatile var speed = 1f
    @Volatile var ready = false
        private set
    @Volatile var line = "Голоса ещё не загружены"
        private set

    /** Starts the phone's TTS engine; `done` on the main thread's caller side once it answered. */
    fun start(done: () -> Unit) {
        if (tts != null) return
        tts = TextToSpeech(context) { status ->
            ready = status == TextToSpeech.SUCCESS
            line = if (ready) "Голоса: " + summary() else "TTS не запустился (код $status)"
            Trace.event("tts_voices", "ok" to ready, "engine" to tts?.defaultEngine,
                "he" to voices("he").map { describe(it) }, "ru" to voices("ru").map { describe(it) },
                "en" to voices("en").filter { it.locale.country == "US" && !it.isNetworkConnectionRequired }.map { describe(it) })
            done()
        }
    }

    /** The installed voices of `lang` ("he", "ru"), offline first. Hebrew is "he" or the old "iw". */
    fun voices(lang: String): List<Voice> = runCatching {
        tts?.voices.orEmpty().filter { v ->
            val l = v.locale.language
            l == lang || lang == "he" && l == "iw"
        }.sortedWith(compareBy({ it.isNetworkConnectionRequired }, { it.name }))
    }.getOrDefault(emptyList())

    /**
     * The voices to choose from in the settings (0.22.5, Igor 06.12: «надо выбирать голос TTS мною в настройках»): on
     * the phone only (a network voice is late in a call), named «he-il-x-heb-local» and the like.
     */
    fun choices(lang: String): List<String> = voices(lang).filter { !it.isNetworkConnectionRequired && "-x-" in it.name &&
        (lang != "en" || it.locale.country == "US") }.map { it.name }

    private fun summary(): String {
        val he = voices("he")
        val ru = voices("ru")
        return "иврит ${he.size} (${he.count { !it.isNetworkConnectionRequired }} без сети), русский ${ru.size}"
    }

    private fun describe(v: Voice): String =
        v.name + (if (v.isNetworkConnectionRequired) " · сеть" else "") + " · q${v.quality}" +
            (v.features?.takeIf { it.isNotEmpty() }?.let { " · " + it.sorted().joinToString(",") } ?: "")

    /** Plays `text` in `voice` to Igor only, as any app sound (to choose a voice by ear). */
    fun hear(text: String, voice: String) {
        val t = tts ?: return
        t.voices?.firstOrNull { it.name == voice }?.let { t.voice = it }
        t.setSpeechRate(if (text == SAMPLE_HE || text == PROBE_HE || text == SAMPLE_EN) speed else 1f)
        t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "hear")
    }

    /**
     * Speaks `text` in `voice` into the call through the shell process ([ICallAudio.playToCall]); `how` 0 the uplink
     * injection track, 1 a call-assistant track. Not on the main thread. Returns what happened, for the journal.
     */
    fun toCall(text: String, voice: String, how: Int): String {
        val t = tts ?: return "TTS не запущен"
        val s = ShellLink.service?.takeIf { it.asBinder().pingBinder() }
        if (s == null && !Sim.on) return "нет служебного процесса"
        t.voices?.firstOrNull { it.name == voice }?.let { t.voice = it } ?: return "нет голоса $voice"
        t.setSpeechRate(speed)
        val file = File(context.cacheDir, "call-voice.wav")
        file.delete()
        val t0 = System.nanoTime()
        val done = CountDownLatch(1)
        var error = ""
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String) {}
            override fun onDone(id: String) = done.countDown()
            @Deprecated("old API") override fun onError(id: String) { error = "synth error"; done.countDown() }
            override fun onError(id: String, code: Int) { error = "synth error $code"; done.countDown() }
        })
        if (t.synthesizeToFile(text, Bundle(), file, "call") != TextToSpeech.SUCCESS) return "synthesizeToFile отказал"
        if (!done.await(10, TimeUnit.SECONDS)) return "синтез не закончился за 10 с"
        if (error.isNotEmpty()) return error
        val synthMs = (System.nanoTime() - t0) / 1_000_000
        val (offset, rate) = wavHeader(file) ?: return "не WAV: ${file.length()} байт"
        // «Пробный звонок» (0.26.0): to Igor and the recording instead of the call
        val out = if (Sim.on) runCatching { Sim.play(file, offset, rate) }.getOrElse { "sim: ${it.message}" }
        else ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            runCatching { s!!.playToCall(fd, offset, rate, how) }.getOrElse { "binder: ${it.message} (старый служебный процесс?)" }
        }
        val result = "синтез $synthMs мс; $out"
        Trace.event("call_voice", "how" to how, "voice" to voice, "text" to text, "result" to result)
        return result
    }

    /**
     * `text` in `voice` as 16-bit mono PCM and its rate («Пробный звонок», 0.26.0: the other side's phrases); null when
     * the synthesis failed. Not on the main thread, not while a call speaks.
     */
    fun synth(text: String, voice: String): Pair<ShortArray, Int>? {
        val t = tts ?: run {
            val came = CountDownLatch(1)
            start { came.countDown() }
            came.await(5, TimeUnit.SECONDS)
            tts
        } ?: return null
        t.voices?.firstOrNull { it.name == voice }?.let { t.voice = it } ?: return null
        val file = File(context.cacheDir, "sim-phrase.wav")
        file.delete()
        val done = CountDownLatch(1)
        var ok = true
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String) {}
            override fun onDone(id: String) = done.countDown()
            @Deprecated("old API") override fun onError(id: String) { ok = false; done.countDown() }
            override fun onError(id: String, code: Int) { ok = false; done.countDown() }
        })
        if (t.synthesizeToFile(text, Bundle(), file, "sim") != TextToSpeech.SUCCESS) return null
        if (!done.await(15, TimeUnit.SECONDS) || !ok) return null
        val (offset, rate) = wavHeader(file) ?: return null
        val bytes = file.readBytes()
        val pcm = ShortArray((bytes.size - offset) / 2)
        java.nio.ByteBuffer.wrap(bytes, offset, pcm.size * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm)
        return pcm to rate
    }

    /**
     * The other side's translation said to Igor (0.24.1, after the call of 06.12 16:13, where the queue fell ~20 s
     * behind an answering machine): one phrase speaks, at most one waits, and a newer phrase takes the waiting one's
     * place; the one speaking is not cut. Each phrase is logged when it starts and ends, with its card.
     *
     * 0.24.3 (Igor 06.12: «чиним длинные фразы», «меню не озвучивается и это устроено криво»):
     * - a long phrase is said in parts of up to [PART] characters; its rest waits like a phrase, so a newer one
     *   replaces it (the call of 06.12 16:27: a 270-character ad took 13 s, and the phrase after it waited 7 s);
     * - a part said while another phrase waits, or a phrase that waited, is said faster.
     *
     * 0.24.7: the order and the rates are [LocalQueue]'s: first come, first said (menu items no longer jump ahead).
     */
    private val lock = Any()
    /** What is said to Igor and what waits: [LocalQueue] (0.24.7). */
    private val queue = LocalQueue().apply {
        dropped = { w, why -> Trace.event("voice_to_me_dropped", "card" to w.card, "why" to why,
            "chars" to (w.text.length + w.rest.sumOf { it.length + 1 }), "part" to w.part, "menu" to w.menu?.toString()) }
    }
    private val byId = java.util.concurrent.ConcurrentHashMap<String, LocalQueue.Item>()

    /** The phone speaks a [sayLocal] phrase now (or has one waiting). */
    val speakingLocal: Boolean get() = synchronized(lock) { queue.busy }

    /**
     * Speaks `text` in `voice` to Igor only (0.22.3: the other side's translation in Russian). Only on an instance of
     * its own: [toCall] on the same engine would take its «done» for its own. `menuDigit`: the text is that menu item;
     * `repeat`: one said already in this call (0.24.7).
     */
    fun sayLocal(text: String, voice: String, card: Int = -1, menuDigit: Char? = null, repeat: Boolean = false) {
        val t = tts ?: return
        val now = System.nanoTime()
        val item = if (menuDigit != null) LocalQueue.Item(card, text, voice, now, menu = menuDigit, repeat = repeat)
        else parts(text).let { LocalQueue.Item(card, it.first(), voice, now, it.drop(1)) }
        val (next, g) = synchronized(lock) { queue.add(item) to gen }
        speakNow(t, next ?: return, g)
    }

    /**
     * Bumped by [stopLocal] (0.25.0): a phrase taken from the queue before the stop is not spoken after it. 06.12 18:47
     * the next phrase was taken 39 ms before «Рация» was pressed, spoken 276 ms after it, and its «в вашем сервисе» was
     * recognized as Igor's own words. Under [lock].
     */
    private var gen = 0
    /** Tests only: runs between taking a phrase from the queue and speaking it, where 18:47's press fell. */
    @Volatile internal var beforeSpeak: (() -> Unit)? = null
    /** Phrases stopped by [stopLocal]: id → when, for the journal's «voice_to_me_end … stopped». */
    private val stoppedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private fun speakNow(t: TextToSpeech, l: LocalQueue.Item, g: Int) {
        val rate = synchronized(lock) { queue.rate(l, System.nanoTime()) }
        t.voices?.firstOrNull { it.name == l.voice }?.let { t.voice = it }
        t.setSpeechRate(rate)
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String) {
                val x = byId[id] ?: return
                onLocalStart?.invoke(x.card, x.text, x.voice, rate, System.nanoTime())
                Trace.event("voice_to_me_start", "card" to x.card, "waited_ms" to (System.nanoTime() - x.queuedNs) / 1_000_000,
                    "chars" to x.text.length, "part" to x.part, "rest" to x.rest.size, "menu" to (x.menu != null), "repeat" to x.repeat,
                    "waiting" to synchronized(lock) { queue.waiting }, "voice" to x.voice, "rate" to rate)
            }
            override fun onDone(id: String) = finished(id, "done")
            @Deprecated("old API") override fun onError(id: String) = finished(id, "error")
            override fun onError(id: String, code: Int) = finished(id, "error $code")
            override fun onStop(id: String, interrupted: Boolean) = finished(id, "stopped")
        })
        beforeSpeak?.invoke()
        val id = "local-${System.nanoTime()}"
        val params = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, localVolume) }
        val ok = synchronized(lock) {
            if (g != gen) {
                Trace.event("voice_to_me_end", "card" to l.card, "how" to "stopped before start", "since_queued_ms" to (System.nanoTime() - l.queuedNs) / 1_000_000)
                return
            }
            byId[id] = l
            t.speak(l.text, TextToSpeech.QUEUE_ADD, params, id) == TextToSpeech.SUCCESS
        }
        if (!ok) finished(id, "speak failed")
    }

    private fun finished(id: String, how: String) {
        stoppedAt.remove(id)?.let { at ->
            Trace.event("voice_to_me_end", "how" to "stopped", "callback" to how, "after_stop_ms" to (System.nanoTime() - at) / 1_000_000)
            return
        }
        val l = byId.remove(id) ?: return
        Trace.event("voice_to_me_end", "card" to l.card, "how" to how, "since_queued_ms" to (System.nanoTime() - l.queuedNs) / 1_000_000)
        val (next, g) = synchronized(lock) { queue.done(l, System.nanoTime()) to gen }
        if (next != null && how != "stopped") tts?.let { speakNow(it, next, g) }
    }

    /** The loudness of [sayLocal], 0..1 (0.24.5: the balance against the other side); from the next phrase on. */
    @Volatile var localVolume = 1f
    /** The other side's loudness in the redirect, 0..1 (0.24.5); sent to the shell now and at every redirect. */
    @Volatile var relayGain = 1f
        set(v) {
            field = v
            // a sim call's other side plays from the speaker: it goes quiet as well (10.12: Igor heard it at full
            // loudness during «Сказать», and the microphone took it into my phrase)
            Sim.otherGain = v
        }

    fun relayVolume(gain: Float): String {
        relayGain = gain
        val s = ShellLink.service?.takeIf { it.asBinder().pingBinder() } ?: return "нет служебного процесса"
        return runCatching { s.relayVolume(gain) }.getOrElse { "binder: ${it.message} (старый служебный процесс?)" }
    }

    /** A [sayLocal] phrase began to sound (0.24.4: the call's history and the recording of what I heard). */
    @Volatile var onLocalStart: ((card: Int, text: String, voice: String, rate: Float, atNs: Long) -> Unit)? = null

    /**
     * `text` in `voice` at `rate` as 16 kHz PCM, not played (0.24.4: the Russian said to me, again, for the recording).
     * Only on an instance of its own. Null when it fails.
     */
    fun synth16k(text: String, voice: String, rate: Float): ShortArray? {
        val t = tts ?: return null
        t.voices?.firstOrNull { it.name == voice }?.let { t.voice = it }
        t.setSpeechRate(rate)
        val file = File.createTempFile("to-me", ".wav", context.cacheDir)
        try {
            val done = CountDownLatch(1)
            var ok = true
            t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String) {}
                override fun onDone(id: String) = done.countDown()
                @Deprecated("old API") override fun onError(id: String) { ok = false; done.countDown() }
                override fun onError(id: String, code: Int) { ok = false; done.countDown() }
            })
            if (t.synthesizeToFile(text, Bundle(), file, "rec") != TextToSpeech.SUCCESS) return null
            if (!done.await(10, TimeUnit.SECONDS) || !ok) return null
            val bytes = file.readBytes()
            val (offset, from) = wavHeader(bytes) ?: return null
            val n = (bytes.size - offset) / 2
            val src = ShortArray(n) { i -> ((bytes[offset + 2 * i].toInt() and 0xFF) or (bytes[offset + 2 * i + 1].toInt() shl 8)).toShort() }
            return resample(src, from, LiveEngine.RATE)
        } finally {
            file.delete()
        }
    }

    /**
     * Stops what [sayLocal] is saying and drops the waiting phrases (Igor presses «Рация»). Returns whether a phrase
     * was being said or waited: then the microphone hears its tail for a moment ([MyVoice.echoUntil]).
     */
    fun stopLocal(): Boolean {
        val now = System.nanoTime()
        val was = synchronized(lock) {
            val busy = queue.busy
            queue.clear()
            gen++
            for (id in byId.keys) stoppedAt[id] = now
            byId.clear()
            busy
        }
        runCatching { tts?.stop() }
        Trace.event("voice_to_me_stop", "was_speaking" to was, "stop_call_ms" to (System.nanoTime() - now) / 1_000_000)
        return was
    }

    fun micMute(on: Boolean): String {
        val s = ShellLink.service?.takeIf { it.asBinder().pingBinder() } ?: return "нет служебного процесса"
        val out = runCatching { s.micMute(on) }.getOrElse { "binder: ${it.message}" }
        Trace.event("call_voice_mute", "on" to on, "result" to out)
        return out
    }

    @Volatile private var keepAlive: Thread? = null
    @Volatile private var simRedirect = false

    /**
     * Call through the app on or off ([ICallAudio.redirect]). While on, tells the shell process every 2 s that the
     * call goes on, as long as [CallWatch] follows one; when the call is gone it turns the redirect off, so the phone
     * never stays in MODE_CALL_REDIRECT after a call (Pixel 06.12 12:53).
     */
    fun redirect(on: Boolean, out: Int = 0): String {
        // «Пробный звонок» (0.26.0): there is no call to take through the app
        if (Sim.on || !on && simRedirect) { simRedirect = on; Trace.event("call_voice_redirect", "on" to on, "result" to "sim"); return if (on) "вкл (пробный звонок)" else "выкл (пробный звонок)" }
        val s = ShellLink.service?.takeIf { it.asBinder().pingBinder() } ?: return "нет служебного процесса"
        if (on && !CallWatch.anyCall) return "приложение не видит звонка (CallWatch bound ${CallWatch.bound})"
        if (!on) keepAlive?.interrupt()
        val t0 = System.nanoTime()
        val res = runCatching { s.redirect(on, out) }.getOrElse { "binder: ${it.message} (старый служебный процесс?)" }
        Trace.event("call_voice_redirect", "on" to on, "out" to out, "result" to res, "ms" to (System.nanoTime() - t0) / 1_000_000)
        if (on && res.startsWith("вкл")) {
            keepAlive = Thread({ confirmCall(out) }, "call-redirect-alive").also { it.start() }
            if (relayGain < 1f) Trace.event("call_voice_balance", "result" to runCatching { s.relayVolume(relayGain) }.getOrElse { it.toString() })
        }
        return res
    }

    private fun confirmCall(out: Int) {
        try {
            while (true) {
                Thread.sleep(2000)
                val s = ShellLink.service?.takeIf { it.asBinder().pingBinder() } ?: return
                if (!CallWatch.anyCall) {
                    val res = runCatching { s.redirect(false, out) }.getOrElse { "binder: ${it.message}" }
                    Trace.event("call_voice_redirect", "on" to false, "why" to "call ended", "result" to res)
                    return
                }
                val res = runCatching { s.redirect(true, out) }.getOrElse { "binder: ${it.message}" }
                if (!res.startsWith("уже вкл")) {
                    Trace.event("call_voice_redirect", "alive" to false, "result" to res)
                    // the shell ended it (or a new one started): do not leave a fresh redirect behind
                    if (res.startsWith("вкл")) runCatching { s.redirect(false, out) }
                    return
                }
            }
        } catch (_: InterruptedException) {
        } finally {
            if (keepAlive === Thread.currentThread()) keepAlive = null
        }
    }

    fun micLevel(): String {
        val s = ShellLink.service?.takeIf { it.asBinder().pingBinder() } ?: return "нет служебного процесса"
        val out = runCatching { s.micLevel(2000) }.getOrElse { "binder: ${it.message}" }
        Trace.event("call_voice_level", "result" to out)
        return out
    }

    fun close() {
        runCatching { tts?.shutdown() }
        tts = null
        ready = false
    }

    companion object {
        /** «Hello, this is a test of the translation. Do you hear me well?» */
        const val PROBE_HE = "שלום, זו בדיקה של התרגום. אתה שומע אותי טוב?"
        const val PROBE_RU = "Здравствуйте, это проверка голоса. Вы меня хорошо слышите?"
        /** What the voice says when Igor presses «Послушать» in the settings. */
        const val SAMPLE_HE = "שלום, אני מדבר דרך עוזר שמתרגם את השיחה. מה שלומך היום?"
        const val SAMPLE_RU = "Здравствуй, так ты будешь слышать собеседника по-русски."
        const val SAMPLE_EN = "Hello, I'm speaking through a translator. How are you today?"
        /**
         * Google's US English voices on the phone that sound like a man (by Google's list: iob, iol, iom, tpd), the first
         * one found is the default (0.25.0: «голос телефона en-US без сети, мужской»).
         */
        val EN_MALE = listOf("en-us-x-iom-local", "en-us-x-tpd-local", "en-us-x-iob-local", "en-us-x-iol-local")

        /** «Голос 2 · heb» for «he-il-x-heb-local», the second of `all`. */
        /** Google's Russian voices Igor chose by ear (06.12): a woman's and a man's. */
        const val RU_FEMALE = "ru-ru-x-star02-local"
        const val RU_MALE = "ru-ru-x-star05-local"
        /** The longest part of a long phrase said at once: ~4 s at 1.4× (0.24.3). */
        const val PART = 90

        /**
         * A phrase in parts of up to `max` characters, at sentence ends, then at commas and semicolons; a part with
         * no such place is cut at a space.
         */
        fun parts(text: String, max: Int = PART): List<String> {
            val t = text.trim()
            if (t.length <= max) return listOf(t)
            val pieces = Regex("(?<=[.!?…;,])\\s+").split(t).filter { it.isNotBlank() }
            val out = mutableListOf<String>()
            var cur = ""
            for (p in pieces) {
                var piece = p
                while (piece.length > max) {
                    val cut = piece.lastIndexOf(' ', max).takeIf { it > 0 } ?: max
                    if (cur.isNotEmpty()) { out += cur; cur = "" }
                    out += piece.substring(0, cut).trim()
                    piece = piece.substring(cut).trim()
                }
                cur = if (cur.isEmpty()) piece else if (cur.length + 1 + piece.length <= max) "$cur $piece" else { out += cur; piece }
            }
            if (cur.isNotEmpty()) out += cur
            return out
        }

        /** `wanted` when the phone has it, else the first voice (or "" with none). */
        /** Linear resampling, enough for a recording of speech. */
        fun resample(src: ShortArray, from: Int, to: Int): ShortArray {
            if (from == to || src.isEmpty()) return src
            val n = (src.size.toLong() * to / from).toInt()
            return ShortArray(n) { i ->
                val x = i.toDouble() * from / to
                val k = x.toInt().coerceAtMost(src.size - 1)
                val f = x - k
                val b = src[minOf(k + 1, src.size - 1)]
                (src[k] * (1 - f) + b * f).toInt().toShort()
            }
        }

        fun pick(list: List<String>, wanted: String): String = if (wanted in list) wanted else list.firstOrNull().orEmpty()

        /**
         * The Russian voice for the translation said to Igor: the chosen one if the phone has it, else star05 for a man
         * and star02 otherwise, else the phone's first (0.24.2: after an update the choice was empty until the settings
         * were opened, and the call of 06.12 16:27 spoke in «ru-RU-language»).
         */
        fun ruVoiceFor(chosen: String, gender: String?, available: List<String>): String? = when {
            chosen.isNotEmpty() && chosen in available -> chosen
            else -> (if (gender == "m") RU_MALE else RU_FEMALE).takeIf { it in available } ?: available.firstOrNull()
        }

        fun label(name: String, all: List<String>): String {
            val code = name.substringAfter("-x-", name).substringBefore("-local")
            val n = all.indexOf(name)
            return if (n < 0) code else "Голос ${n + 1} · $code"
        }

        /** (data offset, sample rate) of a 16-bit mono PCM WAV, or null. */
        fun wavHeader(file: File): Pair<Int, Int>? = runCatching {
            RandomAccessFile(file, "r").use { f ->
                val head = ByteArray(minOf(f.length(), 4096L).toInt())
                f.readFully(head)
                wavHeader(head)
            }
        }.getOrNull()

        fun wavHeader(b: ByteArray): Pair<Int, Int>? {
            fun u32(i: Int) = (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8) or
                ((b[i + 2].toInt() and 0xFF) shl 16) or ((b[i + 3].toInt() and 0xFF) shl 24)
            fun u16(i: Int) = (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8)
            if (b.size < 44 || String(b, 0, 4, Charsets.US_ASCII) != "RIFF" || String(b, 8, 4, Charsets.US_ASCII) != "WAVE") return null
            var i = 12
            var rate = 0
            while (i + 8 <= b.size) {
                val id = String(b, i, 4, Charsets.US_ASCII)
                val size = u32(i + 4)
                if (id == "fmt ") {
                    if (u16(i + 8) != 1 || u16(i + 10) != 1 || u16(i + 22) != 16) return null
                    rate = u32(i + 12)
                }
                if (id == "data") return if (rate > 0) (i + 8) to rate else null
                i += 8 + size + (size and 1)
            }
            return null
        }
    }
}
