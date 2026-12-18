package com.markin.hebrewlive

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Bundle
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener

/**
 * The other side's translation read to Igor in Russian (T-737, Igor 16.12: «озвучка на русском у нас была в приложении …
 * меняется тоже пол в зависимости от выбранного собеседника»). The phone's own voices, as in 0.22–0.31 (removed in
 * 0.32.0): offline only, a female and a male one chosen in the settings; the other side's gender picks which.
 *
 * In a call the speech plays as voice communication, so it goes where the call is heard (the earpiece or a headset)
 * and not into the call itself; on the loudspeaker the other side may hear it through the microphone.
 *
 * Speed (Igor 16.12, call 15:01: the voice read 11 characters a second and fell 17.7 s behind by the 10th phrase): the
 * phrases wait in our own queue; each is read at the chosen rate, faster when it waited [CATCH_S], and skipped when it
 * waited [SKIP_S] and a newer one is waiting. In a call it plays as accessibility speech (0.53.1, Igor 18.12 13:33:
 * «собеседник не глушится, я слышу его громче озвучки»): a stream of its own, not the call's volume. While it
 * speaks the call is [DUCK] as loud (0.53.2, Igor 13:38: «не стало тише у собеседника»), back after the last phrase.
 */
class RuVoice(private val context: Context) {
    @Volatile private var tts: TextToSpeech? = null
    @Volatile var ready = false
        private set
    /** The phrases said in this session (a final may come twice: after a reconnect). */
    private val said = HashSet<Int>()
    /** Rate and volume: from the settings. */
    @Volatile var mix = Mix()
    private class Item(val id: Int, val text: String, val voice: String?, val inCall: Boolean, val at: Long)
    private val queue = ArrayDeque<Item>()
    private var busy = false
    private val audio = context.getSystemService(AudioManager::class.java)
    /**
     * The call ended: silence at once. On 16.12 (15:11) the call was dropped and a phrase that came 3.7 s later was
     * read on the loudspeaker, because the session ends only when Android's audio mode leaves the call.
     */
    private val onMode = AudioManager.OnModeChangedListener { mode ->
        if (!inCall(mode) && synchronized(queue) { busy || queue.isNotEmpty() } && speakingInCall) {
            Trace.event("ru_voice_hangup", "mode" to mode); stop()
        }
    }
    @Volatile private var speakingInCall = false
    /** The call's volume before the voice made it quieter; null while it is not. */
    private var callVolume: Int? = null
    /** Telecom said the call is gone; until the next session nothing more is read to it. */
    @Volatile private var callGone = false

