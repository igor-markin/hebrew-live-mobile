package com.markin.hebrewlive

import android.Manifest
import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.CallLog
import android.provider.Settings
import com.markin.hebrewlive.live.IvrMenu
import com.markin.hebrewlive.live.LiveSettings
import com.markin.hebrewlive.ui.AppActions
import com.markin.hebrewlive.ui.AppState
import com.markin.hebrewlive.ui.CardUi
import com.markin.hebrewlive.ui.MenuItemUi
import com.markin.hebrewlive.ui.Offer
import com.markin.hebrewlive.ui.SessionUi
import com.markin.hebrewlive.ui.CallAccessUi
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * The app without its screens: call and microphone sessions (the Mac hears, translates and records them,
 * [MacLink]), the answering machine's menu and the history. One per process ([HebrewLiveApp]): the call service, the
 * panel over the dialer and the activity all use it.
 */
class Core(private val app: Application) : AppActions {
    private val main = Handler(Looper.getMainLooper())
    val state = AppState()
    private val prefs = app.getSharedPreferences("app", Context.MODE_PRIVATE)
    /** The control panel's switches, saved by 0.9.x under the activity's own preferences. */
    private val knobs = app.getSharedPreferences("MainActivity", Context.MODE_PRIVATE)
    private val audio = app.getSystemService(AudioManager::class.java)
    val calls = CallAudio(app)
    private val ruVoice = RuVoice(app).also { v -> v.start { main.post { state.tick++ } } }.also { v ->
        // the other side through the app is made quieter while the voice reads (0.53.4, Igor 18.12: on a Bluetooth
        // headset the call and the voice shared one volume)
        v.onSpeaking = { on -> if (state.relayOut != "off" && session?.kind == "call") thread(name = "relay-duck") {
            val gain = (state.relayGain.toFloatOrNull() ?: 1f) * if (on) RELAY_DUCK else 1f
            Trace.event("relay_duck", "speaking" to on, "result" to calls.relayVolume(gain))
        } }
    }
    init {
        // Telecom has no call left: the session ends too (0.53.5, 18.12 13:47: with the other side through the app the audio
        // mode stayed MODE_CALL_REDIRECT after the call, so the mode alone never said the call was over)
        CallWatch.ended = { main.post { ruVoice.hangUp(); if (session?.kind == "call") callEnded() } }
        CallWatch.changed = { main.post { callsChanged() } }
    }
    val history = History(File(app.filesDir, "history"))
    private val bluePlayer = BluePlayer()
    private var lastCallAccess: CallAudio.State? = null

    // the session
    private var session: History.Session? = null
    private val menu = IvrMenu()
    private var startedAt = 0L

    /** The activity is in front: the panel over the dialer hides. */
    @Volatile var activityVisible = false
        set(value) { field = value; changed() }
    /** Asks the activity to step back so that the dialer is in front (set by the activity). */
    var sendToBack: (() -> Unit)? = null
    /** Called on the main thread whenever the session or its screen state changed (the service listens). */
    val listeners = mutableListOf<() -> Unit>()

    init {
        Trace.init(app)
        restoreKnobs()
        state.version = BuildConfig.VERSION_NAME
        readPrefs()
        state.history.addAll(history.all())
        CallWatch.onMuted = { m -> main.post { if (state.micOff != m) { state.micOff = m; changed() } } }
        refreshAll()
        main.postDelayed(object : Runnable {
            override fun run() {
                everySecond()
                main.postDelayed(this, 1000)
            }
        }, 1000)
        com.markin.hebrewlive.ui.pressFromOverlay = { digit -> press(digit, fromApp = false) }
    }

    private fun changed() = main.post { listeners.toList().forEach { it() } }

    // ---------- readiness ----------

