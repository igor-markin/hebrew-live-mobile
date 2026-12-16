package com.markin.hebrewlive

import android.content.Context
import android.media.AudioAttributes
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener

/**
 * The other side's translation read to Igor in Russian (T-737, Igor 16.12: «озвучка на русском у нас была в приложении …
 * меняется тоже пол в зависимости от выбранного собеседника»). The phone's own voices, as in 0.22–0.31 (removed in
 * 0.32.0): offline only, a female and a male one chosen in the settings; the other side's gender picks which.
 *
 * In a call the speech plays as voice communication, so it goes where the call is heard (the earpiece or a headset)
 * and not into the call itself; on the loudspeaker the other side may hear it through the microphone.
 */
class RuVoice(private val context: Context) {
    @Volatile private var tts: TextToSpeech? = null
    @Volatile var ready = false
        private set
    /** The phrases said in this session (a final may come twice: after a reconnect). */
    private val said = HashSet<Int>()

    fun start(done: () -> Unit = {}) {
        if (tts != null) { done(); return }
        tts = TextToSpeech(context) { status ->
            ready = status == TextToSpeech.SUCCESS
            Trace.event("ru_voice_start", "ok" to ready, "engine" to tts?.defaultEngine, "voices" to choices())
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String) = Trace.event("ru_voice_say", "id" to id, "how" to "start")
                override fun onDone(id: String) = Trace.event("ru_voice_say", "id" to id, "how" to "done")
                @Deprecated("old API") override fun onError(id: String) = Trace.event("ru_voice_say", "id" to id, "how" to "error")
                override fun onError(id: String, code: Int) = Trace.event("ru_voice_say", "id" to id, "how" to "error $code")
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
    fun reset() { synchronized(said) { said.clear() }; stop() }

    /**
     * Says the translation of phrase `id` once, after the ones already waiting. `inCall`: to the call's earpiece or
     * headset, not to the loudspeaker as media.
     */
    fun say(id: Int, ru: String, voice: String?, inCall: Boolean) {
        val t = tts ?: return
        if (!ready) return
        val text = spoken(ru) ?: return
        synchronized(said) { if (!said.add(id)) return }
        voice?.let { name -> t.voices?.firstOrNull { it.name == name }?.let { t.voice = it } }
        t.setAudioAttributes(attributes(inCall))
        t.speak(text, TextToSpeech.QUEUE_ADD, Bundle(), "card-$id")
    }

    /** Plays a sample in `voice` now (▶ in the settings). */
    fun hear(voice: String?) {
        val t = tts ?: return
        voice?.let { name -> t.voices?.firstOrNull { it.name == name }?.let { t.voice = it } }
        t.setAudioAttributes(attributes(false))
        t.speak(SAMPLE, TextToSpeech.QUEUE_FLUSH, Bundle(), "sample")
    }

    fun stop() { tts?.stop() }

    fun close() { tts?.shutdown(); tts = null; ready = false }

    companion object {
        const val SAMPLE = "Здравствуйте. Вас слушают, говорите, пожалуйста."
        private const val OTHER = "[другой язык]"

        fun attributes(inCall: Boolean): AudioAttributes = AudioAttributes.Builder()
            .setUsage(if (inCall) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()

        /** What is read of a translation: without «[другой язык]»; null when nothing is left to say. */
        fun spoken(ru: String): String? {
            val t = ru.replace(OTHER, " ").replace("…", " ").trim().replace(Regex("\\s+"), " ")
            return t.takeIf { s -> s.any { it.isLetterOrDigit() } }
        }
    }
}