    /** The phone call was removed (CallWatch): stop now and read nothing more of this session. */
    fun hangUp() {
        if (callGone) return
        callGone = true
        Trace.event("ru_voice_hangup", "by" to "telecom")
        stop()
    }
    fun start(done: () -> Unit = {}) {
        if (tts != null) { done(); return }
        runCatching { audio.addOnModeChangedListener(context.mainExecutor, onMode) }
        tts = TextToSpeech(context) { status ->
            ready = status == TextToSpeech.SUCCESS
            Trace.event("ru_voice_start", "ok" to ready, "engine" to tts?.defaultEngine, "voices" to choices())
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String) = Trace.event("ru_voice_say", "id" to id, "how" to "start")
                override fun onDone(id: String) {
                    Trace.event("ru_voice_say", "id" to id, "how" to "done")
                    ended(id)
                }
                @Deprecated("old API") override fun onError(id: String) { Trace.event("ru_voice_say", "id" to id, "how" to "error"); ended(id) }
                override fun onError(id: String, code: Int) { Trace.event("ru_voice_say", "id" to id, "how" to "error $code"); ended(id) }
                override fun onStop(id: String, interrupted: Boolean) { Trace.event("ru_voice_say", "id" to id, "how" to "stop"); ended(id) }
            })
            done()
        }
    }

    /** The phone's Russian voices that need no network, by name («ru-ru-x-ruf-local» and the like). */
    fun choices(): List<String> = runCatching {
        tts?.voices.orEmpty().filter { it.locale.language == "ru" && !it.isNetworkConnectionRequired }.map { it.name }.sorted()
    }.getOrDefault(emptyList())

    /** The voice for the other side's gender: "f", "m" or "" (unknown: the female voice, as a call starts with 👩). */
    fun voiceFor(gender: String, female: String, male: String): String? {
        val all = choices()
        if (all.isEmpty()) return null
        val want = if (gender == "m") male else female
        if (want in all) return want
        // nothing chosen yet: two different voices, the first and the last of the list
        return if (gender == "m") all.last() else all.first()
    }

    /** A new session: its phrases may be said again. */
    fun reset() { synchronized(said) { said.clear() }; callGone = false; stop() }

    /**
     * Says the translation of phrase `id` once, after the ones already waiting. `inCall`: to the call's earpiece or
     * headset, not to the loudspeaker as media.
     */
    fun say(id: Int, ru: String, voice: String?, inCall: Boolean) {
        if (tts == null || !ready) return
        if (inCall && callGone) return
        val text = spoken(ru) ?: return
        synchronized(said) { if (!said.add(id)) return }
        synchronized(queue) {
            queue.addLast(Item(id, text, voice, inCall, SystemClock.elapsedRealtime()))
            if (!busy) next()
        }
    }

    private fun ended(id: String) {
        if (id.startsWith("card-")) synchronized(queue) { busy = false; next() }
    }

    /** Reads the next phrase that is still worth reading; the call's volume comes back when none is left. */
    private fun next() {
        val t = tts ?: return
        while (true) {
            val item = queue.removeFirstOrNull() ?: run { busy = false; louder(); return }
            val waited = (SystemClock.elapsedRealtime() - item.at) / 1000.0
            val m = mix
            val (skip, rate) = plan(waited, queue.size, m.rate)
            if (skip) { Trace.event("ru_voice_skip", "id" to item.id, "waited_s" to waited, "newer" to queue.size); continue }
            if (item.inCall && !inCall(audio.mode)) {
                Trace.event("ru_voice_skip", "id" to item.id, "why" to "no call", "mode" to audio.mode); continue
            }
            speakingInCall = item.inCall
            busy = true
            if (item.inCall) quieter()
            item.voice?.let { name -> t.voices?.firstOrNull { it.name == name }?.let { t.voice = it } }
            t.setAudioAttributes(attributes(item.inCall))
            t.setSpeechRate(rate)
            Trace.event("ru_voice_plan", "id" to item.id, "waited_s" to waited, "rate" to rate, "volume" to m.volume,
                "newer" to queue.size, "to" to devices(item.inCall))
            val params = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, m.volume) }
            t.speak(item.text, TextToSpeech.QUEUE_ADD, params, "card-${item.id}")
            return
        }
    }

    /** The call [DUCK] as loud while the voice speaks; never below the lowest step. */
    private fun quieter() {
        if (callVolume != null) return
        runCatching {
            val was = audio.getStreamVolume(AudioManager.STREAM_VOICE_CALL)
            val to = (was * DUCK).toInt().coerceAtLeast(1)
            if (to < was) {
                audio.setStreamVolume(AudioManager.STREAM_VOICE_CALL, to, 0)
                callVolume = was
                Trace.event("ru_voice_duck", "from" to was, "to" to to, "now" to audio.getStreamVolume(AudioManager.STREAM_VOICE_CALL))
            }
        }.onFailure { Trace.event("ru_voice_duck", "error" to it.toString()) }
    }

    private fun louder() {
        val was = callVolume ?: return
        callVolume = null
        runCatching { audio.setStreamVolume(AudioManager.STREAM_VOICE_CALL, was, 0) }
        Trace.event("ru_voice_duck", "back" to was, "now" to runCatching { audio.getStreamVolume(AudioManager.STREAM_VOICE_CALL) }.getOrNull())
    }

    /** Where Android sends the voice now (the journal: the earpiece, a headset or the loudspeaker). */
    private fun devices(inCall: Boolean): String = runCatching {
        audio.getAudioDevicesForAttributes(attributes(inCall)).joinToString(",") { it.type.toString() } +
            " · vol ${audio.getStreamVolume(AudioManager.STREAM_ACCESSIBILITY)}/${audio.getStreamMaxVolume(AudioManager.STREAM_ACCESSIBILITY)}"
    }.getOrElse { "? $it" }

    /** Plays a sample in `voice` now (▶ in the settings). */
    fun hear(voice: String?) {
        val t = tts ?: return
        voice?.let { name -> t.voices?.firstOrNull { it.name == name }?.let { t.voice = it } }
        t.setAudioAttributes(attributes(false))
        t.setSpeechRate(mix.rate)
        val params = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, mix.volume) }
        t.speak(SAMPLE, TextToSpeech.QUEUE_FLUSH, params, "sample")
    }

    fun stop() {
        synchronized(queue) { queue.clear(); busy = false; louder() }
        tts?.stop()
    }

    fun close() { runCatching { audio.removeOnModeChangedListener(onMode) }; tts?.shutdown(); tts = null; ready = false }

    companion object {
        const val SAMPLE = "Здравствуйте. Вас слушают, говорите, пожалуйста."
        /** How loud the call is while the voice speaks. */
        const val DUCK = 0.5f
        private const val OTHER = "[другой язык]"

        /** A phone or VoIP call holds the audio: the voice may speak to its earpiece. */
        fun inCall(mode: Int) = mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION ||
            mode == AudioManager.MODE_CALL_REDIRECT || mode == AudioManager.MODE_COMMUNICATION_REDIRECT

        /** A phrase that waited this long is read faster; one that waited [SKIP_S] is dropped if a newer one waits. */
        const val CATCH_S = 4.0
        const val SKIP_S = 10.0
        const val CATCH_UP = 1.35f
        const val MAX_RATE = 2.5f

        /** Whether to skip a phrase that waited `waited` s with `newer` behind it, and the rate to read it at. */
        fun plan(waited: Double, newer: Int, rate: Float): Pair<Boolean, Float> = when {
            waited >= SKIP_S && newer > 0 -> true to rate
            waited >= CATCH_S -> false to (rate * CATCH_UP).coerceAtMost(MAX_RATE)
            else -> false to rate
        }

        /**
         * In a call the voice plays as accessibility speech, with a volume of its own (0.53.1; the call's own sound
         * shared the call's volume and was drowned by the other side), outside a call as media.
         */
        fun attributes(inCall: Boolean): AudioAttributes = AudioAttributes.Builder()
            .setUsage(if (inCall) AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY else AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()

        /** What is read of a translation: without «[другой язык]»; null when nothing is left to say. */
        fun spoken(ru: String): String? {
            val t = ru.replace(OTHER, " ").replace("…", " ").trim().replace(Regex("\\s+"), " ")
            return t.takeIf { s -> s.any { it.isLetterOrDigit() } }
        }
    }
}

/** The voice's settings: rate (1 = the engine's own), volume 0–1. */
data class Mix(val rate: Float = 1.5f, val volume: Float = 1f)