    fun refreshAll() {
        state.micAllowed = app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        state.callLogAllowed = app.checkSelfPermission(Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED
        state.notificationsAllowed = app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        state.overlayAllowed = Settings.canDrawOverlays(app)
        refreshCallAccess()
    }

    private fun refreshCallAccess() {
        val s = calls.state()
        state.callAccess = when (s) {
            CallAudio.State.READY -> CallAccessUi.READY
            CallAudio.State.STARTING -> CallAccessUi.STARTING
            CallAudio.State.NO_SHIZUKU -> CallAccessUi.NO_SHIZUKU
            CallAudio.State.NO_PERMISSION -> CallAccessUi.NO_PERMISSION
        }
        state.callAccessError = calls.startError
        if (s != lastCallAccess) {
            lastCallAccess = s
            Trace.event("call_access", "state" to s.name, "error" to calls.startError.ifEmpty { null })
        }
        // Shizuku allows it but the shell process does not run (after a reboot, an update): start it
        if (s == CallAudio.State.STARTING) calls.bind()
    }

    override fun startCallAccess() {
        if (calls.state() == CallAudio.State.NO_PERMISSION) calls.requestPermission { ok ->
            Trace.event("call_access", "event" to "permission", "ok" to ok)
            if (ok) calls.bind(force = true)
            main.post { refreshCallAccess() }
        } else calls.bind(force = true)
        refreshCallAccess()
    }

    private fun everySecond() {
        refreshCallAccess()
        callsChanged()
        state.overlayAllowed = Settings.canDrawOverlays(app)
        session?.let {
            state.elapsed = (System.currentTimeMillis() - it.startMs) / 1000
            // the other side's name or number as soon as Telecom has the call (it may come a moment after the start)
            if (it.kind == "call") CallWatch.who?.let { who -> if (state.session?.title != who) state.session = state.session?.copy(title = who) }
        }
        metrics()
        state.tick++
    }

    private fun metrics() {
        val am = app.getSystemService(ActivityManager::class.java)
        val mem = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val pss = android.os.Debug.getPss() / 1024
        // «Для отладки»: what goes to the Mac, short and technical
        state.metrics = if (!MacLink.running) "к Маку ничего не идёт" else String.format(Locale.US,
            "к Маку: %s, %s%s\nфраз от Мака: %d%s", MacLink.input ?: "звук не открыт", MacLink.conn.name.lowercase(),
            MacLink.rttMs?.let { " · $it мс" } ?: "", MacLink.lines.size,
            if (MacLink.droppedS >= 1) String.format(Locale.US, "\nвыброшено без Мака: %.0f с", MacLink.droppedS) else "")
        val busy = listOfNotNull(state.session?.let { if (it.kind == "call") "звонок" else "микрофон" })
        state.memLine = "работает: " + (if (busy.isEmpty()) "—" else busy.joinToString(", ")) +
            String.format(Locale.US, "\nприложение %d МБ, ОЗУ свободно %.1f из %.1f ГБ", pss, mem.availMem / 1e9, mem.totalMem / 1e9)
    }

    // ---------- settings ----------

    private fun readPrefs() {
        state.overlayOn = prefs.getBoolean("overlay", true)
        state.showHebrew = prefs.getBoolean("show_hebrew", true)
        state.speakRu = prefs.getBoolean("speak_ru", false)
        state.voiceF = prefs.getString("voice_f", "") ?: ""
        state.voiceEngine = prefs.getString("voice_engine", "google") ?: "google"
        MacLink.setBlueVoice(state.voiceEngine == "blue")
        state.voiceM = prefs.getString("voice_m", "") ?: ""
        state.voiceRate = prefs.getString("voice_rate", "1.5") ?: "1.5"
        state.voiceVolume = prefs.getString("voice_volume", "1.0") ?: "1.0"
        state.relayOut = prefs.getString("relay_out", "off") ?: "off"
        state.relayGain = prefs.getString("relay_gain", "1.0") ?: "1.0"
        mixVoice()
        state.textSize = prefs.getString("text_size", "large") ?: "large"
    }

    private fun mixVoice() {
        ruVoice.mix = Mix(state.voiceRate.toFloatOrNull() ?: 1.5f, state.voiceVolume.toFloatOrNull() ?: 1f)
    }

    val setupWasDone: Boolean get() = prefs.getBoolean("setup_done", false)

    override fun setupDone() {
        prefs.edit().putBoolean("setup_done", true).apply()
    }

    override fun setPref(name: String, value: String) {
        Trace.event("prefs", "changed" to name, "to" to value)
        when (name) {
            "overlay" -> { prefs.edit().putBoolean(name, value.toBoolean()).apply(); state.overlayOn = value.toBoolean(); changed() }
            "show_hebrew" -> { prefs.edit().putBoolean(name, value.toBoolean()).apply(); state.showHebrew = value.toBoolean() }
            "text_size" -> { prefs.edit().putString(name, value).apply(); state.textSize = value }
            "speak_ru" -> {
                prefs.edit().putBoolean(name, value.toBoolean()).apply(); state.speakRu = value.toBoolean()
                if (!state.speakRu) ruVoice.stop()
            }
            "voice_f" -> { prefs.edit().putString(name, value).apply(); state.voiceF = value }
            "voice_engine" -> {
                prefs.edit().putString(name, value).apply(); state.voiceEngine = value
                MacLink.setBlueVoice(value == "blue")
            }
            "voice_m" -> { prefs.edit().putString(name, value).apply(); state.voiceM = value }
            "relay_out" -> {
                prefs.edit().putString(name, value).apply(); state.relayOut = value
                // at once, also in the middle of a call (16.12 15:27); the old output ends first
                val s = session
                if (s != null && s.kind == "call") relay(s, value) else if (value == "off") thread { calls.redirect(false, 0) }
            }
            "relay_gain" -> {
                prefs.edit().putString(name, value).apply(); state.relayGain = value
                thread { Trace.event("relay_volume", "result" to calls.relayVolume(value.toFloatOrNull() ?: 1f)) }
            }
            "voice_rate", "voice_volume" -> {
                prefs.edit().putString(name, value).apply()
                if (name == "voice_rate") state.voiceRate = value else state.voiceVolume = value
                mixVoice()
            }
            "me_chosen" -> prefs.edit().putBoolean(name, value.toBoolean()).apply()
        }
        state.tick++
    }

    fun pref(name: String): String = when (name) {
        "me_chosen" -> prefs.getBoolean(name, false).toString()
        else -> ""
    }

    override fun knob(name: String): String = if (name in PREF_KNOBS) pref(name) else LiveSettings.snapshot()[name].toString()

    /** Writes one switch: LiveSettings, the saved value, the journal. False if LiveSettings refused it. */
    override fun setKnob(name: String, value: String): Boolean {
        if (name in PREF_KNOBS) { setPref(name, value); return true }
        val from = LiveSettings.snapshot()[name]
        if (!LiveSettings.set(name, value)) return false
        knobs.edit().putString("knob_$name", value).apply()
        Trace.event("settings", "changed" to name, "from" to from, "to" to value, "settings" to LiveSettings.snapshot())
        state.tick++
        return true
    }

    private fun restoreKnobs() {
        for (name in LiveSettings.snapshot().keys) knobs.getString("knob_$name", null)?.let { LiveSettings.set(name, it) }
        Trace.event("settings", "changed" to null, "settings" to LiveSettings.snapshot())
    }

    override fun micToggle() {
        val off = !state.micOff
        state.micOff = off
        thread(name = "mic-toggle") {
            // the call's own mute, as the dialer's button; without Telecom, the phone's microphone mute
            val telecom = runCatching { CallWatch.setMuted(off) }.getOrDefault(false)
            val how = if (telecom) "telecom" else calls.micMute(off)
            Trace.event("mic_toggle", "off" to off, "how" to how)
        }
        changed()
    }

    // ---------- sessions ----------

    val sessionKind: String? get() = session?.kind

    /**
     * «Ответить с Тиргум» was pressed for the call that rings, or «Перевести» during one: this call is translated (0.53.0,
     * Igor 18.12: «если отвечаю с ней — то переводчик нужен»; a call answered as usual is not).
     */
    @Volatile var wanted = false
        private set

    /** What the floating button offers now: answer with the translation, start it, or nothing. */
    fun callsChanged() {
        // Telecom's calls when it has bound us: the audio mode stays a call a moment after the end (18.12 14:41:27, the
        // button flashed «Перевести» for 1.5 s after «Завершить»)
        val inCallNow = if (CallWatch.bound) CallWatch.live else inCall(audio.mode)
        if (!CallWatch.ringing && !inCallNow) wanted = false
        val offer = when {
            session?.kind == "call" -> null
            CallWatch.ringing && !wanted -> Offer.ANSWER
            inCallNow && !wanted -> Offer.START
            else -> null
        }
        if (offer != state.offer) {
            state.offer = offer
            Trace.event("call_offer", "offer" to offer?.name, "watch_bound" to CallWatch.bound, "audio_mode" to audio.mode)
            changed()
        }
    }

    /** The floating «Ответить с Тиргум»: answers the ringing call; its session begins when the call's audio does. */
    fun answerWithTirgum() {
        wanted = true
        val how = when {
            runCatching { CallWatch.answer() }.onFailure { Trace.error("answer", it) }.getOrDefault(false) -> "telecom call"
            answerByTelecom() -> "telecom manager"
            else -> null
        }
        Trace.event("answer", "how" to how, "watch_bound" to CallWatch.bound)
        if (how == null) {
            wanted = false
            state.note = "Не получилось ответить отсюда. Ответь на звонилке и нажми «Перевести»"
        }
        if (inCall(audio.mode)) callStarted()
        callsChanged()
    }

    /** TelecomManager.acceptRingingCall: the shell grants ANSWER_PHONE_CALLS with the call's access (Shizuku). */
    private fun answerByTelecom(): Boolean = runCatching {
        if (app.checkSelfPermission(Manifest.permission.ANSWER_PHONE_CALLS) != PackageManager.PERMISSION_GRANTED) return false
        @Suppress("DEPRECATION")
        app.getSystemService(android.telecom.TelecomManager::class.java).acceptRingingCall()
        true
    }.onFailure { Trace.error("answer_telecom", it) }.getOrDefault(false)

    /** The floating «Перевести» during a call answered as usual or dialed. */
    fun translateCall() {
        wanted = true
        Trace.event("translate_call", "audio_mode" to audio.mode, "watch_live" to CallWatch.live)
        callStarted()
    }

    /** A phone call's audio started (the call service saw the audio mode change): translated only when [wanted]. */
    fun callAudio() {
        if (wanted || session?.kind == "call") callStarted()
        callsChanged()
    }

    /** Starts the call's session (the floating buttons, «Звонок» on the Mac screen). */
    fun callStarted() {
        wanted = true
        if (session?.kind == "call") return
        if (session != null) stopSession()
        // a new call begins with my microphone on, as the dialer's does
        state.micOff = false
        begin("call")
        openLive()
    }

    /**
     * The call's translation screen in front at once (10.12, Igor: «при звонке плавающее окно не нужно, сразу
     * открывается полный экран перевода»): an incoming call once answered (the audio mode turns to a call then), an
     * outgoing one as it dials, over the lock screen too. Android lets the app start it from the background because
     * it may draw over other apps.
     */
    private fun openLive() {
        if (activityVisible) return
        val ok = runCatching {
            app.startActivity(android.content.Intent(app, MainActivity::class.java).apply {
                flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(MainActivity.EXTRA_SCREEN, "live")
            })
        }.onFailure { Trace.error("open_live", it) }.isSuccess
        Trace.event("open_live", "ok" to ok, "overlay_allowed" to Settings.canDrawOverlays(app))
    }

    /** The phone call ended. */
    fun callEnded() {
        wanted = false
        if (session?.kind == "call") stopSession()
        callsChanged()
    }

    override fun startMic() {
        if (!state.micAllowed) {
            state.note = "Нужен доступ к микрофону"
            return
        }
        if (inCall(audio.mode)) {
            callStarted()
            return
        }
        if (session != null) return
        begin("mic")
    }

    private fun begin(kind: String) {
        val id = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val s = History.Session(id, kind, System.currentTimeMillis())
        if (kind == "call") s.otherGender = MacLink.otherGender
        session = s
        startedAt = SystemClock.elapsedRealtime()
        menu.reset()
        state.cards.clear()
        state.menu.clear()
        state.elapsed = 0
        state.session = SessionUi(kind, if (kind == "call") "Звонок" else "Микрофон", s.startMs)
        if (state.testArmed && kind == "call") Trace.event("test_call", "armed" to true)
        CallService.update(app, mic = kind == "mic")
        // 0.37.0 (T-737, the call to *3555 of 16.12): the Mac hears and translates every session; the phone's own
        // recognizer no longer takes the call's audio, so the call's screen shows what the Mac sends
        ruVoice.reset()
        if (kind == "call" && state.relayOut != "off") relay(s, state.relayOut)
        MacLink.start(app, if (kind == "call") MacLink.Source.CALL else MacLink.Source.MIC, macSink(s))
        Trace.event("session_begin", "id" to id, "kind" to kind, "on" to "mac")
        changed()
    }

    /**
     * The other side through the app while session `s` lasts (trial 16.12, back in 0.53.4). The shell needs a «yes» each
     * 2 s; the state and both sides' levels go to the log each 2 s.
     */
    @Volatile private var relayThread: Thread? = null

    private fun relay(s: History.Session, choice: String) {
        val before = relayThread
        relayThread = thread(name = "relay") {
            // the previous output's loop ends (its choice changed) and turns the redirect off; then this one starts
            before?.join(3000)
            if (choice == "off") { Trace.event("relay", "result" to calls.redirect(false, 0), "why" to "off"); return@thread }
            relayLoop(s, choice.toInt())
        }
    }

    private fun relayLoop(s: History.Session, out: Int) {
        var on = false
        var tries = 0
        while (session === s && state.relayOut == out.toString()) {
            val r = calls.redirect(true, out)
            if (!on || !r.startsWith("уже")) Trace.event("relay", "out" to out, "result" to r)
            if (!on) main.post {
                // what happened, in words on the call's screen (the trial is otherwise silent when it fails)
                state.note = if (r.startsWith("вкл")) "Собеседник через приложение: ${r.substringAfter("(").substringBefore(")")}"
                    else "Через приложение не вышло: ${r.take(80)}"
            }
            if (r.startsWith("вкл") && !on) {
                on = true
                Trace.event("relay_volume", "result" to calls.relayVolume(state.relayGain.toFloatOrNull() ?: 1f))
            }
            if (!r.startsWith("вкл") && !r.startsWith("уже") && ++tries >= 5) break
            Thread.sleep(2000)
            Trace.event("relay_info", "line" to calls.relayInfo())
        }
        if (on) {
            Trace.event("relay", "out" to out, "result" to calls.redirect(false, out))
            if (session === s) main.post { state.note = "Звонок снова как обычно" }
        }
    }

    /** The Mac's side of session `s`: its phrases become the screen's cards and the history's lines. */
    private fun macSink(s: History.Session) = object : MacLink.Sink {
        override fun final(line: MacLink.Line) {
            if (session !== s) return
            val at = (SystemClock.elapsedRealtime() - startedAt) / 1000.0 - (line.latencyS ?: 0.0)
            val side = if (s.kind == "call") "other" else "mic"
            val old = state.cards.indexOfFirst { it.id == line.id }
            val words = line.he.split(' ').filter { it.isNotBlank() }
            val card = CardUi(line.id, words, words.size, line.ru, open = false,
                at = if (old >= 0) state.cards[old].at else at.coerceAtLeast(0.0), side = side, final = true)
            if (old >= 0) state.cards[old] = card else addCard(card)
            // the other side's final translation, read to me when «Озвучка» is on (16.12)
            if (state.speakRu && s.kind == "call")
                ruVoice.say(line.id, line.ru, ruVoice.voiceFor(MacLink.gender, state.voiceF, state.voiceM), inCall = true)
            // the microphone (17.12, Igor: «озвучку для режима диктофона, слушать в наушниках»): only into headphones,
            // never the loudspeaker, which the same microphone would hear again
            if (state.speakRu && s.kind != "call" && state.voiceEngine != "blue") {
                if (headphones()) ruVoice.say(line.id, line.ru, ruVoice.voiceFor(MacLink.gender, state.voiceF, state.voiceM), inCall = false)
                else if (state.note == null) { state.note = "Озвучка играет только в наушники: подключи их"; changed() }
            }
            if (menu.update(card.id, card.hebrew, card.russian, card.at, null)) {
                state.menu.clear()
                state.menu.addAll(menu.list.map { MenuItemUi(it.digit, it.label, it.hebrew, it.card == menu.lastCard) })
            }
            if (line.he.any { it.isLetterOrDigit() }) {
                val h = History.Line(line.id, side, card.at, line.he, line.ru, true, "he", line.he)
                val i = s.lines.indexOfFirst { it.id == line.id && it.side == side }
                if (i >= 0) s.lines[i] = h else s.lines += h
            }
        }

        override fun voice(id: Int, pcm: ByteArray, rate: Int) {
            // BlueTTS's reading (17.12): the microphone only, into headphones only
            if (session !== s || !state.speakRu || state.voiceEngine != "blue" || s.kind == "call") return
            if (headphones()) bluePlayer.play(pcm, rate)
        }

        override fun draft(line: MacLink.Line) {
            if (session !== s) return
            val old = state.cards.indexOfFirst { it.id == line.id }
            if (old >= 0 && state.cards[old].final) return
            val at = (SystemClock.elapsedRealtime() - startedAt) / 1000.0
            val words = line.he.split(' ').filter { it.isNotBlank() }
            val card = CardUi(line.id, words, words.size, line.ru, open = false,
                at = if (old >= 0) state.cards[old].at else at, side = if (s.kind == "call") "other" else "mic", final = false)
            if (old >= 0) state.cards[old] = card else addCard(card)
        }

        override fun settled(id: Int) {
            if (session !== s) return
            val old = state.cards.indexOfFirst { it.id == id }
            if (old >= 0 && !state.cards[old].final) state.cards.removeAt(old)
        }

        override fun input(label: String?) {
            if (session !== s) return
            state.session = state.session?.copy(input = label)
            changed()
        }
    }

    /** A card in the order of the phrases: a final may come after a later phrase's draft. */
    private fun addCard(card: CardUi) {
        val at = state.cards.indexOfFirst { it.id > card.id }
        if (at >= 0) state.cards.add(at, card) else state.cards.add(card)
        while (state.cards.size > 200) state.cards.removeAt(0)
    }

    override fun ruVoices(): List<String> = ruVoice.choices()

    override fun hearVoice(gender: String) = ruVoice.hear(ruVoice.voiceFor(gender, state.voiceF, state.voiceM))

    /** The 👩/👨 button (0.39.0): "f", "m" or "" (the Mac guesses). Goes to the Mac at once; a call keeps it in its history. */
    override fun setOtherGender(gender: String) {
        val from = MacLink.otherGender
        MacLink.chooseOtherGender(gender)
        if (from == MacLink.otherGender) return
        session?.takeIf { it.kind == "call" }?.otherGender = MacLink.otherGender
        Trace.event("other_gender", "from" to from, "to" to MacLink.otherGender, "in_call" to (session?.kind == "call"))
    }

    override fun startCall() {
        if (session?.kind == "call") return
        callStarted()
    }

    override fun stopSession() {
        val s = session ?: return
        session = null
        ruVoice.stop()
        if (state.relayOut != "off") thread { Trace.event("relay", "result" to calls.redirect(false, 0), "why" to "session end") }
        state.lastCall = if (s.kind == "call") s.id else null
        state.lastTitle = state.session?.title ?: "Звонок"
        lastSession = s
        state.session = null
        MacLink.stop()
        MacLink.chooseOtherGender(MacLink.NEW_CALL_GENDER)   // the next call starts afresh; this one keeps its gender in history
        changed()
        thread(name = "session-stop") {
            s.endMs = System.currentTimeMillis()
            Trace.event("session_end", "id" to s.id, "kind" to s.kind, "seconds" to s.seconds, "lines" to s.lines.size)
            main.post {
                if (state.testArmed && s.kind == "call") {
                    state.testArmed = false
                    state.testHeard = s.lines.isNotEmpty()
                    Trace.event("test_call", "heard" to state.testHeard, "lines" to s.lines.size)
                }
                keep(s)
                CallService.update(app)
            }
        }
    }

    private fun keep(s: History.Session) {
        if (s.lines.isEmpty() && s.seconds < 3) return   // nothing was heard: no history line
        thread(name = "history-save") { runCatching { history.save(s) }.onFailure { Trace.error("history_save", it) } }
        val at = state.history.indexOfFirst { it.id == s.id }
        if (at >= 0) state.history[at] = s else state.history.add(0, s)
        // the same object set again is no change to the list: the call's screen would keep the old lines
        state.historyVersion++
        // a call's transcript opens by itself when it ends (17.12, Igor: no «Сохранить · Отправить · Готово» first)
        if (s.kind == "call" && state.lastCall == s.id) { state.lastCall = null; state.route = "call:${s.id}" }
    }

    override fun togglePause() {
        MacLink.paused = !MacLink.paused
        state.session = state.session?.copy(paused = MacLink.paused)
    }

    override fun toDialer() {
        sendToBack?.invoke()
    }

    /** Wired, USB or Bluetooth headphones are connected. */
    private fun headphones(): Boolean {
        val audio = app.getSystemService(android.media.AudioManager::class.java) ?: return false
        val kinds = setOf(android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES, android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET,
            android.media.AudioDeviceInfo.TYPE_USB_HEADSET, android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            android.media.AudioDeviceInfo.TYPE_BLE_HEADSET)
        return audio.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS).any { it.type in kinds }
    }

