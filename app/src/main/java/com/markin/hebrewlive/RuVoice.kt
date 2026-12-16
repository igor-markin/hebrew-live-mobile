package com.markin.hebrewlive

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Bundle
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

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
 * waited [SKIP_S] and a newer one is waiting. Volume is a trial (16.12): the voice's own volume, the call made quieter
 * while the voice speaks, and three ways to play it, each logged so the trial call can be compared.
 */
class RuVoice(private val context: Context) {
    @Volatile private var tts: TextToSpeech? = null
    @Volatile var ready = false
        private set
    /** The phrases said in this session (a final may come twice: after a reconnect). */
    private val said = HashSet<Int>()
    /** Rate, volume, how much quieter the call gets while the voice speaks, and how it plays: from the settings. */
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
    /** Telecom said the call is gone; until the next session nothing more is read to it. */
    @Volatile private var callGone = false

    /** The phone call was removed (CallWatch): stop now and read nothing more of this session. */
    fun hangUp() {
        if (callGone) return
        callGone = true
        Trace.event("ru_voice_hangup", "by" to "telecom")
        stop()
    }
    /** The call's volume before the voice made it quieter; null while it is not. */
    private var callVolume: Int? = null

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
                    if (id.startsWith("file-")) play(id.removePrefix("file-")) else ended(id)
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
            if (item.inCall) quieter(m.duck)
            item.voice?.let { name -> t.voices?.firstOrNull { it.name == name }?.let { t.voice = it } }
            t.setAudioAttributes(if (item.inCall && m.relay == "1") attributes(false) else attributes(item.inCall, m.route))
            t.setSpeechRate(rate)
            Trace.event("ru_voice_plan", "id" to item.id, "waited_s" to waited, "rate" to rate, "volume" to m.volume,
                "duck" to m.duck, "route" to m.route, "relay" to m.relay, "newer" to queue.size)
            val params = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, m.volume) }
            if (item.inCall && m.relay == "2") {
                // the other side plays on the earpiece as media: the voice too, through our own track (16.12 trial)
                t.synthesizeToFile(item.text, Bundle(), wav("card-${item.id}"), "file-card-${item.id}")
            } else t.speak(item.text, TextToSpeech.QUEUE_ADD, params, "card-${item.id}")
            return
        }
    }

    private fun wav(id: String) = File(context.cacheDir, "ru-voice-$id.wav")
    @Volatile private var track: AudioTrack? = null

    /** Plays the synthesized `id` on the earpiece as media; ends the phrase when it is played. */
    private fun play(id: String) {
        val f = wav(id)
        val r = runCatching {
            val (rate, pcm) = readWav(f.readBytes())
            val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            val t = AudioTrack.Builder().setAudioAttributes(attrs)
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(maxOf(pcm.size, 2)).build()
            audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE }
                ?.let { t.setPreferredDevice(it) }
            t.write(pcm, 0, pcm.size)
            t.setVolume(mix.volume)
            t.setNotificationMarkerPosition(maxOf(pcm.size / 2 - 1, 1))
            t.setPlaybackPositionUpdateListener(object : AudioTrack.OnPlaybackPositionUpdateListener {
                override fun onMarkerReached(a: AudioTrack) {
                    a.release(); if (track === a) track = null
                    Trace.event("ru_voice_say", "id" to id, "how" to "played")
                    ended(id)
                }
                override fun onPeriodicNotification(a: AudioTrack) {}
            }, android.os.Handler(android.os.Looper.getMainLooper()))
            track = t
            t.play()
            "${t.routedDevice?.type}"
        }
        f.delete()
        r.onFailure { Trace.event("ru_voice_say", "id" to id, "how" to "play error $it"); ended(id) }
            .onSuccess { Trace.event("ru_voice_say", "id" to id, "how" to "play", "device" to it) }
    }

    /** The call quieter by `duck` while the voice speaks (1 = as it is); never below the lowest step. */
    private fun quieter(duck: Float) {
        if (duck >= 1f || callVolume != null) return
        runCatching {
            val was = audio.getStreamVolume(AudioManager.STREAM_VOICE_CALL)
            val to = (was * duck).toInt().coerceAtLeast(1)
            if (to < was) {
                audio.setStreamVolume(AudioManager.STREAM_VOICE_CALL, to, 0)
                callVolume = was
                Trace.event("ru_voice_duck", "from" to was, "to" to to)
            }
        }.onFailure { Trace.event("ru_voice_duck", "error" to it.toString()) }
    }

    private fun louder() {
        val was = callVolume ?: return
        callVolume = null
        runCatching { audio.setStreamVolume(AudioManager.STREAM_VOICE_CALL, was, 0) }
        Trace.event("ru_voice_duck", "back" to was)
    }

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
        track?.let { t -> track = null; runCatching { t.stop(); t.release() } }
        tts?.stop()
    }

    fun close() { runCatching { audio.removeOnModeChangedListener(onMode) }; tts?.shutdown(); tts = null; ready = false }

    companion object {
        const val SAMPLE = "Здравствуйте. Вас слушают, говорите, пожалуйста."
        private const val OTHER = "[другой язык]"

        /** The sample rate and 16-bit mono PCM of a WAV file as TextToSpeech writes it. */
        fun readWav(b: ByteArray): Pair<Int, ByteArray> {
            val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
            var rate = 22050
            var at = 12
            while (at + 8 <= b.size) {
                val id = String(b, at, 4, Charsets.US_ASCII)
                val len = bb.getInt(at + 4)
                if (id == "fmt ") rate = bb.getInt(at + 12)
                if (id == "data") return rate to b.copyOfRange(at + 8, minOf(b.size, at + 8 + len.coerceAtLeast(0)))
                at += 8 + len + (len and 1)
            }
            error("no data in WAV")
        }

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
         * How the voice plays in a call, to be compared on a trial call (16.12): "call" as the call's own sound,
         * "a11y" as accessibility speech, "guide" as navigation prompts; outside a call as media.
         */
        fun attributes(inCall: Boolean, route: String = "call"): AudioAttributes = AudioAttributes.Builder()
            .setUsage(when {
                !inCall -> AudioAttributes.USAGE_MEDIA
                route == "a11y" -> AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY
                route == "guide" -> AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE
                else -> AudioAttributes.USAGE_VOICE_COMMUNICATION
            })
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()

        /** What is read of a translation: without «[другой язык]»; null when nothing is left to say. */
        fun spoken(ru: String): String? {
            val t = ru.replace(OTHER, " ").replace("…", " ").trim().replace(Regex("\\s+"), " ")
            return t.takeIf { s -> s.any { it.isLetterOrDigit() } }
        }
    }
}

/** The voice's settings: rate (1 = the engine's own), volume 0–1, the call's volume while it speaks (1 = as it is), route. */
data class Mix(val rate: Float = 1.5f, val volume: Float = 1f, val duck: Float = 1f, val route: String = "call",
    /** The call through the app (trial): "" no, "0" as a call, "1" headphones or loudspeaker, "2" earpiece as media. */
    val relay: String = "")
