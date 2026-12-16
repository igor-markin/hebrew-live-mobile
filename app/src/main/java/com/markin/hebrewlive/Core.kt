package com.markin.hebrewlive

import android.Manifest
import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.MediaPlayer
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
import com.markin.hebrewlive.ui.SessionUi
import com.markin.hebrewlive.ui.CallAccessUi
import com.markin.hebrewlive.shell.ShellLink
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * The app without its screens: call and microphone sessions with their recording (the Mac hears and translates them,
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
    private val ruVoice = RuVoice(app).also { v -> v.start { main.post { state.tick++ } } }
    init { CallWatch.ended = { main.post { ruVoice.hangUp() } } }
    private val sessionsDir = File(app.getExternalFilesDir(null), "sessions")
    val history = History(File(app.filesDir, "history"))
    private var lastCallAccess: CallAudio.State? = null

    // the session
    private var session: History.Session? = null
    @Volatile private var recorder: Recorder? = null
    @Volatile private var second: CallStream? = null
    private var secondThread: Thread? = null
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
        // 0.26.0 (T-497): the microphone's mute as Android sees it, from any source (a headset's button too)
        runCatching {
            app.registerReceiver(object : android.content.BroadcastReceiver() {
                override fun onReceive(c: Context?, i: android.content.Intent?) {
                    Trace.event("mic_mute_changed", "mute" to audio.isMicrophoneMute, "audio_mode" to audio.mode, "session" to session?.kind)
                }
            }, android.content.IntentFilter(AudioManager.ACTION_MICROPHONE_MUTE_CHANGED), Context.RECEIVER_NOT_EXPORTED)
        }.onFailure { Trace.error("mic_mute_receiver", it) }
        // 0.24.4: are the two sides of a recording kept apart on this phone? (at 16 kbit/s they were one)
        thread(name = "recorder-check") {
            Trace.event("recorder_check", "bit_rate" to Recorder.BIT_RATE, "result" to runCatching { Recorder.stereoCheck() }.getOrElse { "ошибка: $it" })
        }
        refreshAll()
        thread(name = "clean-up") { cleanUp() }
        main.postDelayed(object : Runnable {
            override fun run() {
                everySecond()
                main.postDelayed(this, 1000)
            }
        }, 1000)
        thread(name = "retention") { expire() }
        com.markin.hebrewlive.ui.pressFromOverlay = { digit -> press(digit, fromApp = false) }
        Sim.ended = { main.post { if (session?.sim == true) { Trace.event("sim_file_ended"); stopSession() } } }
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
            CallAudio.State.NOT_PAIRED -> CallAccessUi.NOT_PAIRED
            CallAudio.State.OFF -> CallAccessUi.OFF
        }
        state.callAccessError = calls.startError
        state.canSwitchWireless = ShellLink.canSwitchWireless(app)
        if (s != lastCallAccess) {
            lastCallAccess = s
            Trace.event("call_access", "state" to s.name, "error" to calls.startError.ifEmpty { null })
        }
        // paired but not running (after a reboot, an update): start it, at most once a minute
        if (s == CallAudio.State.OFF) calls.bind()
    }

    override fun startCallAccess() {
        calls.bind(force = true)
        refreshCallAccess()
    }

    private fun everySecond() {
        refreshCallAccess()
        state.overlayAllowed = Settings.canDrawOverlays(app)
        session?.let {
            state.elapsed = (System.currentTimeMillis() - it.startMs) / 1000
            // the other side's name or number as soon as Telecom has the call (it may come a moment after the start)
            if (it.kind == "call" && !it.sim) CallWatch.who?.let { who -> if (state.session?.title != who) state.session = state.session?.copy(title = who) }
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
        state.autostart = prefs.getBoolean("autostart", true)
        state.overlayOn = prefs.getBoolean("overlay", true)
        state.record = prefs.getBoolean("record", true)
        state.keepDays = prefs.getInt("keep_days", 30)
        state.showHebrew = prefs.getBoolean("show_hebrew", true)
        state.speakRu = prefs.getBoolean("speak_ru", false)
        state.voiceF = prefs.getString("voice_f", "") ?: ""
        state.voiceM = prefs.getString("voice_m", "") ?: ""
        state.voiceRate = prefs.getString("voice_rate", "1.5") ?: "1.5"
        state.voiceVolume = prefs.getString("voice_volume", "1.0") ?: "1.0"
        state.voiceDuck = prefs.getString("voice_duck", "1.0") ?: "1.0"
        state.voiceRoute = prefs.getString("voice_route", "call") ?: "call"
        state.relayOut = prefs.getString("relay_out", "off") ?: "off"
        state.relayGain = prefs.getString("relay_gain", "1.0") ?: "1.0"
        mixVoice()
        state.textSize = prefs.getString("text_size", "large") ?: "large"
    }

    private fun mixVoice() {
        ruVoice.mix = Mix(state.voiceRate.toFloatOrNull() ?: 1.5f, state.voiceVolume.toFloatOrNull() ?: 1f,
            state.voiceDuck.toFloatOrNull() ?: 1f, state.voiceRoute,
            // while the call goes through the app the voice goes where the other side does
            relay = state.relayOut.takeIf { it != "off" } ?: "")
    }

    val autostart: Boolean get() = state.autostart
    val setupWasDone: Boolean get() = prefs.getBoolean("setup_done", false)

    override fun setupDone() {
        prefs.edit().putBoolean("setup_done", true).apply()
    }

    override fun setPref(name: String, value: String) {
        Trace.event("prefs", "changed" to name, "to" to value)
        when (name) {
            "autostart" -> { prefs.edit().putBoolean(name, value.toBoolean()).apply(); state.autostart = value.toBoolean(); CallService.update(app) }
            "overlay" -> { prefs.edit().putBoolean(name, value.toBoolean()).apply(); state.overlayOn = value.toBoolean(); changed() }
            "record" -> { prefs.edit().putBoolean(name, value.toBoolean()).apply(); state.record = value.toBoolean() }
            "keep_days" -> { prefs.edit().putInt(name, value.toInt()).apply(); state.keepDays = value.toInt(); thread { expire() } }
            "show_hebrew" -> { prefs.edit().putBoolean(name, value.toBoolean()).apply(); state.showHebrew = value.toBoolean() }
            "text_size" -> { prefs.edit().putString(name, value).apply(); state.textSize = value }
            "speak_ru" -> {
                prefs.edit().putBoolean(name, value.toBoolean()).apply(); state.speakRu = value.toBoolean()
                if (!state.speakRu) ruVoice.stop()
            }
            "voice_f" -> { prefs.edit().putString(name, value).apply(); state.voiceF = value }
            "voice_m" -> { prefs.edit().putString(name, value).apply(); state.voiceM = value }
            "relay_out" -> {
                prefs.edit().putString(name, value).apply(); state.relayOut = value
                // at once, also in the middle of a call (16.12 15:27: Igor switched it during the call and nothing
                // happened, as it began only with a session); the old output ends first
                val s = session
                if (s != null && s.kind == "call" && !s.sim) relay(s, value) else if (value == "off") thread { calls.redirect(false, 0) }
                mixVoice()
            }
            "relay_gain" -> {
                prefs.edit().putString(name, value).apply(); state.relayGain = value
                thread { Trace.event("relay_volume", "result" to calls.relayVolume(value.toFloatOrNull() ?: 1f)) }
            }
            "voice_rate", "voice_volume", "voice_duck", "voice_route" -> {
                prefs.edit().putString(name, value).apply()
                when (name) {
                    "voice_rate" -> state.voiceRate = value
                    "voice_volume" -> state.voiceVolume = value
                    "voice_duck" -> state.voiceDuck = value
                    else -> state.voiceRoute = value
                }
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

    /**
     * Once on this phone (0.38.0, T-737: the Mac recognizes and translates): the models the phone downloaded for its
     * own recognizer and translator, the temporary files of what the app no longer does, and the saved choices that
     * went with them ([Cleanup]). Safe to run again; the mark is set only when it went through.
     */
    private fun cleanUp() {
        if (prefs.getBoolean("cleanup_1216", false)) return
        val done = runCatching { Cleanup.run(app.getExternalFilesDir(null), app.cacheDir) }
            .onFailure { Trace.error("cleanup", it) }.getOrNull() ?: return
        prefs.edit().apply { for (k in OLD_PREFS) remove(k); putBoolean("cleanup_1216", true) }.apply()
        knobs.edit().apply { for (k in knobs.all.keys) if (k.removePrefix("knob_") !in LiveSettings.snapshot().keys) remove(k) }.apply()
        Trace.event("cleanup", "freed" to done.freed, "removed" to done.removed)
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

    /** A phone call started (the call service saw the audio mode change). */
    fun callStarted() {
        // a real call during «Пробный звонок» (0.26.0) ends the sim and is translated
        if (session?.sim == true) stopSession()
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
        if (activityVisible || session?.sim == true) return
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
        if (session?.kind == "call" && session?.sim != true) stopSession()
    }

    // ---------- «Пробный звонок» (0.26.0) ----------

    private val simDir get() = File(app.getExternalFilesDir(null), "sim").apply { mkdirs() }

    /**
     * The sources: files put into `files/sim` (a call recording, any audio), and the newest sessions' WAVs (what the
     * engine heard of the other side).
     */
    override fun refreshSim() {
        thread(name = "sim-list") {
            val out = ArrayList<com.markin.hebrewlive.ui.SimSourceUi>()
            for (f in simDir.listFiles().orEmpty().filter { it.isFile }.sortedByDescending { it.lastModified() })
                out += com.markin.hebrewlive.ui.SimSourceUi("file:${f.name}", f.name, "Файл, ${mb(f.length())}")
            for (f in sessionsDir.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".wav") && it.length() > 32_000 }
                .sortedByDescending { it.name }.take(15))
                out += com.markin.hebrewlive.ui.SimSourceUi("session:${f.name}", "Сессия ${f.nameWithoutExtension}",
                    "Собеседник, как его услышало приложение: ${f.length() / 2 / AudioInput.RATE / 60} мин ${f.length() / 2 / AudioInput.RATE % 60} с")
            main.post { state.simSources = out }
        }
    }

    override fun startSim(id: String) {
        if (session != null) { state.note = "Сначала закончи текущий перевод"; return }
        if (inCall(audio.mode)) { state.note = "Идёт настоящий звонок"; return }
        if (!state.micAllowed) { state.note = "Нужен доступ к микрофону"; return }
        thread(name = "sim-start") {
            val file = when {
                id.startsWith("file:") -> File(simDir, id.removePrefix("file:"))
                id.startsWith("session:") -> File(sessionsDir, id.removePrefix("session:"))
                else -> null
            }
            if (file == null || !file.isFile) { main.post { state.simNote = "Файла нет: $id" }; return@thread }
            main.post {
                if (session != null) return@post
                state.simNote = ""
                Sim.start(file)
                callStarted()
            }
        }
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
        s.sim = kind == "call" && Sim.on
        if (kind == "call") s.otherGender = MacLink.otherGender
        session = s
        startedAt = SystemClock.elapsedRealtime()
        menu.reset()
        state.cards.clear()
        state.menu.clear()
        state.elapsed = 0
        val record = kind == "call" && state.record
        state.session = SessionUi(kind, if (s.sim) "Пробный звонок" else if (kind == "call") "Звонок" else "Микрофон", s.startMs,
            recording = record, sim = s.sim)
        if (state.testArmed && kind == "call") Trace.event("test_call", "armed" to true)
        CallService.update(app, mic = kind == "mic")
        if (record) {
            val r = Recorder(app, if (s.sim) "HebrewLive-sim-$id" else "HebrewLive-$id")
            if (r.start()) {
                recorder = r
                secondThread = thread(name = "uplink") {
                    try { uplinkLoop(r) } catch (e: Throwable) { Trace.error("uplink", e) }
                }
            } else {
                state.session = state.session?.copy(recording = false)
                state.note = "Запись не началась: ${r.error}"
            }
        }
        // 0.37.0 (T-737, the call to *3555 of 16.12): the Mac hears and translates every session; the phone's own
        // recognizer no longer takes the call's audio, so the call's screen shows what the Mac sends
        ruVoice.reset()
        if (kind == "call" && !s.sim && state.relayOut != "off") relay(s, state.relayOut)
        MacLink.start(app, if (kind == "call") MacLink.Source.CALL else MacLink.Source.MIC, macSink(s))
        Trace.event("session_begin", "id" to id, "kind" to kind, "record" to record, "on" to "mac")
        changed()
    }

    /**
     * Trial 16.12 (T-737): the call through the app while session `s` lasts. The shell needs a «yes» each 2 s; the state
     * and both sides' levels go to the log each 2 s.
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
                ruVoice.say(line.id, line.ru, ruVoice.voiceFor(MacLink.otherGender, state.voiceF, state.voiceM), inCall = true)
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

        override fun audio(block: ShortArray, n: Int) {
            recorder?.left(block, n)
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
        if (session?.kind == "call" && session?.sim != true) return
        callStarted()
    }

    @Volatile private var voipProbeAt = 0L

    /**
     * The audio mode became MODE_IN_COMMUNICATION (a VoIP call) and nothing of ours runs (0.26.0, T-497: «обработка
     * звонков из приложений: whatsapp и telegram», research only): after 5 s, each capture source for 2 s as the shell.
     */
    fun voipSeen() {
        val now = SystemClock.elapsedRealtime()
        if (session != null || now - voipProbeAt < 120_000) return
        voipProbeAt = now
        Trace.event("voip_seen", "audio_mode" to audio.mode)
        thread(name = "voip-probe") {
            Thread.sleep(5_000)
            if (audio.mode != AudioManager.MODE_IN_COMMUNICATION) { Trace.event("voip_probe", "skipped" to "mode ${audio.mode}"); return@thread }
            val out = calls.captureProbe(2_000)
            Trace.event("voip_probe", "result" to (out ?: "нет служебного процесса")?.lines())
        }
    }

    /** My own voice for the recording, while the call session runs; tries again if it was not given at once. */
    private fun uplinkLoop(r: Recorder) {
        // «Пробный звонок» (0.26.0): the other side is a file, there is no call to take my side from
        if (Sim.on) return
        var tries = 0
        while (recorder === r && tries < 10) {
            if (calls.state() == CallAudio.State.READY && calls.isConnected) {
                val s = calls.openSecond()
                if (s != null) {
                    second = s
                    Trace.event("uplink", "opened" to true)
                    main.post { state.session = state.session?.copy(bothSides = true) }
                    val block = ShortArray(AudioInput.RATE / 10)
                    // stopSession() closes the stream under a blocking read: that ends the loop, it is not an error.
                    while (recorder === r) {
                        val n = try { s.read(block) } catch (e: java.io.IOException) { if (recorder === r) Trace.event("uplink", "error" to e.toString()); -1 }
                        if (n < 0) break
                        r.right(block, n)
                    }
                    runCatching { s.close() }
                    second = null
                    if (recorder !== r) return
                    main.post { state.session = state.session?.copy(bothSides = false) }
                } else {
                    Trace.event("uplink", "opened" to false, "error" to calls.lastError)
                }
            }
            tries++
            Thread.sleep(2000)
        }
    }

    override fun stopSession() {
        val s = session ?: return
        session = null
        ruVoice.stop()
        if (state.relayOut != "off") thread { Trace.event("relay", "result" to calls.redirect(false, 0), "why" to "session end") }
        if (s.sim) Sim.stop("закончен")
        val r = recorder
        recorder = null
        val sec = second
        state.lastCall = if (s.kind == "call" && !s.sim) s.id else null
        state.lastTitle = state.session?.title ?: "Звонок"
        lastSession = s
        state.session = null
        MacLink.stop()
        MacLink.chooseOtherGender(MacLink.NEW_CALL_GENDER)   // the next call starts afresh; this one keeps its gender in history
        changed()
        thread(name = "session-stop") {
            runCatching { sec?.close() }
            secondThread?.join(2000)
            if (r != null) {
                // A failure here must not cost the call's history: the texts are kept whatever the recording does.
                runCatching {
                    val uri = r.finish()
                    s.recording = uri?.toString()
                    s.sides = if (r.hasRight) "both" else "other"
                    s.peaksOther = r.peaksLeft()
                    s.peaksMe = if (r.hasRight) r.peaksRight() else ByteArray(0)
                    s.loudestDb = r.loudestDb
                }.onFailure { Trace.error("recorder_finish", it) }
            }
            s.endMs = System.currentTimeMillis()
            Trace.event("session_end", "id" to s.id, "kind" to s.kind, "seconds" to s.seconds, "recording" to (s.recording != null),
                "sides" to s.sides, "lines" to s.lines.size)
            main.post {
                if (state.testArmed && s.kind == "call") {
                    state.testArmed = false
                    state.testHeard = s.lines.isNotEmpty() || s.loudestDb > -45
                    Trace.event("test_call", "heard" to state.testHeard, "loudest_db" to s.loudestDb, "lines" to s.lines.size)
                }
                keep(s)
                CallService.update(app)
            }
        }
    }

    private fun keep(s: History.Session) {
        if (s.lines.isEmpty() && s.recording == null && s.seconds < 3) return   // nothing was heard: no history line
        thread(name = "history-save") { runCatching { history.save(s) }.onFailure { Trace.error("history_save", it) } }
        val at = state.history.indexOfFirst { it.id == s.id }
        if (at >= 0) state.history[at] = s else state.history.add(0, s)
        // the same object set again is no change to the list: the call's screen would keep the old lines
        state.historyVersion++
    }

    override fun togglePause() {
        MacLink.paused = !MacLink.paused
        state.session = state.session?.copy(paused = MacLink.paused)
    }

    override fun toDialer() {
        sendToBack?.invoke()
    }

    override fun press(digit: Char, fromApp: Boolean) {
        val s = session ?: return
        val item = state.menu.firstOrNull { it.digit == digit }
        // A tone straight into the call when Telecom gave us the call (CallWatch); otherwise a key to the dialer in
        // front, which the dialer may ignore (Pixel 28.11: «ok», but the answering machine said «לא הוקש מספר»).
        val direct = CallWatch.active != null
        if (fromApp && !direct) sendToBack?.invoke()
        thread(name = "dtmf") {
            val tone = direct && runCatching { CallWatch.dtmf(digit) }.onFailure { Trace.error("dtmf_tone", it) }.getOrDefault(false)
            if (!tone && fromApp && !direct) Thread.sleep(700)   // the dialer comes to the front first: the key goes to the window in front
            // «Пробный звонок» (0.26.0): no call to press in; the journal has the press
            val ok = tone || Sim.on || (calls.isConnected && calls.key(digit))
            Trace.event("dtmf", "digit" to digit.toString(), "ok" to ok, "how" to (if (tone) "tone" else if (Sim.on) "sim" else "key"),
                "watch_bound" to CallWatch.bound, "error" to calls.lastError.ifEmpty { null })
            main.post {
                val at = (SystemClock.elapsedRealtime() - startedAt) / 1000.0
                s.presses += History.Press(digit, item?.label ?: "", at)
                state.note = if (ok) "Нажал $digit. Если меню не ответило, нажми $digit на звонилке"
                else "Не получилось нажать $digit. Нажми $digit на звонилке"
                menu.reset()
                state.menu.clear()
                main.postDelayed({ if (state.note?.contains(digit) == true) state.note = null }, 6000)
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

    private var player: MediaPlayer? = null
    private var playerId: String? = null

    override fun play(id: String, at: Double?) {
        val s = history.get(id) ?: return
        val address = s.recording ?: return
        if (playerId == id && at == null) {
            val p = player ?: return
            if (p.isPlaying) { p.pause(); state.playing = null } else { p.start(); state.playing = id; tickPlayer() }
            return
        }
        try {
            if (playerId != id) {
                player?.release()
                player = MediaPlayer().apply {
                    setDataSource(app, Uri.parse(address))
                    prepare()
                    setOnCompletionListener { state.playing = null }
                }
                playerId = id
            }
            val p = player!!
            if (at != null) p.seekTo((at * 1000).toInt().coerceAtLeast(0))
            p.start()
            state.playing = id
            tickPlayer()
        } catch (e: Throwable) {
            Trace.error("play", e)
            state.note = "Запись не открылась"
        }
    }

    override fun seek(id: String, delta: Double) {
        val p = player ?: return
        if (playerId != id) return
        p.seekTo((p.currentPosition + (delta * 1000).toInt()).coerceIn(0, p.duration))
        state.playPosition = p.currentPosition / 1000.0
    }

    private fun tickPlayer() {
        main.postDelayed({
            val p = player ?: return@postDelayed
            state.playPosition = runCatching { p.currentPosition / 1000.0 }.getOrDefault(0.0)
            if (state.playing != null) tickPlayer()
        }, 250)
    }

    override fun leaveCall() = stopPlayer()

    /** Stops playing when the call's screen closes. */
    fun stopPlayer() {
        player?.release()
        player = null
        playerId = null
        state.playing = null
        state.playPosition = 0.0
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
            val uri = Trace.download("hebrew-live-$stamp.$format", mime, text.toByteArray(Charsets.UTF_8))
            Trace.event("call_export", "id" to id, "format" to format, "bytes" to text.length)
            state.note = "Файл hebrew-live-$stamp.$format в «Загрузках»"
            shareFile?.invoke(uri, mime, if (format == "srt") "Субтитры звонка" else "Текст звонка")
        } catch (e: Throwable) {
            Trace.error("call_export", e, "id" to id)
            state.note = "Файл не сохранился: ${e.message}"
        }
    }

    /**
     * The call has sound to save: "call" (its recording, both sides), "mix" (both sides as one track, when both were
     * recorded) and/or "asr" (what the recognizer heard, debug WAV).
     */
    override fun wavKinds(id: String): List<String> {
        val s = history.get(id) ?: return emptyList()
        return listOfNotNull("call".takeIf { s.recording != null }, "mix".takeIf { s.recording != null && s.sides == "both" },
            "asr".takeIf { File(sessionsDir, "$id.wav").exists() })
    }

    /**
     * «Сохранить запись (.wav)» (0.19.3, Igor 01.12: «скачивание wav записи»): `kind` "call" decodes the call's recording
     * (Opus) to a 16 kHz WAV, stereo when both sides were recorded (the other side left, me right); "asr" copies the
     * debug WAV of the session, the other side exactly as the recognizer heard it (16 kHz mono, lossless); "mix" is
     * the recording with both sides in one mono track (0.34.0, Igor 13.12: «склеить финальную запись»). Into
     * Downloads/Hebrew Live.
     */
    override fun saveWav(id: String, kind: String) {
        val s = history.get(id) ?: return
        if (session?.id == id) { state.note = "Сначала закончи сессию: запись ещё пишется"; return }
        if (state.savingWav != null) return
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date(s.startMs))
        val name = when (kind) {
            "asr" -> "hebrew-live-$stamp-asr.wav"
            "mix" -> "hebrew-live-$stamp-mix.wav"
            else -> "hebrew-live-$stamp.wav"
        }
        state.savingWav = id
        state.note = "Сохраняю $name…"
        thread(name = "save-wav") {
            try {
                var bytes = 0L
                if (kind == "asr") {
                    val f = File(sessionsDir, "$id.wav")
                    if (!f.exists()) throw IllegalStateException("отладочного WAV этой сессии нет (хранится неделю)")
                    Trace.downloadStream(name, "audio/wav") { out -> f.inputStream().use { bytes = it.copyTo(out) } }
                } else {
                    val rec = s.recording ?: throw IllegalStateException("записи нет")
                    val (left, right) = Recorder.decode(app, rec) ?: throw IllegalStateException("запись не читается")
                    val stereo = s.sides == "both" && right.isNotEmpty()
                    Trace.downloadStream(name, "audio/wav") { out ->
                        bytes = if (kind == "mix") Wav.write(out, AudioInput.RATE, if (stereo) Wav.mix(left, right) else left)
                            else Wav.write(out, AudioInput.RATE, left, if (stereo) right else null)
                    }
                }
                Trace.event("call_wav", "id" to id, "kind" to kind, "bytes" to bytes)
                main.post {
                    state.savingWav = null
                    state.note = "Сохранил «Загрузки/${Trace.LOG_FOLDER}/$name», ${"%.1f".format(Locale.US, bytes / 1e6)} МБ"
                }
            } catch (e: Throwable) {
                Trace.error("call_wav", e, "id" to id, "kind" to kind)
                main.post {
                    state.savingWav = null
                    state.note = "WAV не сохранился: ${e.message}"
                }
            }
        }
    }

    /** The session just stopped: its history line may still be on its way (the recording closes first). */
    @Volatile private var lastSession: History.Session? = null

    override fun keepCall(id: String) {
        val s = history.get(id) ?: lastSession?.takeIf { it.id == id } ?: return
        s.kept = true
        history.save(s)
        state.historyVersion++
        state.note = if (s.recording != null || s === lastSession) "Сохранил: запись и текст этого звонка останутся, пока ты их не удалишь"
            else "Сохранил текст звонка. Записи у него нет"
        Trace.event("call_kept", "id" to id)
    }

    override fun deleteCall(id: String) {
        val s = history.get(id) ?: return
        if (playerId == id) stopPlayer()
        s.recording?.let { Recorder.delete(app, it) }
        s.recordingMe?.let { Recorder.delete(app, it) }
        history.delete(id)
        state.history.removeAll { it.id == id }
        Trace.event("history_delete", "id" to id)
    }

    /** Recordings older than the kept days go; their text stays. */
    private fun expire() {
        for (s in history.expired(state.keepDays)) {
            s.recording?.let { Recorder.delete(app, it) }
            s.recording = null
            s.recordingMe?.let { Recorder.delete(app, it) }
            s.recordingMe = null
            history.save(s)
            Trace.event("recording_expired", "id" to s.id)
        }
        // the journal's WAVs of the debug: a week
        sessionsDir.listFiles { f -> f.name.endsWith(".wav") && System.currentTimeMillis() - f.lastModified() > 7 * 86_400_000L }?.forEach { it.delete() }
    }

    override fun armTest() {
        state.testArmed = true
        state.testHeard = null
        Trace.event("test_call", "armed" to true)
    }

    /**
     * «Очистить журнал» (0.19.3, Igor 01.12): the journals and the debug WAVs go (asked first on the screen); a new
     * journal begins. Not while a session runs (its debug WAV is open) or the journal is being packed.
     */
    override fun clearLog() {
        if (session != null) { state.logLine = "Сначала останови перевод: журнал сессии ещё пишется"; return }
        if (state.sharing) return
        state.sharing = true
        thread(name = "clear-log") {
            val r = runCatching { Trace.clear(sessionsDir) }
            main.post {
                state.sharing = false
                state.logLine = r.fold({ (files, bytes) -> "Журнал очищен: удалено файлов $files, ${"%.1f".format(Locale.US, bytes / 1e6)} МБ" },
                    { "Журнал не очистился: ${it.message}" })
            }
        }
    }

    /** Saves the journal to Downloads/Hebrew Live, nothing else (the settings, the notification's «Сохранить журнал»). */
    override fun saveLog() = packLog(send = false)

    /** The same, then the share sheet. */
    override fun share() = packLog(send = true)

    private fun packLog(send: Boolean) {
        if (state.sharing) return
        if (session != null) {
            state.logLine = "Сначала останови перевод, чтобы запись сессии закрылась"
            return
        }
        state.sharing = true
        state.logLine = "Собираю журнал…"
        thread(name = "share") {
            try {
                val (saved, bytes) = Trace.pack(sessionsDir)
                main.post {
                    state.sharing = false
                    state.logLine = "Сохранён: Загрузки/${Trace.LOG_FOLDER}/${saved.name}, ${"%.1f".format(Locale.US, bytes / 1e6)} МБ до сжатия"
                    state.note = "Журнал сохранён в «Загрузки/${Trace.LOG_FOLDER}»"
                    // also when pressed in the notification, with no window of the app in front
                    if (!send) android.widget.Toast.makeText(app, "Журнал Hebrew Live сохранён в «Загрузки/${Trace.LOG_FOLDER}»", android.widget.Toast.LENGTH_SHORT).show()
                    if (send) shareFile?.invoke(saved.uri, "application/zip", "Журнал Hebrew Live")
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
        /**
         * Saved choices of what was taken out: the voices and their speed, the Russian voice for me (0.32.0), the debug
         * WAV of the phone's recognizer (0.38.0).
         */
        private val OLD_PREFS = listOf("voice_he", "voice_ru_f", "voice_ru_m", "voice_en", "voice_speed", "say_to_me", "debug_wav")

        fun mb(bytes: Long) = String.format(Locale("ru"), "%.0f МБ", bytes / 1e6)
        fun clock(seconds: Double): String {
            val s = seconds.toLong().coerceAtLeast(0)
            return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
        }
    }
}