    override fun hangUp() {
        val ok = runCatching { CallWatch.hangUp() }.onFailure { Trace.error("hang_up", it) }.getOrDefault(false)
        Trace.event("hang_up", "ok" to ok, "watch_bound" to CallWatch.bound, "audio_mode" to audio.mode)
        // no call left to end, only our session (the call ended already): end the session, no error
        if (!ok && session?.kind == "call" && !CallWatch.live) { stopSession(); return }
        if (!ok) { state.note = "Не получилось завершить звонок отсюда. Заверши его на звонилке"; changed() }
    }

    override fun press(digit: Char, fromApp: Boolean) {
        val s = session ?: return
        val item = state.menu.firstOrNull { it.digit == digit }
        // A tone straight into the call (CallWatch, Telecom's call); the app no longer jumps to the dialer (17.12, Igor:
        // «свою клаву, чтобы не прыгать»). Without Telecom's call (CallWatch not bound): a key to the window in front.
        thread(name = "dtmf") {
            val tone = runCatching { CallWatch.dtmf(digit) }.onFailure { Trace.error("dtmf_tone", it) }.getOrDefault(false)
            val ok = tone || (!fromApp && calls.isConnected && calls.key(digit))
            Trace.event("dtmf", "digit" to digit.toString(), "ok" to ok, "how" to (if (tone) "tone" else "key"),
                "watch_bound" to CallWatch.bound, "error" to calls.lastError.ifEmpty { null })
            main.post {
                val at = (SystemClock.elapsedRealtime() - startedAt) / 1000.0
                if (ok) s.presses += History.Press(digit, item?.label ?: "", at)
                state.note = if (ok) null else "Не получилось нажать $digit: нет доступа к звонку. Нажми $digit на звонилке"
                if (ok && item != null) { menu.reset(); state.menu.clear() }
                if (!ok) main.postDelayed({ if (state.note?.contains(digit) == true) state.note = null }, 6000)
                changed()
            }
        }
    }

