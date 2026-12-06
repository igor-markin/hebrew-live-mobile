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
                "he" to voices("he").map { describe(it) }, "ru" to voices("ru").map { describe(it) })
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
    fun choices(lang: String): List<String> = voices(lang).filter { !it.isNetworkConnectionRequired && "-x-" in it.name }.map { it.name }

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
        t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "hear")
    }

    /**
     * Speaks `text` in `voice` into the call through the shell process ([ICallAudio.playToCall]); `how` 0 the uplink
     * injection track, 1 a call-assistant track. Not on the main thread. Returns what happened, for the journal.
     */
    fun toCall(text: String, voice: String, how: Int): String {
        val t = tts ?: return "TTS не запущен"
        val s = ShellLink.service?.takeIf { it.asBinder().pingBinder() } ?: return "нет служебного процесса"
        t.voices?.firstOrNull { it.name == voice }?.let { t.voice = it } ?: return "нет голоса $voice"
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
        val out = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            runCatching { s.playToCall(fd, offset, rate, how) }.getOrElse { "binder: ${it.message} (старый служебный процесс?)" }
        }
        val result = "синтез $synthMs мс; $out"
        Trace.event("call_voice", "how" to how, "voice" to voice, "text" to text, "result" to result)
        return result
    }

    /** Phrases [sayLocal] queued and not yet finished. */
    private val pending = java.util.concurrent.atomic.AtomicInteger(0)

    /** The phone speaks a [sayLocal] phrase now (or has one queued). */
    val speakingLocal: Boolean get() = pending.get() > 0

    /**
     * Speaks `text` in `voice` to Igor only (0.22.3: the other side's translation in Russian), after the earlier
     * phrases. Only on an instance of its own: [toCall] on the same engine would take its «done» for its own.
     */
    fun sayLocal(text: String, voice: String) {
        val t = tts ?: return
        t.voices?.firstOrNull { it.name == voice }?.let { t.voice = it }
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String) {}
            override fun onDone(id: String) { pending.updateAndGet { maxOf(0, it - 1) } }
            @Deprecated("old API") override fun onError(id: String) { pending.updateAndGet { maxOf(0, it - 1) } }
            override fun onError(id: String, code: Int) { pending.updateAndGet { maxOf(0, it - 1) } }
            override fun onStop(id: String, interrupted: Boolean) { pending.updateAndGet { maxOf(0, it - 1) } }
        })
        pending.incrementAndGet()
        if (t.speak(text, TextToSpeech.QUEUE_ADD, null, "local-${System.nanoTime()}") != TextToSpeech.SUCCESS) pending.decrementAndGet()
    }

    /** Stops what [sayLocal] is saying and drops the queue (Igor presses «Рация»). */
    fun stopLocal() {
        runCatching { tts?.stop() }
        pending.set(0)
    }

    fun micMute(on: Boolean): String {
        val s = ShellLink.service?.takeIf { it.asBinder().pingBinder() } ?: return "нет служебного процесса"
        val out = runCatching { s.micMute(on) }.getOrElse { "binder: ${it.message}" }
        Trace.event("call_voice_mute", "on" to on, "result" to out)
        return out
    }

    @Volatile private var keepAlive: Thread? = null

    /**
     * Call through the app on or off ([ICallAudio.redirect]). While on, tells the shell process every 2 s that the
     * call goes on, as long as [CallWatch] follows one; when the call is gone it turns the redirect off, so the phone
     * never stays in MODE_CALL_REDIRECT after a call (Pixel 06.12 12:53).
     */
    fun redirect(on: Boolean, out: Int = 0): String {
        val s = ShellLink.service?.takeIf { it.asBinder().pingBinder() } ?: return "нет служебного процесса"
        if (on && !CallWatch.anyCall) return "приложение не видит звонка (CallWatch bound ${CallWatch.bound})"
        if (!on) keepAlive?.interrupt()
        val res = runCatching { s.redirect(on, out) }.getOrElse { "binder: ${it.message} (старый служебный процесс?)" }
        Trace.event("call_voice_redirect", "on" to on, "out" to out, "result" to res)
        if (on && res.startsWith("вкл")) keepAlive = Thread({ confirmCall(out) }, "call-redirect-alive").also { it.start() }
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

        /** «Голос 2 · heb» for «he-il-x-heb-local», the second of `all`. */
        /** Google's Russian voices Igor chose by ear (06.12): a woman's and a man's. */
        const val RU_FEMALE = "ru-ru-x-star02-local"
        const val RU_MALE = "ru-ru-x-star05-local"

        /** `wanted` when the phone has it, else the first voice (or "" with none). */
        fun pick(list: List<String>, wanted: String): String = if (wanted in list) wanted else list.firstOrNull().orEmpty()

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