    // ---------- the history screen ----------

    private val names = mutableMapOf<String, String>()

    /** The other side's name from the phone's call log, looked up for the screen only (no number is stored). */
    override fun nameOf(s: History.Session): String? {
        if (s.kind == "mic") return "Микрофон"
        names[s.id]?.let { return it }
        if (!state.callLogAllowed) return null
        val name = runCatching {
            app.contentResolver.query(CallLog.Calls.CONTENT_URI, arrayOf(CallLog.Calls.CACHED_NAME, CallLog.Calls.NUMBER),
                "${CallLog.Calls.DATE} BETWEEN ? AND ?", arrayOf((s.startMs - 120_000).toString(), (s.startMs + 30_000).toString()),
                "${CallLog.Calls.DATE} DESC")?.use { c ->
                if (c.moveToFirst()) c.getString(0)?.takeIf { it.isNotBlank() } ?: c.getString(1)?.takeIf { it.isNotBlank() } else null
            }
        }.getOrNull() ?: return null
        names[s.id] = name
        return name
    }

    /** The call's text, for Android's share sheet: the activity starts it. */
    fun transcript(id: String): String {
        val s = history.get(id) ?: return ""
        val title = nameOf(s) ?: if (s.kind == "call") "Звонок" else "Микрофон"
        val date = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale("ru")).format(Date(s.startMs))
        return CallText.txt(title, date, s)
    }

    var shareText: ((String) -> Unit)? = null
    /** A file in «Загрузки» to share: its address, type and the chooser's title. */
    var shareFile: ((Uri, String, String) -> Unit)? = null

    override fun shareCall(id: String) {
        shareText?.invoke(transcript(id))
    }

    override fun exportCall(id: String, format: String) {
        val s = history.get(id) ?: return
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date(s.startMs))
        val (text, mime) = if (format == "srt") CallText.srt(s) to "application/x-subrip" else transcript(id) to "text/plain"
        try {
            val uri = Trace.download("tirgum-$stamp.$format", mime, text.toByteArray(Charsets.UTF_8))
            Trace.event("call_export", "id" to id, "format" to format, "bytes" to text.length)
            state.note = "Файл tirgum-$stamp.$format в «Загрузках»"
            shareFile?.invoke(uri, mime, if (format == "srt") "Субтитры звонка" else "Текст звонка")
        } catch (e: Throwable) {
            Trace.error("call_export", e, "id" to id)
            state.note = "Файл не сохранился: ${e.message}"
        }
    }

    /** The session just stopped: its history line may still be on its way (the recording closes first). */
    @Volatile private var lastSession: History.Session? = null

    override fun keepCall(id: String) {
        val s = history.get(id) ?: lastSession?.takeIf { it.id == id } ?: return
        s.kept = true
        history.save(s)
        state.historyVersion++
        state.note = "Сохранил текст звонка"
        Trace.event("call_kept", "id" to id)
    }

    override fun deleteCall(id: String) {
        val s = history.get(id) ?: return
        history.delete(id)
        state.history.removeAll { it.id == id }
        Trace.event("history_delete", "id" to id)
    }

    override fun armTest() {
        state.testArmed = true
        state.testHeard = null
        Trace.event("test_call", "armed" to true)
    }

    /**
     * «Очистить журнал» (0.19.3, Igor 01.12): the journals go (asked first on the screen); a new journal begins. Not
     * while the journal is being packed.
     */
    override fun clearLog() {
        if (state.sharing) return
        state.sharing = true
        thread(name = "clear-log") {
            val r = runCatching { Trace.clear() }
            main.post {
                state.sharing = false
                state.logLine = r.fold({ (files, bytes) -> "Журнал очищен: удалено файлов $files, ${"%.1f".format(Locale.US, bytes / 1e6)} МБ" },
                    { "Журнал не очистился: ${it.message}" })
            }
        }
    }

    /** Saves the journal to Downloads/Tirgum, nothing else (the settings, the notification's «Сохранить журнал»). */
    override fun saveLog() = packLog(send = false)

    /** The same, then the share sheet. */
    override fun share() = packLog(send = true)

    private fun packLog(send: Boolean) {
        if (state.sharing) return
        state.sharing = true
        state.logLine = "Собираю журнал…"
        thread(name = "share") {
            try {
                val (saved, bytes) = Trace.pack()
                main.post {
                    state.sharing = false
                    state.logLine = "Сохранён: Загрузки/${Trace.LOG_FOLDER}/${saved.name}, ${"%.1f".format(Locale.US, bytes / 1e6)} МБ до сжатия"
                    state.note = "Журнал сохранён в «Загрузки/${Trace.LOG_FOLDER}»"
                    // also when pressed in the notification, with no window of the app in front
                    if (!send) android.widget.Toast.makeText(app, "Журнал Tirgum сохранён в «Загрузки/${Trace.LOG_FOLDER}»", android.widget.Toast.LENGTH_SHORT).show()
                    if (send) shareFile?.invoke(saved.uri, "application/zip", "Журнал Tirgum")
                }
            } catch (e: Throwable) {
                Trace.error("share_error", e)
                main.post {
                    state.sharing = false
                    state.logLine = "Журнал не собрался: ${e.message}"
                    if (!send) android.widget.Toast.makeText(app, "Журнал не собрался: ${e.message}", android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    companion object {
        /** Switches kept in the app's preferences, not in LiveSettings. */
        val PREF_KNOBS = setOf("me_chosen")
        /** How loud the other side through the app is while the voice reads. */
        const val RELAY_DUCK = 0.2f   // 0.3 until 0.53.5 (Igor 18.12 13:48: «тише на 30 % ещё»)
        fun mb(bytes: Long) = String.format(Locale("ru"), "%.0f МБ", bytes / 1e6)
        fun clock(seconds: Double): String {
            val s = seconds.toLong().coerceAtLeast(0)
            return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
        }
    }
}
