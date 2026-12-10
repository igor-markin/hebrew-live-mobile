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
import com.markin.hebrewlive.live.Card
import com.markin.hebrewlive.live.Genders
import com.markin.hebrewlive.live.IvrMenu
import com.markin.hebrewlive.live.LiveSettings
import com.markin.hebrewlive.live.LiveText
import com.markin.hebrewlive.live.MenuWords
import com.markin.hebrewlive.ui.AppActions
import com.markin.hebrewlive.ui.AppState
import com.markin.hebrewlive.ui.CardUi
import com.markin.hebrewlive.ui.SpeechUi
import com.markin.hebrewlive.ui.langLabel
import com.markin.hebrewlive.ui.MenuItemUi
import com.markin.hebrewlive.ui.ModelUi
import com.markin.hebrewlive.ui.SessionUi
import com.markin.hebrewlive.ui.CallAccessUi
import com.markin.hebrewlive.shell.ShellLink
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * The app without its screens: models, the live engine, call sessions with their recording, the answering
 * machine's menu and the history. One per process ([HebrewLiveApp]): the call service, the panel over the
 * dialer and the activity all use it, so the models stay loaded while the service waits for a call.
 */
class Core(private val app: Application) : LiveEngine.Listener, AppActions {
    private val main = Handler(Looper.getMainLooper())
    val state = AppState()
    private val prefs = app.getSharedPreferences("app", Context.MODE_PRIVATE)
    /** The control panel's switches, saved by 0.9.x under the activity's own preferences. */
    private val knobs = app.getSharedPreferences("MainActivity", Context.MODE_PRIVATE)
    private val audio = app.getSystemService(AudioManager::class.java)
    val store = ModelStore(app)
    val pack = SpeechPack(app)
    private val callVoice = CallVoice(app)
    /** The phone's voice to me alone: the other side's translation in Russian (0.22.3); its own engine. */
    private val meVoice = CallVoice(app)
    /** The Russian said to me, synthesized again for the recording (0.24.4): an engine of its own. */
    private val recVoice = CallVoice(app)
    /** The call's second recording: my microphone and the Russian said to me (0.24.4). */
    @Volatile private var meTracks: TrackTimeline? = null
    private val recSynth = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "rec-synth") }
    /** Cards of this call already said to me. */
    private val saidToMe = java.util.Collections.synchronizedSet(HashSet<Int>())
    @Volatile private var packBusy = false
    val calls = CallAudio(app)
    private val sessionsDir = File(app.getExternalFilesDir(null), "sessions")
    val engine = LiveEngine(app.assets, audio, calls, sessionsDir, this)
    /** My Russian speech in Hebrew into the call (0.22). */
    val ruPack = VoskPack(app)
    /** The other side's English recognizer (0.25.0), downloaded on a press. */
    val enPack = VoskPack(app, VoskPack.EN)
    @Volatile private var enPackBusy = false
    @Volatile private var ruPackBusy = false
    /** BlueTTS (0.23): my own voice and its men's voices in Hebrew, offline. */
    val blue = com.markin.hebrewlive.blue.BlueVoice(app)
    private val myVoice = MyVoice(callVoice, calls, engine, ruPack, object : MyVoice.Listener {
        override fun onMode(mode: MyVoice.Mode, line: String) {
            main.post {
                state.mineMode = mode.name.lowercase()
                state.mineLine = line
                mineStarting = false
                val waiting = startingForMe.toList()
                startingForMe.clear()
                if (mode != MyVoice.Mode.OFF) waiting.forEach { (snap, heard) -> sayToMe(snap, heard) }
                sayModeChanged(mode, line)
                changed()
            }
        }
        override fun onDone(ok: Boolean, why: String) {
            main.post { sayDone(ok, why) }
        }
        override fun onLine(line: MyVoice.Line) {
            main.post {
                val at = state.mineLines.indexOfFirst { it.id == line.id }
                val sec = if (at >= 0) state.mineLines[at].at else (SystemClock.elapsedRealtime() - startedAt) / 1000.0
                val ui = com.markin.hebrewlive.ui.MineUi(line.id, line.ru, line.he, line.status, sec)
                if (at >= 0) state.mineLines[at] = ui else state.mineLines.add(ui)
                while (state.mineLines.size > 20) state.mineLines.removeAt(0)
                // my phrase in the call's history (0.24.4): what I said in Russian and the Hebrew that went into the call
                val s = session
                if (s != null && s.kind == "call" && line.he != null && line.status != "говорю…" && line.status != "перевожу…") {
                    val id = MINE_ID + line.id
                    val h = History.Line(id, "me", (SystemClock.elapsedRealtime() - startedAt) / 1000.0, line.he, line.ru, true, "ru", line.ru)
                    val i = s.lines.indexOfFirst { it.id == id && it.side == "me" }
                    if (i >= 0) s.lines[i] = h.copy(at = s.lines[i].at) else s.lines += h
                }
            }
        }
        override fun onPartial(text: String?) {
            main.post { state.minePartial = text }
        }
    }, blue)
    val history = History(File(app.filesDir, "history"))
    private var translator: BergamotEngine? = null
    @Volatile private var loadGen = 0
    private var lastCallAccess: CallAudio.State? = null
    /** Language sets being downloaded now, by language. */
    private val busyPacks = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    @Volatile private var loadFailed: String? = null
    @Volatile private var loading = false
    /** What waits for the translator to be loaded (a pass after the call, «Перевести заново»). */
    private val afterLoad = mutableListOf<() -> Unit>()

    // the session
    private var session: History.Session? = null
    /** The session whose cards the engine is still writing (it may have stopped already). */
    @Volatile private var cardsOwner: History.Session? = null
    private var recorder: Recorder? = null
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
        // our word list on the live translation (10.12): the desktop's vocabulary.json when the build has it
        runCatching { app.assets.open("vocabulary.json").bufferedReader().use { it.readText() } }.getOrNull()?.let {
            com.markin.hebrewlive.live.Terms.vocabulary = com.markin.hebrewlive.live.Vocabulary.parse(it).withBuiltIn()
        }
        Trace.event("vocabulary", "entries" to com.markin.hebrewlive.live.Terms.vocabulary.entries.size)
        state.version = BuildConfig.VERSION_NAME
        readPrefs()
        state.history.addAll(history.all())
        engine.keepWav = prefs.getBoolean("debug_wav", true)
        // the slider is gone (10.12): the other side at full loudness, except while «Сказать» is on
        callVoice.relayGain = 1f
        // 10.12 (Igor: drafts by the small model at once, the final pass on the whole phrase; «Откажись от big»): once
        // on this phone, the old saved choices give way to the new defaults
        if (!knobs.getBoolean("defaults_1210", false)) {
            knobs.edit().remove("knob_drafts").remove("knob_he_model").putBoolean("defaults_1210", true).apply()
            LiveSettings.set("drafts", "true")
            LiveSettings.set("he_model", "tiny")
        }
        CallWatch.onMuted = { m -> main.post { if (state.micOff != m) { state.micOff = m; myVoice.muted = m; changed() } } }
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
        // 0.24.4: what is said to me goes into the call's history and its second recording
        meVoice.onLocalStart = { card, text, voice, rate, atNs ->
            main.post {
                val s = session
                if (s != null && s.kind == "call") s.voiced += History.Voiced((SystemClock.elapsedRealtime() - startedAt) / 1000.0, card, text)
            }
            meTracks?.let { tl ->
                recSynth.execute {
                    if (!recVoice.ready) {
                        val came = java.util.concurrent.CountDownLatch(1)
                        recVoice.start { came.countDown() }
                        came.await(5, java.util.concurrent.TimeUnit.SECONDS)
                    }
                    recVoice.synth16k(text, voice, rate)?.let { tl.put(1, atNs, it) }
                }
            }
        }
        refreshAll()
        thread(name = "asr-load") {
            val ms = engine.warmUpRecognizer()
            Trace.event("asr_loaded", "ms" to ms, "model" to "ivrit-ai zipformer2-66m int8")
            main.post {
                state.asrReady = true
                pendingPasses()
                state.status = "Распознавание загружено за $ms мс"
            }
        }
        refreshOld()
        // Bergamot is small (about 100 MB with both sets) and loads in a second: loaded from the start and kept
        loadTranslator()
        upgradeRu()
        refreshPack()
        refreshRuPack()
        refreshEnPack()
        engine.enPack = enPack
        if (pack.isReady()) loadPack()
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
        refreshModel()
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
            state.levelDb = engine.levelDb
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
        val rtf = if (engine.asrAudioSeconds > 0) engine.asrComputeSeconds / engine.asrAudioSeconds else 0.0
        val lags = engine.lags.sorted()
        state.speedLine = engine.speed.main()?.line() ?: ""
        state.lagLine = if (lags.isEmpty()) "" else String.format(Locale.US,
            "Задержка %.1f с, у 9 из 10 слов до %.1f с", lags[lags.size / 2], lags[minOf(lags.size - 1, (lags.size * 9) / 10)]) +
            (engine.lastStats?.let { String.format(Locale.US, " · %.0f мс на перевод", it.genMs) } ?: "")
        val input = when {
            !engine.isRecording -> "ввод выключен"
            engine.silenced -> "⚠ ${engine.source}: Android глушит звук"
            else -> String.format(Locale.US, "%s, уровень %.0f дБ", engine.source, engine.levelDb)
        }
        state.metrics = String.format(Locale.US, "%s\nраспознавание %.3f с на 1 с звука\nслов с задержкой: %d",
            input, rtf, lags.size)
        // «Память» of «Для отладки», short and technical (Igor 06.12)
        val all = listOfNotNull("ASR he".takeIf { engine.recognizerLoaded },
            "ASR en/ru".takeIf { engine.foreignAsr != null },
            translator?.let { "Bergamot " + it.pairs.sorted().joinToString(",") })
        val busy = listOfNotNull(
            state.session?.let { if (it.kind == "call") "звонок" else "микрофон" },
            state.redoWhat.takeIf { state.redoing != null && it.isNotBlank() }?.let { "запись: $it" },
            "фон: моя сторона звонка".takeIf { passRunning && state.redoing == null },
            "загрузка переводчика".takeIf { loading })
        state.memLine = "загружено: " + (if (all.isEmpty()) "—" else all.joinToString(", ")) +
            "\nработает: " + (if (busy.isEmpty()) "—" else busy.joinToString(", ")) +
            String.format(Locale.US, "\nприложение %d МБ, ОЗУ свободно %.1f из %.1f ГБ", pss, mem.availMem / 1e9, mem.totalMem / 1e9)
    }

    // ---------- settings ----------

    /** My voice's speed for the call, BlueTTS and the phone's alike, and for ▶; kept within [VOICE_SPEEDS]. */
    private fun speedTo(v: Float): Float {
        val s = v.coerceIn(VOICE_SPEEDS.first(), VOICE_SPEEDS.last())
        state.voiceSpeed = s
        callVoice.speed = s
        blue.speed = s
        return s
    }

    private fun readPrefs() {
        state.autostart = prefs.getBoolean("autostart", true)
        state.overlayOn = prefs.getBoolean("overlay", true)
        state.record = prefs.getBoolean("record", true)
        state.keepDays = prefs.getInt("keep_days", 30)
        state.showHebrew = prefs.getBoolean("show_hebrew", true)
        state.textSize = prefs.getString("text_size", "large") ?: "large"
        state.heVoice = prefs.getString("voice_he", "") ?: ""
        speedTo(prefs.getFloat("voice_speed", 1f))
        // a new key (0.23.3): the old single choice gives way to the woman's voice Igor chose, star02
        state.ruVoice = prefs.getString("voice_ru_f", "") ?: ""
        state.ruVoiceMale = prefs.getString("voice_ru_m", "") ?: ""
        state.enVoice = prefs.getString("voice_en", "") ?: ""
        state.modelsLine = modelsLine()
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
            "debug_wav" -> { prefs.edit().putBoolean(name, value.toBoolean()).apply(); engine.keepWav = value.toBoolean() }
            "say_to_me", "me_chosen" -> prefs.edit().putBoolean(name, value.toBoolean()).apply()
            "voice_he" -> { prefs.edit().putString(name, value).apply(); state.heVoice = value; myVoice.voiceName = value; refreshAbout() }
            "voice_ru_f" -> { prefs.edit().putString(name, value).apply(); state.ruVoice = value; refreshAbout() }
            "voice_ru_m" -> { prefs.edit().putString(name, value).apply(); state.ruVoiceMale = value; refreshAbout() }
            "voice_en" -> { prefs.edit().putString(name, value).apply(); state.enVoice = value; myVoice.enVoice = value }
            "voice_speed" -> value.toFloatOrNull()?.let { prefs.edit().putFloat(name, speedTo(it)).apply() }
        }
        state.tick++
    }

    fun pref(name: String): String = when (name) {
        "debug_wav" -> prefs.getBoolean(name, true).toString()
        "say_to_me" -> prefs.getBoolean(name, false).toString()
        "me_chosen" -> prefs.getBoolean(name, false).toString()
        else -> ""
    }

    override fun knob(name: String): String = if (name in PREF_KNOBS) pref(name) else LiveSettings.snapshot()[name].toString()

    /** Writes one switch: LiveSettings, the saved value, the journal. False if LiveSettings refused it. */
    override fun setKnob(name: String, value: String): Boolean {
        if (name in PREF_KNOBS) { setPref(name, value); return true }
        if (name == "lang" && value == "en" && !enPack.isReady()) {
            // English needs its recognizer (0.25.0): the choice stays Hebrew until it is downloaded
            state.note = "Для английского скачай модель: Настройки → «Распознавание собеседника по-английски»"
            main.postDelayed({ if (state.note?.startsWith("Для английского") == true) state.note = null }, 8000)
            return false
        }
        val from = LiveSettings.snapshot()[name]
        if (!LiveSettings.set(name, value)) return false
        knobs.edit().putString("knob_$name", value).apply()
        if (name == "lang" && value == "en") cardsOwner?.lang = "en"
        Trace.event("settings", "changed" to name, "from" to from, "to" to value, "settings" to LiveSettings.snapshot())
        state.tick++
        return true
    }

    private fun restoreKnobs() {
        // without a switch on screen (0.20.2) an old saved value would stay for good, so the default is used. A local
        // list: restoreKnobs runs from init, before a property declared down here is set (0.20.2.0 crashed at start)
        val FIXED = listOf("deadline", "pause")
        knobs.edit().apply { for (k in FIXED) remove("knob_$k") }.apply()
        for (name in LiveSettings.snapshot().keys - FIXED.toSet()) knobs.getString("knob_$name", null)?.let { LiveSettings.set(name, it) }
        Trace.event("settings", "changed" to null, "settings" to LiveSettings.snapshot())
    }

    private fun modelsLine(): String {
        val asr = runCatching { app.assets.list("asr")?.sumOf { name -> app.assets.openFd("asr/$name").use { it.length } } ?: 0L }.getOrDefault(0L)
        val sets = store.ready()
        val langs = if (pack.isReady()) "\nASR en/ru ${mb(SpeechPack.SIZE)}" else ""
        return "ASR he ${mb(asr)} (в APK)\nBergamot: " + (if (sets.isEmpty()) "—" else sets.joinToString(", ") { it.label.lowercase() } + " ${mb(store.usedBytes())}") + langs
    }

    // ---------- the translator: Bergamot and its language sets (0.20.0) ----------

    private fun refreshModel() {
        val missing = LangPacks.LIVE.filter { !store.usable(it) }
        state.translatorReady = missing.isEmpty() && loadFailed == null
        val busy = missing.any { it.lang in busyPacks }
        state.model = when {
            busy -> state.model
            missing.isNotEmpty() -> {
                val have = missing.sumOf { store.downloadedBytes(it) }
                val size = missing.sumOf { it.size }
                ModelUi("Нужны наборы языков: ${missing.joinToString(", ") { it.label.lowercase() }}, ${mb(size)}",
                    if (have > 0) "Докачать" else "Скачать", if (have > 0) have.toFloat() / size else null, false)
            }
            translator != null -> ModelUi("Переводчик загружен", null, null, true)
            loadFailed != null -> ModelUi(loadFailed!!, null, null, false)
            loading -> ModelUi("Переводчик загружается…", null, null, false)
            else -> ModelUi("Наборы языков скачаны", null, null, true)
        }
        refreshPacks()
    }

    /** The line and button of one language set. */
    private fun packUi(p: LangPack): ModelUi = when {
        p.lang in busyPacks -> state.models[p.lang] ?: ModelUi("…", "Стоп", null, false)
        store.isReady(p) -> ModelUi("Скачан, ${mb(p.size)}" + if (translator?.pairs?.containsAll(p.pairs) == true) ", загружен" else "", "Удалить", null, true)
        // 0.25.4: the older en→ru 2.1 works until 3.0 is here
        p == LangPacks.RU && store.olderRu() -> {
            val need = LangPacks.ENRU_30.sumOf { it.size }
            val part = store.downloadedBytes(p) - (p.size - need)
            ModelUi("Работает en→ru 2.1. Новая модель en→ru 3.0 (${mb(need)}) " + if (part > 0) "скачана на ${percent(part, need)}" else "не скачана",
                if (part > 0) "Докачать" else "Скачать 3.0", if (part > 0) part.toFloat() / need else null, false)
        }
        else -> {
            val part = store.downloadedBytes(p)
            if (part > 0) ModelUi("Скачано ${mb(part)} из ${mb(p.size)}", "Докачать", part.toFloat() / p.size, false)
            else ModelUi("Не скачан, ${mb(p.size)}", "Скачать", null, false)
        }
    }

    /**
     * «Настройки → О моделях» (0.25.4, Igor 07.12: «нужно название и версия каждой используемой модели»): each model's
     * purpose, name, version, size, source, licence and whether it is here, from the constants the app downloads by
     * and the files on the phone.
     */
    fun refreshAbout() {
        val out = ArrayList<com.markin.hebrewlive.ui.ModelAbout>()
        fun here(ok: Boolean) = if (ok) "Скачана" else "Не скачана"
        val asr = runCatching { app.assets.list("asr")?.sumOf { name -> app.assets.openFd("asr/$name").use { it.length } } ?: 0L }.getOrNull()
        out += com.markin.hebrewlive.ui.ModelAbout("Распознавание иврита (собеседник)", "zipformer2-66m streaming he, int8",
            "ревизия ${HE_ASR_REV.take(7)}", asr, "huggingface.co/$HE_ASR_REPO", "CC BY 4.0", "Внутри приложения")
        out += com.markin.hebrewlive.ui.ModelAbout("Распознавание моей русской речи", "Vosk small streaming ru (zipformer, int8)",
            "${VoskPack.RU.folder}, ревизия ${VoskPack.RU.revision.take(7)}", VoskPack.RU.size, VoskPack.RU.base.substringBefore("/resolve/").removePrefix("https://"),
            "Apache 2.0", here(ruPack.isReady()))
        out += com.markin.hebrewlive.ui.ModelAbout("Распознавание английского (собеседник)", "Kroko streaming en (zipformer)",
            "${VoskPack.EN.folder}, ревизия ${VoskPack.EN.revision.take(7)}", VoskPack.EN.size, VoskPack.EN.base.substringBefore("/resolve/").removePrefix("https://"),
            "CC BY-SA (Banafo)", here(enPack.isReady()))
        out += com.markin.hebrewlive.ui.ModelAbout("Распознавание английского и русского в трубке", "NVIDIA Parakeet TDT 0.6B v3, int8",
            "ревизия ${SpeechPack.REVISION.take(7)}", SpeechPack.SIZE, SpeechPack.BASE.substringBefore("/resolve/").removePrefix("https://"),
            "CC BY 4.0", here(pack.isReady()))
        val enru = store.enruVersion()
        for (info in LangPacks.INFO) {
            val files = LangPacks.ALL.flatMap { it.files }.filter { it.pair == info.pair }
            val (from, to) = info.pair.take(2) to info.pair.drop(2)
            val older = info.pair == "enru" && enru == "2.1"
            out += com.markin.hebrewlive.ui.ModelAbout("Перевод $from→$to", "Firefox Translations (Bergamot) ${info.pair}, ${info.kind}",
                if (older) "2.1 сейчас; 3.0 ещё не скачана" else "${info.version} (в реестре v2: ${info.v2})",
                if (older) LangPacks.ENRU_21.sumOf { it.size } else files.sumOf { it.size },
                "Mozilla Remote Settings, translations-models", "MPL 2.0",
                if (store.dirs().containsKey(info.pair)) (if (translator?.pairs?.contains(info.pair) == true) "Скачана, загружена" else "Скачана") else "Не скачана")
        }
        LangPacks.HE_BIG?.let { big ->
            val here = store.isReady(big)
            out += com.markin.hebrewlive.ui.ModelAbout("Перевод he→en, точная модель (по выбору)", "OPUS-MT transformer-big (Helsinki-NLP), для Bergamot",
                "2022-03-13", big.size, "github.com/igor-markin/tirgum-models, models-v3-heen-big", "CC BY 4.0",
                if (!here) "Не скачана" else if (translator?.heModel == "big") "Скачана, выбрана" else "Скачана")
        }
        val tts = runCatching { app.packageManager.getPackageInfo("com.google.android.tts", 0) }.getOrNull()
        val google = listOf(state.heVoice, state.ruVoice, state.ruVoiceMale, state.enVoice).filter { it.isNotEmpty() && !it.startsWith("blue:") }
        out += com.markin.hebrewlive.ui.ModelAbout("Голоса: собеседник по-русски, я по-английски" + if (state.heVoice.startsWith("blue:")) "" else ", я на иврите",
            "Google TTS (Speech Services by Google)", tts?.versionName ?: "не установлен", null, "Google Play, com.google.android.tts",
            "Google, закрытая", when {
                tts == null -> "Нет на телефоне"
                // the voices load when a screen that needs them opens (this one too): until then nothing is chosen yet
                state.ruVoices.isEmpty() -> "Установлен; выбранные голоса появятся, когда загрузятся голоса"
                else -> "Выбраны: " + google.joinToString(", ").ifEmpty { "—" }
            })
        val blueFiles = com.markin.hebrewlive.blue.BlueVoice.REQUIRED.map { File(blue.dir, it) }
        out += com.markin.hebrewlive.ui.ModelAbout("Голос на иврите вместо меня (и мой клон)", "BlueTTS BlueV3 (ONNX)",
            "не закреплена: скачана с Mac (scripts/blue-models.sh)", blueFiles.filter { it.isFile && !it.path.contains("renikud") }.sumOf { it.length() }.takeIf { it > 0 },
            "huggingface.co/notmax123/BlueV3-onnx", "MIT",
            if (!blue.isReady()) "Не скачана" else if (state.heVoice.startsWith("blue:")) "Скачана, выбрана" else "Скачана")
        val g2p = File(blue.dir, "frontend/renikud/model.int8.onnx")
        out += com.markin.hebrewlive.ui.ModelAbout("Ударения и огласовки иврита для BlueV3", "RenikudPlus, int8 (сжата здесь)",
            "среда renikud-plus 0.5.0", g2p.takeIf { it.isFile }?.length(), "huggingface.co/notmax123/RenikudPlus",
            "Apache 2.0 (веса), MIT (среда)", here(g2p.isFile))
        // 0.26.3: what the screen shows, in the journal when it changes (checked from the computer, without the screen)
        if (out != state.about) Trace.event("models_about", "models" to out.map {
            listOf(it.purpose, it.name, it.version, it.size?.let { b -> mb(b) } ?: "не знаю", it.source, it.license, it.status).joinToString(" | ")
        })
        state.about = out
    }

    private fun refreshPacks() {
        refreshAbout()
        for (p in LangPacks.ALL) if (p.lang !in busyPacks) state.models[p.lang] = packUi(p)
        state.downloaded.clear()
        state.downloaded.addAll(store.ready().map { it.lang })
    }

    /**
     * 0.25.4 (Igor 07.12: «нужно перейти на 3.0 для en-ru»): where the older Russian set is here, en→ru 3.0 is fetched
     * by itself on Wi-Fi (not on mobile data); 2.1 translates until then and its files stay.
     */
    private fun upgradeRu() {
        if (!store.olderRu()) return
        val cm = app.getSystemService(android.net.ConnectivityManager::class.java)
        // 0.26.2: at start in the background the app has no network yet (07.12 13:24: activeNetwork null); the
        // download begins once an unmetered network is the app's
        if (upgradeWatch == null) runCatching {
            val cb = object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(n: android.net.Network, c: android.net.NetworkCapabilities) {
                    if (c.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) main.post { upgradeRu() }
                }
            }
            cm?.registerDefaultNetworkCallback(cb)
            upgradeWatch = cb
        }.onFailure { Trace.error("pack_mt_upgrade", it) }
        if (LangPacks.RU.lang in busyPacks || upgradeTried) return
        // 0.26.1: isActiveNetworkMetered said true on the Pixel's Wi-Fi at start (07.12 13:22, Tailscale over Wi-Fi):
        // the default network's own NOT_METERED decides, the old answer is logged beside it
        val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val metered = caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED) != true
        Trace.event("pack_mt_upgrade", "lang" to "ru", "to" to "enru 3.0", "metered" to metered, "start" to !metered,
            "active_metered" to cm?.isActiveNetworkMetered, "wifi" to caps?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI),
            "vpn" to caps?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN))
        if (!metered) { upgradeTried = true; downloadPack(LangPacks.RU) { ok -> if (!ok) upgradeTried = false } }
    }

    @Volatile private var upgradeWatch: android.net.ConnectivityManager.NetworkCallback? = null
    @Volatile private var upgradeTried = false

    /** The first-run screen's button: every set the live translation needs, one after another. */
    override fun modelAction() {
        val missing = LangPacks.LIVE.filter { !store.isReady(it) }
        if (missing.any { it.lang in busyPacks }) { missing.forEach { store.cancelled[it.lang] = true }; return }
        fun next(rest: List<LangPack>) {
            val p = rest.firstOrNull() ?: return
            downloadPack(p) { ok -> if (ok) next(rest.drop(1)) }
        }
        next(missing)
    }

    /** Download or stop one language set (a ready one is deleted with [deleteModel]). */
    override fun modelAction(id: String) {
        val p = LangPacks.byLang(id) ?: return
        if (p.lang in busyPacks) { store.cancelled[p.lang] = true; return }
        if (store.isReady(p)) return
        downloadPack(p) { }
    }

    private fun downloadPack(p: LangPack, then: (Boolean) -> Unit) {
        busyPacks += p.lang
        val live = p in LangPacks.LIVE
        fun show(ui: ModelUi) = main.post {
            state.models[p.lang] = ui
            if (live) state.model = ui.copy(line = "${p.label}: ${ui.line}")
        }
        show(ModelUi(if (p.files.all { it.base == LangPacks.CDN }) "Подключаюсь к серверу Mozilla…" else "Подключаюсь к серверу…", "Стоп", null, false))
        Trace.event("pack_mt_download", "lang" to p.lang, "bytes" to p.size)
        thread(name = "pack-${p.lang}") {
            try {
                store.download(p) { done, total ->
                    show(ModelUi("Скачано ${mb(done)} из ${mb(total)} (${percent(done, total)})", "Стоп", done.toFloat() / maxOf(total, 1), false))
                }
                Trace.event("pack_mt_ready", "lang" to p.lang, "bytes" to p.size)
                main.post {
                    busyPacks -= p.lang
                    loadFailed = null
                    state.modelsLine = modelsLine()
                    state.status = "${p.label}: набор скачан"
                    // the big Hebrew model is downloaded to be used: chosen at once (Igor 08.12), switched back in Языки
                    if (p == LangPacks.HE_BIG) setKnob("he_model", "big")
                    reloadTranslator()
                    then(true)
                }
            } catch (e: Throwable) {
                Trace.error("pack_mt_download", e, "lang" to p.lang)
                main.post {
                    busyPacks -= p.lang
                    refreshModel()
                    val why = if (e is InterruptedException) "остановлено" else "не скачалось: ${e.message}"
                    state.models[p.lang] = packUi(p).copy(line = "${p.label}: $why")
                    if (live) state.model = state.model.copy(line = "${p.label}: $why")
                    then(false)
                }
            }
        }
    }

    /** Deletes one language set on the owner's press (the settings ask first). */
    override fun deleteModel(id: String) {
        val p = LangPacks.byLang(id) ?: return
        if (p.lang in busyPacks) return
        if (session != null || passRunning) { state.note = "Сейчас идёт перевод, удали набор после звонка"; return }
        if (p == LangPacks.HE_BIG) setKnob("he_model", "tiny")
        val old = translator
        translator = null
        loadGen++
        thread(name = "pack-delete") {
            val was = engine.attachTranslator(null)
            runCatching { (was ?: old)?.close() }
            if (was != null && old != null && was !== old) runCatching { old.close() }
            val freed = runCatching { store.delete(p) }
            Trace.event("pack_mt_deleted", "lang" to p.lang, "freed" to freed.getOrNull(), "error" to freed.exceptionOrNull()?.message)
            main.post {
                state.status = freed.fold({ "Удалил набор «${p.label}»: освободилось ${mb(it)}" }, { "Не удалось удалить: ${it.message}" })
                state.modelsLine = modelsLine()
                loadTranslator()
            }
        }
    }

    /**
     * 0.25.4: en→ru 3.0 against 2.1 on the phone, once at load, only when `mt_ab.txt` (one phrase a line, Hebrew or
     * English; put there from the computer) is in the app's folder and both models are here. Each phrase goes through
     * both, the journal's «mt_ab» has both translations and their times.
     */
    private fun compareEnru(t: BergamotEngine) {
        val list = File(app.getExternalFilesDir(null), "mt_ab.txt")
        val old = store.dir("enru")
        if (!list.isFile || store.enruVersion() != "3.0" || !File(old, "model.bin").isFile) return
        val lines = list.readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.take(200)
        BergamotEngine(mapOf("heen" to store.dir("heen"), "enru" to old)).use { o ->
            fun timed(e: BergamotEngine, text: String, from: String): Pair<String?, Double> = e.translateText(text, from, "ru") to e.lastStats.genMs
            File(app.getExternalFilesDir(null), "mt_marks.txt").takeIf { it.isFile }?.let { marks(t, lines, it.readLines().map(String::trim).filter(String::isNotEmpty)) }
            for (line in lines) {
                // my Russian as Vosk writes it (the log review of 07.12): the path of MyVoice and translateMine
                if (line.any { it in 'а'..'я' || it in 'А'..'Я' }) {
                    val ru = com.markin.hebrewlive.live.MyText.sentence(line)
                    val src = com.markin.hebrewlive.live.RuNumbers.digits(ru)
                    Trace.event("mt_ab_my", "heard" to line, "ru" to ru, "ru_digits" to src.takeIf { it != ru },
                        "he_f" to t.addressed(src, "ru", "f"), "he_m" to t.addressed(src, "ru", "m"))
                    continue
                }
                val he = line.any { it in '\u0590'..'\u05FF' }
                // the Hebrew as a call gives it to the translator: the recognizer's slips fixed (heardFix, MenuWords)
                val src = if (he) com.markin.hebrewlive.live.MenuWords.fix(com.markin.hebrewlive.live.LiveText.heardFix(line)) else line
                val en = if (he) t.translateText(src, "he", "en") ?: continue else line
                val (n, nMs) = timed(t, en, "en")
                val (w, wMs) = timed(o, en, "en")
                if (he) {
                    val (nf, nfMs) = timed(t, src, "he")
                    val spare = t.lastSpare
                    val (wf, wfMs) = timed(o, src, "he")
                    Trace.event("mt_ab", "he" to line, "fixed" to src.takeIf { it != line }, "en" to en, "ru_21" to w, "ms_21" to wMs, "ru_30" to n, "ms_30" to nMs,
                        "he_ru_21" to wf, "he_ru_ms_21" to wfMs, "he_ru_30" to nf, "he_ru_ms_30" to nfMs, "spare" to spare)
                } else Trace.event("mt_ab", "en" to en, "ru_21" to w, "ms_21" to wMs, "ru_30" to n, "ms_30" to nMs)
            }
        }
        Trace.event("mt_ab_done", "phrases" to lines.size)
    }

    /**
     * The measurement of marks (Igor 07.12, card «Н2 кодом»): each phrase with a term or a name translated with each
     * kind of mark in `styles` («none»: without the dictionary and the names), into the journal as «mt_mark».
     */
    private fun marks(t: BergamotEngine, lines: List<String>, styles: List<String>) {
        val terms = com.markin.hebrewlive.live.Terms
        val my = com.markin.hebrewlive.live.MyText
        try {
            for (style in styles) {
                terms.enabled = style != "none"
                my.namesEnabled = style != "none"
                terms.markStyle = style
                for (line in lines) {
                    if (line.any { it in 'а'..'я' || it in 'А'..'Я' }) {
                        val src = com.markin.hebrewlive.live.RuNumbers.digits(my.sentence(line))
                        my.namesEnabled = true
                        val names = my.markNames(src).second
                        my.namesEnabled = style != "none"
                        if (names.isEmpty()) continue
                        val m = t.addressed(src, "ru", "m"); val mLost = t.lastNamesLost
                        val f = t.addressed(src, "ru", "f"); val fLost = t.lastNamesLost
                        Trace.event("mt_mark", "style" to style, "ru" to src, "he_m" to m, "lost_m" to mLost, "he_f" to f, "lost_f" to fLost)
                    } else {
                        val src = com.markin.hebrewlive.live.MenuWords.fix(com.markin.hebrewlive.live.LiveText.heardFix(line))
                        terms.enabled = true
                        val has = terms.mark(com.markin.hebrewlive.live.TranslatorText.hebrew(src)).second.isNotEmpty()
                        terms.enabled = style != "none"
                        if (!has) continue
                        val ru = t.translateText(src, "he", "ru")
                        Trace.event("mt_mark", "style" to style, "he" to line, "ru" to ru, "lost" to t.lastTermsLost)
                    }
                }
            }
        } finally {
            terms.enabled = true; my.namesEnabled = true; terms.markStyle = "num"
        }
        Trace.event("mt_mark_done", "styles" to styles.joinToString(","))
    }

    /** Runs `then` on the main thread once the translator is loaded; without the sets for Hebrew to Russian, says so. */
    private fun withTranslator(then: (() -> Unit)? = null) {
        if (translator != null) { then?.invoke(); return }
        if (LangPacks.LIVE.any { !store.usable(it) }) {
            if (then != null) state.note = "Наборы языков не скачаны: Настройки → Перевод"
            return
        }
        if (then != null) afterLoad += then
        if (!loading) loadTranslator()
    }

    /** The sets changed (a download): the translator is loaded again with them, now or after the session. */
    private fun reloadTranslator() {
        if (session != null || passRunning) { refreshModel(); state.note = "Новый набор начнёт работать со следующего звонка"; return }
        val old = translator
        translator = null
        loadGen++
        thread(name = "mt-reload") {
            val was = engine.attachTranslator(null)
            runCatching { (was ?: old)?.close() }
            if (was != null && old != null && was !== old) runCatching { old.close() }
            main.post { loadTranslator() }
        }
    }

    /** Loads Bergamot with the language sets that are here and attaches it to the live engine. */
    private fun loadTranslator() {
        val gen = ++loadGen
        if (store.pairs().isEmpty()) { refreshModel(); return }
        loading = true
        engine.translatorLoading = true
        refreshModel()
        thread(name = "mt-load") {
            val t0 = SystemClock.elapsedRealtime()
            try {
                val t = BergamotEngine(store)
                val loadMs = SystemClock.elapsedRealtime() - t0
                val check = if (t.can("he", "ru")) t.translateText(CHECK_PHRASE, "he", "ru") ?: "" else ""
                val sane = !t.can("he", "ru") || BergamotEngine.looksRussian(check)
                Trace.event("mt_loaded", "model" to t.modelName, "pairs" to t.pairs.sorted(), "enru" to store.enruVersion(), "load_ms" to loadMs,
                    "check_ms" to t.lastStats.genMs, "check_he" to CHECK_PHRASE, "check_ru" to check, "check_ok" to sane)
                Trace.system("mt_loaded")
                if (sane && t.can("ru", "en")) runCatching {
                    // 0.24.3: how my numbers go into Hebrew, as they are and as digits (the journal shows both)
                    for (ru in NUMBER_CHECKS) {
                        val digits = com.markin.hebrewlive.live.RuNumbers.digits(ru)
                        Trace.event("mt_numbers_check", "ru" to ru, "he_words" to t.addressed(ru, "ru", "f"),
                            "ru_digits" to digits, "he_digits" to t.addressed(digits, "ru", "f"),
                            "spoken" to t.addressed(digits, "ru", "f")?.let { com.markin.hebrewlive.blue.BlueText.spellNumbers(it) })
                    }
                }
                // 0.25.0: an English call's two ways, once at load (the journal's «mt_en_check»)
                if (sane) runCatching {
                    for (en in EN_CHECKS) Trace.event("mt_en_check", "en" to en, "ru" to t.translateText(en, "en", "ru"))
                    for (ru in RU_EN_CHECKS) Trace.event("mt_en_check", "ru" to ru, "en" to t.translateText(com.markin.hebrewlive.live.RuNumbers.digits(ru), "ru", "en"))
                    // he→ru goes through English: which step got it wrong (06.12 18:47 «Иисус», «православный»)
                    for (he in HE_CHECKS) t.translateText(he, "he", "en").let { en ->
                        Trace.event("mt_he_check", "he" to he, "en" to en, "en_ru" to en?.let { t.translateText(it, "en", "ru") },
                            "ru" to t.translateText(he, "he", "ru"))
                    }
                    // which mark the translator keeps (0.25.1, the dictionary of terms)
                    for (m in TERM_MARKS) {
                        val he = "למעבר לנציג בנושא $m אנא הקישו 7."
                        Trace.event("mt_term_check", "mark" to m, "he" to he, "en" to t.translateText(he, "he", "en"),
                            "ru" to t.translateText(he, "he", "ru"))
                    }
                }
                if (sane) runCatching { compareEnru(t) }.onFailure { Trace.error("mt_ab", it) }
                if (!sane || gen != loadGen) {
                    runCatching { t.close() }
                    main.post {
                        if (gen != loadGen) return@post
                        loading = false
                        engine.translatorLoading = false
                        loadFailed = "Переводчик выдаёт не перевод: «${check.take(80)}». Пришли журнал"
                        afterLoad.clear()
                        refreshModel()
                    }
                    return@thread
                }
                val old = engine.attachTranslator(t)
                if (old !== t) old?.close()
                main.post {
                    translator = t
                    loading = false
                    engine.translatorLoading = false
                    loadFailed = null
                    if (check.isNotEmpty()) state.status = String.format(Locale("ru"), "Переводчик загружен за %.1f с, перевод за %.0f мс: «%s»",
                        (SystemClock.elapsedRealtime() - t0) / 1000.0, t.lastStats.genMs, check)
                    refreshModel()
                    val waiting = afterLoad.toList()
                    afterLoad.clear()
                    waiting.forEach { it() }
                    pendingPasses()
                }
            } catch (e: Throwable) {
                Trace.error("mt_load_error", e)
                main.post {
                    loading = false
                    engine.translatorLoading = false
                    afterLoad.clear()
                    loadFailed = "Переводчик не загрузился: ${e.message}"
                    refreshModel()
                }
            }
        }
    }

    private fun refreshOld() {
        val old = store.oldFiles()
        state.oldBytes = old.sumOf { it.length() }
        state.oldLine = if (old.isEmpty()) "Файлов старых моделей нет" else "Файлы старых моделей (MiLMMT, Gemma): ${old.size}, ${gb(state.oldBytes)}"
    }

    // ---------- «Голос в звонок» probe (0.21.0) ----------

    override fun voice(action: String, arg: String) {
        fun busy(what: String, work: () -> String) {
            state.voiceResult = "$what…"
            thread(name = "call-voice") {
                val out = runCatching(work).getOrElse { "ошибка: ${it.message}" }
                main.post { state.voiceResult = "$what: $out" }
            }
        }
        when (action) {
            "start" -> {
                blueState()
                if (state.heVoices.isEmpty()) state.heVoices = blue.choices()
            }
        }
        when (action) {
            "start" -> callVoice.start {
                main.post {
                    state.voiceLine = callVoice.line
                    blueState()
                    state.heVoices = blue.choices() + callVoice.choices("he")
                    state.ruVoices = callVoice.choices("ru")
                    // the saved choice stays; only one the phone no longer has gives way to the first
                    if (state.heVoice !in state.heVoices) state.heVoice = state.heVoices.firstOrNull().orEmpty()
                    if (state.ruVoice !in state.ruVoices) state.ruVoice = CallVoice.pick(state.ruVoices, CallVoice.RU_FEMALE)
                    if (state.ruVoiceMale !in state.ruVoices) state.ruVoiceMale = CallVoice.pick(state.ruVoices, CallVoice.RU_MALE)
                    state.enVoices = callVoice.choices("en")
                    if (state.enVoice !in state.enVoices) state.enVoice = CallVoice.EN_MALE.firstOrNull { it in state.enVoices } ?: state.enVoices.firstOrNull().orEmpty()
                    myVoice.enVoice = state.enVoice
                    refreshAbout()   // 0.26.4: «О моделях» names the chosen Google voices once they are loaded
                }
            }
            "he" -> setPref("voice_he", arg)
            "ru" -> setPref("voice_ru_f", arg)
            "ru_m" -> setPref("voice_ru_m", arg)
            "en" -> setPref("voice_en", arg)
            "sample_en" -> callVoice.hear(CallVoice.SAMPLE_EN, arg.ifEmpty { state.enVoice })
            "hear_he" -> callVoice.hear(CallVoice.PROBE_HE, state.heVoice)
            "hear_ru" -> callVoice.hear(CallVoice.PROBE_RU, state.ruVoice)
            // ▶ in the settings: the voice of that row, chosen or not
            "sample_he" -> arg.ifEmpty { state.heVoice }.let { name ->
                if (name.startsWith("blue:")) blueWork("Готовлю пример…") { blue.hear(CallVoice.SAMPLE_HE, name) }
                else callVoice.hear(CallVoice.SAMPLE_HE, name)
            }
            // «Мой голос» (0.23): 15 s from the microphone, or stop early
            "record_me" -> if (!state.blueBusy) {
                state.blueBusy = true
                state.blueRec = 0f
                state.blueResult = ""
                thread(name = "blue-record") {
                    val r = runCatching {
                        blue.recordMe { sec, db -> main.post { state.blueRec = sec; state.blueLevel = db } }
                    }.getOrElse { Trace.error("blue_record", it); false to "Не записалось: ${it.message}" }
                    main.post { state.blueRec = null; blueDone(r) }
                }
            }
            "stop_me" -> blue.stopRecording()
            "sample_ru" -> callVoice.hear(CallVoice.SAMPLE_RU, arg.ifEmpty { state.ruVoice })
            "call0" -> busy("В звонок, способ 1") { callVoice.toCall(CallVoice.PROBE_HE, state.heVoice, 0) }
            "call1" -> busy("В звонок, способ 2") { callVoice.toCall(CallVoice.PROBE_HE, state.heVoice, 1) }
            "mute_on" -> busy("Микрофон выключен") { callVoice.micMute(true) }
            "mute_off" -> busy("Микрофон включён") { callVoice.micMute(false) }
            "level" -> busy("Уровень микрофона за 2 с") { callVoice.micLevel() }
            "redirect_on" -> busy("Через приложение, трубка") { callVoice.redirect(true, 0) }
            "redirect_speaker" -> busy("Через приложение, динамик") { callVoice.redirect(true, 1) }
            "redirect_off" -> busy("Звонок как обычно") { callVoice.redirect(false) }
        }
    }

    /** «Мой голос» from a file chosen in the system picker (Igor 06.12 15:02). */
    fun importVoice(uri: Uri) {
        if (state.blueBusy) return
        state.blueBusy = true
        state.blueResult = "Читаю файл и снимаю голос…"
        thread(name = "blue-import") {
            val r = runCatching { blue.importMe(uri) }.getOrElse { Trace.error("blue_import", it); false to "Не получилось: ${it.message}" }
            main.post { blueDone(r) }
        }
    }

    /** After a recording or a file: the result line, and the new voice chosen for the call. */
    private fun blueDone(r: Pair<Boolean, String>) {
        state.blueBusy = false
        state.blueResult = r.second
        blueState()
        if (r.first) {
            state.heVoices = blue.choices() + callVoice.choices("he")
            setPref("voice_he", com.markin.hebrewlive.blue.BlueVoice.ME)
        }
    }

    /** Whether BlueTTS can speak here, for «Мой голос» in the settings. */
    private fun blueState() {
        state.blueReady = blue.isReady()
        state.blueMine = blue.meFile.isFile
        state.blueLine = if (state.blueReady) "" else
            "Нужны модели BlueTTS (около 0,6 ГБ), их ставят с компьютера. Не хватает: ${blue.missing().joinToString(", ")}"
    }

    /** Work of BlueTTS off the main thread, with a line while it goes (the first use loads the models, seconds). */
    private fun blueWork(what: String, work: () -> String) {
        if (state.blueBusy) return
        state.blueBusy = true
        state.blueResult = what
        thread(name = "blue-work") {
            val out = runCatching(work).getOrElse { Trace.error("blue_work", it); "Не получилось: ${it.message}" }
            main.post {
                state.blueBusy = false
                state.blueResult = out
            }
        }
    }

    // ---------- my voice in the call (0.22) ----------

    /**
     * «Сказать» (10.12, Igor): pressed (`down`, a tap or the start of a hold), my own voice stops going into the call,
     * I stop hearing the other side (its transcript and translation go on), and what I say goes out as Hebrew or English
     * speech; released (the release or a second tap), the button waits for the recognizer's last word and for the
     * speech to go out, then the call is as usual again.
     */
    override fun say(down: Boolean) {
        if (session?.kind != "call") return
        if (down) {
            // one phrase at a time: a press while the last one goes out does nothing
            if (state.say != "idle") return
            if (state.micOff) {
                state.mineLine = "Микрофон выключен: включи 🎙️, чтобы сказать"
                changed()
                return
            }
            sayDown = true
            state.say = "starting"
            state.mineLine = ""
            // the Russian said to me (debug) stops at once, its tail is not heard as mine
            myVoice.pressed(meVoice.stopLocal())
            myVoice.held = true
            // the other side quiet, not silent, for me from the moment the call goes through the app (Igor 10.12: «можно
            // не глушить, а делать тихо»)
            callVoice.relayGain = SAY_OTHER_GAIN
            myVoice.voiceName = state.heVoice
            myVoice.quiet = { meVoice.speakingLocal || Sim.playing }
            if (sayToMeOn) meVoice.start {}
            mineStarting = true
            Trace.event("say", "down" to true)
            thread(name = "my-voice-mode") {
                runCatching { myVoice.set(MyVoice.Mode.HOLD) }.onFailure {
                    Trace.error("my_voice_mode", it)
                    main.post { mineStarting = false; startingForMe.clear(); sayFailed("Не получилось: ${it.message}") }
                }
            }
        } else {
            if (!sayDown) return
            sayDown = false
            myVoice.held = false
            if (state.say == "speaking") state.say = "sending"
            Trace.event("say", "down" to false, "state" to state.say)
            // a release before the microphone gave a block leaves no phrase to finish: the call is not left without
            // the other side's sound for good
            val gen = ++sayGen
            main.postDelayed({ if (sayGen == gen && state.say == "sending" && myVoice.lastHeardAt < sayReleasedAt) sayDone(false, "ничего не услышал") }, SAY_EMPTY_MS)
            main.postDelayed({ if (sayGen == gen && state.say == "sending") sayDone(false, "фраза не ушла за ${SAY_STUCK_MS / 1000} с") }, SAY_STUCK_MS)
            sayReleasedAt = SystemClock.elapsedRealtime()
            // cards that finished while I spoke (debug: the Russian said to me), after my phrase
            if (heldForMe.isNotEmpty()) {
                val waiting = heldForMe.toList()
                heldForMe.clear()
                main.postDelayed({ waiting.forEach { speakToMe(it) } }, MyVoice.TAIL_MS + 300)
            }
        }
        changed()
    }

    /** «Сказать» is held or latched on now. Main thread only. */
    private var sayDown = false
    /** Each release of «Сказать», for its watchdogs; and when it was. Main thread only. */
    private var sayGen = 0
    private var sayReleasedAt = 0L

    /** The call through the app is on or off: «⏳» becomes «🔴 Говорю», or «Сказать» failed to start. Main thread. */
    private fun sayModeChanged(mode: MyVoice.Mode, line: String) {
        if (mode == MyVoice.Mode.HOLD && state.say == "starting") {
            if (sayDown) state.say = "speaking"
            else {
                // released before it started: nothing was said
                state.say = "sending"
                sayDone(false, "отпустил раньше, чем включилось")
            }
        } else if (mode == MyVoice.Mode.OFF && state.say != "idle" && state.say != "ending") sayFailed(line.ifEmpty { "Сказать не включилось" })
        else if (mode == MyVoice.Mode.OFF && state.say == "ending") {
            state.say = "idle"
            callVoice.relayGain = 1f
        }
    }

    /** The phrase went out (or there was none): the call as usual again, my voice and the other side's sound back. */
    private fun sayDone(ok: Boolean, why: String) {
        if (state.say == "idle") return
        Trace.event("say_done", "ok" to ok, "why" to why)
        if (!ok && why != "сказано") state.mineLine = "Не отправлено: $why"
        state.say = "ending"
        thread(name = "my-voice-off") {
            waitOtherQuiet()
            runCatching { myVoice.set(MyVoice.Mode.OFF) }.onFailure { Trace.error("my_voice_off", it) }
        }
    }

    /**
     * Android stops the other side's sound for about 2 s while the call goes back from the redirect (10.12 13:26:
     * three of three, even when setMode returned in 1 ms). The way back waits for the other side's pause, so the loss
     * falls on silence more often: [OTHER_QUIET_MS] below [OTHER_QUIET_DB], at most [SAY_RETURN_MAX_MS]. Not in a sim
     * call, which has no redirect.
     */
    private fun waitOtherQuiet() {
        if (Sim.on) return
        val start = SystemClock.elapsedRealtime()
        var quietSince = start
        while (true) {
            val now = SystemClock.elapsedRealtime()
            if (engine.levelDb > OTHER_QUIET_DB) quietSince = now
            val quiet = now - quietSince >= OTHER_QUIET_MS
            if (quiet || now - start >= SAY_RETURN_MAX_MS) {
                Trace.event("say_return_wait", "ms" to now - start, "quiet" to quiet, "db" to engine.levelDb)
                return
            }
            Thread.sleep(50)
        }
    }

    private fun sayFailed(why: String) {
        state.say = "idle"
        sayDown = false
        myVoice.held = false
        callVoice.relayGain = 1f
        state.mineLine = why
        Trace.event("say_failed", "why" to why)
        changed()
    }

    /**
     * The Russian said to me (0.23.3) is off by default and has no button on the call's screen (Igor 10.12: «озвучку
     * на русском пока отключи, но не удаляй, в UI не выводи, только в отладке»): «Для отладки» → «Русская озвучка».
     */
    private val sayToMeOn: Boolean get() = prefs.getBoolean("say_to_me", false)

    /**
     * The other side's finished card in Russian, said to me (Igor 06.12: «озвучка чистовика»), while the call goes
     * through the app: then my microphone is not in the call, so the other side does not hear it.
     */
    private fun sayToMe(snap: CardUi, heard: String) {
        if (!sayToMeOn || snap.side != "other" || snap.open || !snap.final) return
        if (myVoice.mode == MyVoice.Mode.OFF) {
            // «Рация» or «Перевожу» is starting (seconds): the phrase is said once it has started (0.24.2: the call of
            // 06.12 16:27 lost its first card, which ended 0.6 s after the press)
            if (mineStarting) {
                startingForMe.removeAll { it.first.id == snap.id }
                startingForMe += snap to heard
                Trace.event("voice_to_me", "card" to snap.id, "waits" to "my voice starting")
            }
            return
        }
        val ru = snap.russian.trim()
        if (ru.isEmpty() || !(LiveText.saysSomething(snap.hebrew.joinToString(" ")) || LiveText.saysSomething(heard))) return
        if (!saidToMe.add(snap.id)) return
        // menu items short, button first: «девять — перевод к оператору…» (0.24.3, Igor 06.12: «меню не озвучивается и
        // это устроено криво. не каждый смотрит на экран»).
        // The same button again within [MENU_REPEAT_MS] is not said twice; the menu's next round is (0.24.6, Igor 06.12
        // «меню перестаёт озвучиваться само по себе»: the call 18:25 said the first round and skipped the next two).
        // A card with several buttons is said whole: the item is only its last one (card 21 of that call: 1, 2, 3, 7).
        val item = com.markin.hebrewlive.live.IvrMenu.parse(snap.id, snap.hebrew, snap.russian, snap.at, spokenRu(snap))
        val several = item != null && com.markin.hebrewlive.live.IvrMenu.presses(snap.hebrew, spokenRu(snap) ?: snap.russian) > 1
        val now = SystemClock.elapsedRealtime()
        var repeat = false
        if (item != null && !several) {
            val before = menuSaid[item.digit]
            if (before != null && now - before < MENU_REPEAT_MS) {
                Trace.event("voice_to_me", "card" to snap.id, "ru" to ru, "skipped" to "menu item said ${now - before} ms ago", "digit" to item.digit.toString())
                return
            }
            // the menu's next round: short, «семь — представитель по ортодонтии», and dropped if a new phrase waits (0.24.7)
            repeat = before != null
            menuSaid[item.digit] = now
        }
        val text = when {
            several || item == null -> ru
            repeat -> com.markin.hebrewlive.live.IvrMenu.spokenDigit(item.digit) + (item.label.takeIf { it.isNotEmpty() }?.let { " — " + it.replaceFirstChar { c -> c.lowercaseChar() } } ?: "")
            else -> item.spoken
        }
        val say = ToMe(snap.id, text, if (several) null else item?.digit, repeat)
        if (!meVoice.ready) return
        // while I hold «Рация» I talk: the phrase waits for the release (Igor 06.12 13:57: «голос перебивает меня»)
        if (myVoice.held) {
            heldForMe += say
            Trace.event("voice_to_me", "card" to snap.id, "ru" to say.text, "waits" to "held")
            return
        }
        speakToMe(say)
    }

    /** One phrase for me: a card's Russian, or a menu item as said («девять — …») with its button. */
    private data class ToMe(val card: Int, val text: String, val digit: Char? = null, val repeat: Boolean = false)

    /** When each menu button was last said to me (elapsedRealtime); a press or a new call clears it. Main thread only. */
    private val menuSaid = HashMap<Char, Long>()

    /** What the other side said in Russian in this card: all of it for a Russian card, its Russian phrases otherwise. */
    private fun spokenRu(snap: CardUi): String? =
        if (snap.lang == "ru") snap.russian
        // an English call (0.25.0): «press 4 for…» is found in its Russian translation, «… нажмите 4»
        else if (snap.lang == "he" && LiveSettings.english) snap.russian.ifBlank { null }
        else snap.speech.filter { it.lang == "ru" }.joinToString(" ") { it.text }.ifBlank { null }

    private fun speakToMe(say: ToMe) {
        val card = say.card
        val ru = say.text
        // the other side's gender as set or heard: a man's voice for a man, a woman's otherwise (0.23.3)
        val gender = LiveSettings.otherGender()
        val chosen = if (gender == "m") state.ruVoiceMale else state.ruVoice
        val voice = CallVoice.ruVoiceFor(chosen, gender, meVoice.voices("ru").map { it.name }) ?: return
        meVoice.sayLocal(ru, voice, card, say.digit, say.repeat)
        Trace.event("voice_to_me", "card" to card, "ru" to ru, "voice" to voice, "gender" to gender, "menu" to say.digit?.toString())
    }

    override fun micToggle() {
        val off = !state.micOff
        state.micOff = off
        myVoice.muted = off
        thread(name = "mic-toggle") {
            // the call's own mute, as the dialer's button; without Telecom, the phone's microphone mute
            val telecom = runCatching { CallWatch.setMuted(off) }.getOrDefault(false)
            val how = if (telecom) "telecom" else callVoice.micMute(off)
            Trace.event("mic_toggle", "off" to off, "how" to how, "mode" to myVoice.mode.name)
        }
        changed()
    }

    /** «Сказать» was pressed and the call through the app has not started yet. Main thread only. */
    private var mineStarting = false
    /** The other side's cards that finished meanwhile: said once it has started, or dropped if it has not. */
    private val startingForMe = mutableListOf<Pair<CardUi, String>>()

    /** Cards that finished while «Сказать» was on: said to me after it (debug). Main thread only. */
    private val heldForMe = mutableListOf<ToMe>()

    private fun refreshRuPack() {
        state.ruPack = when {
            ruPackBusy -> state.ruPack
            ruPack.isReady() -> ModelUi("Скачано (${mb(VoskPack.SIZE)}): твою русскую речь в звонке перевожу на иврит", "Удалить", null, true)
            else -> {
                val part = ruPack.downloadedBytes()
                if (part > 0) ModelUi("Скачано ${mb(part)} из ${mb(VoskPack.SIZE)}", "Докачать", part.toFloat() / VoskPack.SIZE, false)
                else ModelUi("Не скачано. Нужно, чтобы в звонке переводить твою речь на иврит. Модель ${mb(VoskPack.SIZE)}.", "Скачать", null, false)
            }
        }
    }

    override fun ruPackAction(delete: Boolean) {
        if (ruPackBusy) {
            ruPack.cancelled = true
            return
        }
        if (delete) {
            if (myVoice.mode != MyVoice.Mode.OFF) {
                state.ruPack = state.ruPack.copy(line = "Сначала выключи перевод своей речи")
                return
            }
            thread(name = "ru-pack-delete") {
                val freed = ruPack.delete()
                Trace.event("ru_pack_deleted", "bytes" to freed)
                main.post { refreshRuPack() }
            }
            return
        }
        ruPackBusy = true
        state.ruPack = ModelUi("Подключаюсь к huggingface.co…", "Стоп", state.ruPack.progress ?: 0f, false)
        thread(name = "ru-pack") {
            try {
                Trace.event("ru_pack_download", "bytes" to VoskPack.SIZE)
                ruPack.download { done, total ->
                    main.post { state.ruPack = ModelUi("Скачано ${mb(done)} из ${mb(total)} (${percent(done, total)})", "Стоп", done.toFloat() / maxOf(total, 1), false) }
                }
                Trace.event("ru_pack_downloaded", "bytes" to VoskPack.SIZE)
                main.post { ruPackBusy = false; refreshRuPack() }
            } catch (e: Throwable) {
                Trace.error("ru_pack_download", e)
                main.post {
                    ruPackBusy = false
                    refreshRuPack()
                    state.ruPack = state.ruPack.copy(line = "Не скачалось: ${e.message}")
                }
            }
        }
    }

    private fun refreshEnPack() {
        val size = VoskPack.EN.size
        state.enPack = when {
            enPackBusy -> state.enPack
            enPack.isReady() -> ModelUi("Скачано (${mb(size)}): английскую речь собеседника распознаю, когда в звонке выбран English", "Удалить", null, true)
            else -> {
                val part = enPack.downloadedBytes()
                if (part > 0) ModelUi("Скачано ${mb(part)} из ${mb(size)}", "Докачать", part.toFloat() / size, false)
                else ModelUi("Не скачано. Нужно для звонков по-английски (выбор «English» на экране звонка). Модель ${mb(size)}.", "Скачать", null, false)
            }
        }
    }

    override fun enPackAction(delete: Boolean) {
        if (enPackBusy) { enPack.cancelled = true; return }
        if (delete) {
            if (engine.isRecording) { state.enPack = state.enPack.copy(line = "Сначала заверши звонок"); return }
            thread(name = "en-pack-delete") {
                val freed = enPack.delete()
                Trace.event("en_pack_deleted", "bytes" to freed)
                main.post { refreshEnPack() }
            }
            return
        }
        enPackBusy = true
        state.enPack = ModelUi("Подключаюсь к huggingface.co…", "Стоп", state.enPack.progress ?: 0f, false)
        thread(name = "en-pack") {
            try {
                Trace.event("en_pack_download", "bytes" to VoskPack.EN.size)
                enPack.download { done, total ->
                    main.post { state.enPack = ModelUi("Скачано ${mb(done)} из ${mb(total)} (${percent(done, total)})", "Стоп", done.toFloat() / maxOf(total, 1), false) }
                }
                Trace.event("en_pack_downloaded", "bytes" to VoskPack.EN.size)
                main.post { enPackBusy = false; refreshEnPack() }
            } catch (e: Throwable) {
                Trace.error("en_pack_download", e)
                main.post {
                    enPackBusy = false
                    refreshEnPack()
                    state.enPack = state.enPack.copy(line = "Не скачалось: ${e.message}")
                }
            }
        }
    }

    override fun cleanup() {
        val names = store.oldFiles().map { it.name }
        thread(name = "cleanup") {
            val freed = runCatching { store.deleteOld() }
            Trace.event("models_cleanup", "files" to names, "freed" to freed.getOrNull(), "error" to freed.exceptionOrNull()?.message)
            main.post {
                state.status = freed.fold({ "Удалил старые модели: освободилось ${gb(it)}" }, { "Не удалось удалить: ${it.message}" })
                refreshOld()
            }
        }
    }

    // ---------- the language pack: English and Russian ----------

    private fun refreshPack() {
        state.speechPack = when {
            packBusy -> state.speechPack
            engine.foreignAsr != null -> ModelUi("Загружены (${mb(SpeechPack.SIZE)}): русский показываю как есть, английский перевожу", "Удалить", null, true)
            pack.isReady() -> ModelUi("Загружаются…", null, null, false)
            else -> {
                val part = pack.downloadedBytes()
                if (part > 0) ModelUi("Скачано ${mb(part)} из ${mb(SpeechPack.SIZE)}", "Докачать", part.toFloat() / SpeechPack.SIZE, false)
                else ModelUi("Не скачаны. Без них русская и английская речь в трубке переводится как иврит (бессмыслица). Модель ${mb(SpeechPack.SIZE)}.", "Скачать", null, false)
            }
        }
    }

    override fun speechAction(delete: Boolean) {
        try {
            packAction(delete)
        } catch (e: Throwable) {
            Trace.error("pack_action", e)
            packBusy = false
            state.speechPack = state.speechPack.copy(line = "Не получилось: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun packAction(delete: Boolean) {
        Trace.event("pack_action", "delete" to delete, "busy" to packBusy, "loaded" to (engine.foreignAsr != null),
            "ready" to pack.isReady(), "have_bytes" to pack.downloadedBytes())
        if (packBusy) {
            pack.cancelled = true
            return
        }
        if (delete || engine.foreignAsr != null) {
            if (engine.isRecording) {
                state.speechPack = state.speechPack.copy(line = "Удалю, когда закончится перевод")
                return
            }
            val asr = engine.foreignAsr
            engine.foreignAsr = null
            thread(name = "pack-delete") {
                runCatching { asr?.close() }
                val freed = pack.delete()
                Trace.event("pack_deleted", "bytes" to freed)
                main.post { refreshPack(); state.modelsLine = modelsLine() }
            }
            return
        }
        packBusy = true
        state.speechPack = ModelUi("Подключаюсь к huggingface.co…", "Стоп", state.speechPack.progress ?: 0f, false)
        thread(name = "pack") {
            try {
                Trace.event("pack_download", "files" to SpeechPack.PARTS.size, "bytes" to SpeechPack.SIZE)
                pack.download { done, total ->
                    main.post { state.speechPack = ModelUi("Скачано ${mb(done)} из ${mb(total)} (${percent(done, total)})", "Стоп", done.toFloat() / maxOf(total, 1), false) }
                }
                Trace.event("pack_downloaded", "bytes" to SpeechPack.SIZE)
                main.post {
                    packBusy = false
                    refreshPack()
                    state.modelsLine = modelsLine()
                    loadPack()
                }
            } catch (e: Throwable) {
                Trace.error("pack_download", e)
                main.post {
                    packBusy = false
                    refreshPack()
                    state.speechPack = state.speechPack.copy(line = "Не скачалось: ${e.message}")
                }
            }
        }
    }

    /** Loads the English/Russian recognizer; a session that starts after this checks the language of its phrases. */
    private fun loadPack() {
        refreshPack()
        thread(name = "pack-load") {
            val t0 = SystemClock.elapsedRealtime()
            try {
                val asr = ForeignAsr(pack.folder, threads = 2)
                val loadMs = SystemClock.elapsedRealtime() - t0
                // a second of quiet: the first call is the slow one
                val warm = SystemClock.elapsedRealtime()
                asr.recognize(FloatArray(16000))
                Trace.event("pack_loaded", "load_ms" to loadMs, "warmup_ms" to SystemClock.elapsedRealtime() - warm)
                engine.foreignAsr = asr
                main.post { refreshPack() }
            } catch (e: Throwable) {
                Trace.error("pack_load", e)
                main.post { state.speechPack = ModelUi("Не загрузились: ${e.message}", "Удалить", null, false) }
            }
        }
    }

    override fun setLanguage(id: Int, lang: String) {
        Trace.event("language_chosen", "card" to id, "lang" to lang)
        engine.setLanguage(id, lang)
    }

    // ---------- sessions ----------

    val sessionKind: String? get() = session?.kind

    /** A phone call started (the call service saw the audio mode change). */
    fun callStarted() {
        // a real call during «Пробный звонок» (0.26.0) ends the sim and is translated
        if (session?.sim == true) stopSession()
        if (session?.kind == "call") return
        if (session != null) stopSession()
        state.mineLines.clear()
        saidToMe.clear()
        heldForMe.clear()
        startingForMe.clear()
        // a new call begins with my microphone on, as the dialer's does
        state.micOff = false
        myVoice.muted = false
        mineStarting = false
        state.say = "idle"
        state.mineLine = ""
        sayDown = false
        callVoice.relayGain = 1f
        // the Russian recognizer in memory before the first «Сказать» (10.12)
        thread(name = "my-voice-warm") { myVoice.warm() }
        myVoice.newCall()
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
     * The sources: [SIM_PHRASES] said by the phone's Hebrew voice (made once), files put into `files/sim` (a call
     * recording, any audio), and the newest sessions' WAVs (what the engine heard of the other side).
     */
    override fun refreshSim() {
        thread(name = "sim-list") {
            val out = ArrayList<com.markin.hebrewlive.ui.SimSourceUi>()
            out += com.markin.hebrewlive.ui.SimSourceUi("tts", "Фразы автоответчика и регистратора",
                "${SIM_PHRASES.size} фраз на иврите голосом телефона, с паузами для ответа")
            for (f in simDir.listFiles().orEmpty().filter { it.isFile && it.name != SIM_TTS_FILE }.sortedByDescending { it.lastModified() })
                out += com.markin.hebrewlive.ui.SimSourceUi("file:${f.name}", f.name, "Файл, ${mb(f.length())}")
            for (f in sessionsDir.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".wav") && it.length() > 32_000 }
                .sortedByDescending { it.name }.take(15))
                out += com.markin.hebrewlive.ui.SimSourceUi("session:${f.name}", "Сессия ${f.nameWithoutExtension}",
                    "Собеседник, как его услышало приложение: ${f.length() / 2 / LiveEngine.RATE / 60} мин ${f.length() / 2 / LiveEngine.RATE % 60} с")
            main.post { state.simSources = out }
        }
    }

    override fun startSim(id: String) {
        if (session != null) { state.note = "Сначала закончи текущий перевод"; return }
        if (inCall(audio.mode)) { state.note = "Идёт настоящий звонок"; return }
        if (!state.micAllowed) { state.note = "Нужен доступ к микрофону"; return }
        thread(name = "sim-start") {
            val file = when {
                id == "tts" -> runCatching { simPhrases() }.getOrElse { Trace.error("sim_tts", it); main.post { state.simNote = "Фразы не озвучились: ${it.message}" }; return@thread }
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

    /** [SIM_PHRASES] in the phone's Hebrew voice with pauses, as one 16 kHz WAV (made once, kept in `files/sim`). */
    private fun simPhrases(): File {
        val out = File(simDir, SIM_TTS_FILE)
        if (out.isFile && out.length() > 44) return out
        main.post { state.simNote = "Озвучиваю фразы…" }
        val voices = callVoice.choices("he")
        val voice = state.heVoice.takeIf { it in voices } ?: voices.firstOrNull() ?: throw IllegalStateException("в телефоне нет голоса на иврите")
        val all = ArrayList<Short>()
        val pause = ShortArray(LiveEngine.RATE * 5 / 2)
        for (he in SIM_PHRASES) {
            val (pcm, rate) = callVoice.synth(he, voice) ?: throw IllegalStateException("синтез не удался: $he")
            Sim.resample(pcm, rate, LiveEngine.RATE).forEach { all += it }
            pause.forEach { all += it }
        }
        Sim.writeWav(out, all.toShortArray(), LiveEngine.RATE)
        Trace.event("sim_tts", "voice" to voice, "phrases" to SIM_PHRASES.size, "seconds" to all.size / LiveEngine.RATE)
        main.post { state.simNote = "" }
        return out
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
        // an English call (0.25.0): its history is English, and no Hebrew pass runs on it after the call
        if (kind == "call" && LiveSettings.english) s.lang = "en"
        s.sim = kind == "call" && Sim.on
        session = s
        cardsOwner = s
        startedAt = SystemClock.elapsedRealtime()
        menu.reset()
        menuSaid.clear()
        state.cards.clear()
        state.menu.clear()
        state.partial = null
        state.elapsed = 0
        val record = kind == "call" && state.record
        state.session = SessionUi(kind, if (s.sim) "Пробный звонок" else if (kind == "call") "Звонок" else "Микрофон", s.startMs,
            recording = record, sim = s.sim)
        if (state.testArmed && kind == "call") Trace.event("test_call", "armed" to true)
        CallService.update(app, mic = kind == "mic")
        engine.tap = null
        if (record) {
            val r = Recorder(app, if (s.sim) "HebrewLive-sim-$id" else "HebrewLive-$id")
            if (r.start()) {
                recorder = r
                engine.tap = { block, n -> r.left(block, n) }
                secondThread = thread(name = "uplink") {
                    try { uplinkLoop(r) } catch (e: Throwable) { Trace.error("uplink", e) }
                }
            } else {
                state.session = state.session?.copy(recording = false)
                state.note = "Запись не началась: ${r.error}"
            }
            // the second file: my microphone (left) and the Russian said to me (right)
            if (kind == "call") {
                val r2 = Recorder(app, if (s.sim) "HebrewLive-sim-$id-me" else "HebrewLive-$id-me")
                if (r2.start()) {
                    val tl = TrackTimeline(r2)
                    meTracks = tl
                    myVoice.onMic = { block, n -> tl.put(0, System.nanoTime() - n * 1_000_000_000L / LiveEngine.RATE, block, n) }
                } else Trace.event("recorder_me", "error" to r2.error)
            }
        }
        engine.speed.reset()
        if (kind == "call") thread(name = "key-probe") { runCatching { keyProbe(s) }.onFailure { Trace.error("key_probe", it) } }
        withTranslator()   // normally loaded already; a call waits for it while it loads
        engine.start(if (kind == "call") LiveEngine.Mode.CALL else LiveEngine.Mode.MIC, id)
        Trace.event("session_begin", "id" to id, "kind" to kind, "record" to record)
        changed()
    }

    /**
     * 0.26.0 (T-497, a headset's mute button as «Рация»): what the phone's input gives while a call (or a sim) runs.
     * The shell's `getevent` in 15 s pieces: the devices once («input_devices»), every key line («key_raw»).
     */
    private fun keyProbe(s: History.Session) {
        var listed = false
        while (session === s) {
            val out = calls.inputEvents(15_000)
            if (out == null) { Thread.sleep(5_000); continue }
            if (out.startsWith("error:")) { Trace.event("key_probe", "error" to out.take(300)); return }
            val lines = out.lines().filter { it.isNotBlank() }
            if (!listed) {
                listed = true
                Trace.event("input_devices", "lines" to lines.filter { !it.contains("EV_") }.take(60))
            }
            for (l in lines.filter { "EV_KEY" in it || "EV_SW" in it }.take(50)) Trace.event("key_raw", "line" to l)
        }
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
        // «Пробный звонок» (0.26.0): what went «into the call», block by block in real time
        if (Sim.on) {
            main.post { state.session = state.session?.copy(bothSides = true) }
            var next = SystemClock.elapsedRealtime()
            while (recorder === r) {
                val b = Sim.nextUplink()
                r.right(b, b.size)
                next += 100
                Thread.sleep(maxOf(0L, next - SystemClock.elapsedRealtime()))
            }
            return
        }
        var tries = 0
        while (recorder === r && tries < 10) {
            if (calls.state() == CallAudio.State.READY && calls.isConnected) {
                val s = calls.openSecond()
                if (s != null) {
                    second = s
                    Trace.event("uplink", "opened" to true)
                    main.post { state.session = state.session?.copy(bothSides = true) }
                    val block = ShortArray(LiveEngine.RATE / 10)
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
        if (s.sim) Sim.stop("закончен")
        val r = recorder
        recorder = null
        val tl = meTracks
        meTracks = null
        myVoice.onMic = null
        val sec = second
        state.lastCall = if (s.kind == "call" && !s.sim) s.id else null
        state.lastTitle = state.session?.title ?: "Звонок"
        lastSession = s
        state.say = "idle"
        sayDown = false
        state.session = null
        state.partial = null
        changed()
        thread(name = "session-stop") {
            if (s.kind == "call") runCatching { myVoice.stop("Звонок закончился") }.onFailure { Trace.error("my_voice_stop", it) }
            runCatching { engine.stop() }.onFailure { Trace.error("engine_stop", it) }
            engine.tap = null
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
                if (tl != null) runCatching {
                    // after the Russian still being synthesized for it
                    recSynth.submit {}.get(5, java.util.concurrent.TimeUnit.SECONDS)
                    s.recordingMe = tl.finish()?.toString()
                }.onFailure { Trace.error("recorder_me_finish", it) }
            } else {
                s.loudestDb = maxOf(s.loudestDb, engine.levelDb)
            }
            s.endMs = System.currentTimeMillis()
            engine.speed.main()?.let { s.speed = it }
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
                // The engine may have closed the cards before the recording was finished: then onSessionDone found
                // no recording yet and my side waited for the next launch (Pixel 29.11 13:09, issue #8).
                if (cardsDone == s.id) pendingPasses()
            }
        }
    }

    /** The session whose cards the engine has closed ([onSessionDone]); my side's pass waits for it and the recording. */
    @Volatile private var cardsDone: String? = null

    /** The engine closed every card of `name`: the history gets the final texts; my side is translated next. */
    override fun onSessionDone(name: String) {
        main.post {
            cardsDone = name
            // the speed counter belongs to the session until the next one begins
            if (session == null) {
                (history.get(name) ?: cardsOwner?.takeIf { it.id == name })?.let { owner -> engine.speed.main()?.let { owner.speed = it } }
            }
            val s = history.get(name) ?: cardsOwner?.takeIf { it.id == name } ?: return@post
            if (s.kind == "call" && s.otherGender.isEmpty()) s.otherGender = LiveSettings.otherGender() ?: ""
            keep(s)
            pendingPasses()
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
        engine.translating = !engine.translating
        state.session = state.session?.copy(paused = !engine.translating)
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
                menuSaid.clear()
                state.menu.clear()
                main.postDelayed({ if (state.note?.contains(digit) == true) state.note = null }, 6000)
            }
        }
    }

    // ---------- engine callbacks (any thread) ----------

    override fun onCard(card: Card) {
        // A snapshot on the engine's thread: the card keeps changing there.
        val side = if (card.source.startsWith("звонок")) "other" else "mic"
        val snap = CardUi(card.id, card.words.map { it.text }, card.covered, card.screenRussian(), !card.closing && !card.closed,
            card.start, side, card.settled, card.lang,
            card.speech.map { SpeechUi(it.speech.lang, it.speech.text, it.ru ?: if (it.speech.lang == "ru") it.speech.text else null) }, card.langSet)
        val owner = cardsOwner
        main.post {
            if (owner === session || owner === cardsOwner) {
                if (owner === session) {
                    val at = state.cards.indexOfFirst { it.id == snap.id }
                    if (at >= 0) state.cards[at] = snap else state.cards.add(snap)
                    while (state.cards.size > 200) state.cards.removeAt(0)
                    if (menu.update(snap.id, snap.hebrew, snap.russian, snap.at, spokenRu(snap))) {
                        state.menu.clear()
                        state.menu.addAll(menu.list.map { MenuItemUi(it.digit, it.label, it.hebrew, it.card == menu.lastCard) })
                    }
                }
                val heard = snap.speech.joinToString(" ") { it.text }
                sayToMe(snap, heard)
                if (owner != null && !snap.open && (LiveText.saysSomething(snap.hebrew.joinToString(" ")) || LiveText.saysSomething(heard))) {
                    // a Hebrew card with Russian or English in it: those phrases after its translation
                    val ru = if (snap.lang == "he" && snap.speech.isNotEmpty())
                        (listOf(snap.russian) + snap.speech.map { "(${langLabel(it.lang)}) ${it.ru ?: it.text}" }).filter { it.isNotBlank() }.joinToString("\n")
                    else snap.russian
                    val line = History.Line(snap.id, snap.side, snap.at, snap.hebrew.joinToString(" "), ru, snap.final, snap.lang, heard)
                    val i = owner.lines.indexOfFirst { it.id == snap.id && it.side == snap.side }
                    if (i >= 0) owner.lines[i] = line else owner.lines += line
                }
            }
        }
    }

    override fun onPartial(text: String?) {
        main.post { state.partial = text }
    }

    override fun onStatus(text: String) {
        main.post { state.status = text }
    }

    override fun onInput(label: String?) {
        main.post {
            state.session = state.session?.copy(input = label)
            changed()
        }
    }

    // ---------- after the call: my side, and «Перевести заново» ----------

    @Volatile private var passRunning = false

    /** Calls with my side recorded but not yet translated, when nothing else runs. */
    private fun nextPending(): History.Session? =
        state.history.firstOrNull { it.kind == "call" && it.sides == "both" && !it.meDone && it.recording != null && it.lang != "en" }

    /** After a call: my side with the translator, then nothing. */
    private fun pendingPasses() {
        if (passRunning || session != null || loading) return
        val mine = if (state.asrReady) nextPending() else null
        if (mine != null) {
            if (translator == null) { withTranslator { pendingPasses() }; return }
            runPass(mine, mine = true)
        }
    }

    /** The other side's gender of a recorded call, set by the owner (Igor 06.12): its Russian is translated again. */
    override fun setCallGender(id: String, gender: String) {
        val s = history.get(id) ?: return
        if (s.otherGender == gender) return
        Trace.event("call_gender", "id" to id, "from" to s.otherGender, "to" to gender)
        s.otherGender = gender
        keep(s)
        if (s.target == "ru" && s.lines.any { it.ru.isNotBlank() }) translateCall(id, "ru")
    }

    override fun redo(id: String) {
        val s = history.get(id) ?: return
        if (s.recording == null) { state.note = "Записи нет: переводить нечего"; return }
        if (passRunning || session != null) { state.note = "Сейчас занято, попробуй после звонка"; return }
        if (translator == null) { state.note = "Загружаю модель перевода…"; withTranslator { redo(id) }; return }
        runPass(s, mine = false)
    }

    // ---------- a recorded call: its language, transcript and translation, each on the owner's press ----------

    private fun busyWith(id: String, what: String): Boolean {
        if (passRunning || session != null || engine.isRecording) { state.note = "Сейчас занято, попробуй после звонка"; return true }
        passRunning = true
        state.redoing = id
        state.redoWhat = what
        return false
    }

    private fun doneWith(ok: Boolean, failed: String, stop: () -> Boolean) {
        main.post {
            passRunning = false
            state.redoing = null
            state.redoWhat = ""
            if (!ok) state.note = if (stop()) "Остановил: начался звонок" else failed
            if (ok || !stop()) pendingPasses()
        }
    }

    override fun transcribeCall(id: String, lang: String) {
        val s = history.get(id) ?: return
        Trace.event("call_transcribe", "id" to id, "lang" to lang, "was" to s.lang)
        if (s.recording == null) { state.note = "Записи нет: расшифровывать нечего"; return }
        if (!state.asrReady && lang in listOf("he", "auto")) { state.note = "Распознавание иврита ещё загружается"; return }
        if (lang in listOf("ru", "en") && engine.foreignAsr == null) {
            state.note = "Сначала скачай модель английского и русского: Настройки → «Языки в трубке»"
            return
        }
        if (busyWith(id, "Расшифровываю${if (lang == "auto") "" else " (" + CallText.langName(lang) + ")"}…")) return
        val stop = { session != null || engine.isRecording }
        thread(name = "transcribe") {
            val t0 = SystemClock.elapsedRealtime()
            var ok = false
            try {
                val pcm = Recorder.decode(app, s.recording!!, stop) ?: return@thread
                val other = transcribeSide(pcm.first, "other", 1, lang, stop) ?: return@thread
                // my channel also catches the other side from the loudspeaker: a line that repeats it is not mine
                val me = if (s.sides == "both") (transcribeSide(pcm.second, "me", 100_000, lang, stop) ?: return@thread)
                    .filter { line -> other.none { sameWords(line.original, it.original) } && !CallText.echo(line, other) } else emptyList()
                main.post {
                    // my phrases said through the app stay (0.24.4): no recording has their Russian
                    val live = s.lines.filter { it.side == "me" && it.id >= MINE_ID }
                    s.lines.clear()
                    s.lines += other
                    s.lines += me.filter { line -> live.none { line.at in it.at - 20.0..it.at + 2.0 } }
                    s.lines += live
                    s.lines.sortBy { it.at }
                    s.lang = lang
                    s.transcript = "recording"
                    s.target = ""
                    s.meDone = true
                    s.second = ""
                    s.secondDone = false
                    keep(s)
                    val n = s.lines.count { it.original.isNotBlank() }
                    state.note = if (n == 0) "Речи в записи не нашёл" else "Расшифровал: $n ${phrases(n)}" +
                        if (lang == "auto") "" else " (${langLabel(lang)})"
                }
                ok = true
            } catch (e: Throwable) {
                Trace.error("call_transcribe", e, "id" to id)
            } finally {
                Trace.event("call_transcribed", "id" to id, "lang" to lang, "ok" to ok, "seconds" to (SystemClock.elapsedRealtime() - t0) / 1000.0)
                doneWith(ok, "Расшифровать не получилось", stop)
            }
        }
    }

    /** One side of a recording as lines of its own language, not translated. null: stopped. */
    private val RATE = LiveEngine.RATE
    private val HEBREW_LETTER = Regex("[\\u0590-\\u05FF]")

    private fun transcribeSide(samples: ShortArray, side: String, idBase: Int, lang: String, stop: () -> Boolean): List<History.Line>? {
        if (samples.isEmpty()) return emptyList()
        val out = mutableListOf<History.Line>()
        fun line(at: Double, t: String, l: String) {
            if (LiveText.hasWords(t)) out += History.Line(idBase + out.size, side, at, if (l == "he") t else "", "", true, l, if (l == "he") "" else t)
        }
        fun add(at: Double, text: String, l: String) {
            for (t in sentencesOf(text)) line(at, t, l)
        }
        if (lang == "ru" || lang == "en") {
            val asr = engine.foreignAsr ?: return null
            val seg = com.markin.hebrewlive.live.Segmenter(RATE)
            val floats = FloatArray(samples.size) { samples[it] / 32768f }
            var at = 0
            val pieces = mutableListOf<com.markin.hebrewlive.live.Segmenter.Piece>()
            while (at < floats.size) {
                val n = minOf(RATE / 10, floats.size - at)
                pieces += seg.feed(floats.copyOfRange(at, at + n))
                at += n
            }
            pieces += seg.feed(FloatArray(RATE))   // a second of quiet closes the last phrase
            for (p in pieces) {
                if (stop()) return null
                for ((at, t) in CallText.sentences(asr.recognize(p.samples), p.start, lang)) line(at, t, lang)
            }
            return out
        }
        val phrases = engine.transcribe(samples, stop)
        if (stop()) return null
        val asr = if (lang == "auto") engine.foreignAsr else null
        val lexicon = engine.lexicon
        for (p in phrases) {
            if (stop()) return null
            val words = p.text.split(Regex("\\s+")).count { w -> w.any { it.isLetter() } }
            val suspect = asr != null && (lexicon.hebrew(p.text) < com.markin.hebrewlive.live.Foreign.HEBREW_BELOW || words < 2)
            val found = if (suspect) {
                val from = maxOf(0, ((p.start - .3) * RATE).toInt())
                val to = minOf(samples.size, ((p.end + .3) * RATE).toInt())
                if (to - from < RATE / 4) null else {
                    val heard = asr!!.recognize(FloatArray(to - from) { samples[from + it] / 32768f })
                    CallText.foreign(p.text, p.start, p.end, com.markin.hebrewlive.live.Foreign.speech(heard, from.toDouble() / RATE, lexicon), lexicon)
                }
            } else null
            if (found != null) {
                Trace.event("call_foreign", "lang" to found.lang, "at" to p.start)
                add(p.start, found.text, found.lang)
            } else add(p.start, p.text, "he")
        }
        return out
    }

    override fun translateCall(id: String, to: String) {
        val s = history.get(id) ?: return
        Trace.event("call_translate", "id" to id, "to" to to, "was" to s.target)
        if (translator == null) { state.note = "Загружаю модель перевода…"; withTranslator { translateCall(id, to) }; return }
        if (s.lines.none { it.original.isNotBlank() }) { state.note = "Сначала расшифруй запись"; return }
        if (s.lines.filter { it.original.isNotBlank() }.all { it.lang == to }) {
            state.note = "Разговор и так ${langLabel(to)}: переводить нечего"
            Trace.event("call_translated", "id" to id, "to" to to, "ok" to false, "why" to "same_language")
            return
        }
        if (busyWith(id, "Перевожу ${CallText.intoName(to)}…")) return
        val stop = { session != null || engine.isRecording }
        thread(name = "translate") {
            val t0 = SystemClock.elapsedRealtime()
            var ok = false
            try {
                val mt = engine.sentenceMt()
                val lines = s.lines.toList()
                val done = mutableMapOf<Pair<String, Int>, String>()
                var n = 0
                val call = s.kind == "call"
                for (side in lines.map { it.side }.distinct()) {
                    val context = ArrayDeque<Pair<String, String>>()
                    val other = s.otherGender.ifEmpty { null }
                    mt.genders = {
                        if (!call) Genders() else if (side == "me") Genders(LiveSettings.me, other, oneToOne = true)
                        else Genders(other, LiveSettings.me, oneToOne = true)
                    }
                    for (l in lines.filter { it.side == side }.sortedBy { it.at }) {
                        if (stop()) return@thread
                        n++
                        val count = n
                        main.post { state.redoWhat = "Перевожу ${CallText.intoName(to)}: $count из ${lines.size}" }
                        val src = l.original.trim()
                        val tr = when {
                            src.isEmpty() -> ""
                            l.lang == to -> src
                            else -> {
                                val text = if (l.lang == "he") LiveText.heardFix(src).let { if (MenuWords.enabled) MenuWords.fix(it) else it } else src
                                // the context only in the same language: a Russian sentence before a Hebrew one confuses the model
                                val pairs = context.filter { HEBREW_LETTER.containsMatchIn(it.first) == (l.lang == "he") }
                                LiveText.balanceQuotes(mt.translateSentence(text, l.lang, to, pairs, why = "call_translate").words).joinToString(" ")
                            }
                        }
                        done[l.side to l.id] = tr
                        if (l.lang != to && LiveText.saysSomething(tr)) {
                            context.addLast(LiveText.asEnded(src) to LiveText.asEnded(tr))
                            while (context.size > LiveSettings.context) context.removeFirst()
                        }
                    }
                }
                main.post {
                    for (i in s.lines.indices) done[s.lines[i].side to s.lines[i].id]?.let { s.lines[i] = s.lines[i].copy(ru = it) }
                    s.target = to
                    keep(s)
                    state.note = "Перевёл ${CallText.intoName(to)}"
                }
                ok = true
            } catch (e: Throwable) {
                Trace.error("call_translate", e, "id" to id)
            } finally {
                Trace.event("call_translated", "id" to id, "to" to to, "ok" to ok, "seconds" to (SystemClock.elapsedRealtime() - t0) / 1000.0)
                doneWith(ok, "Перевести не получилось", stop)
            }
        }
    }

    /**
     * Recognizes and translates a recorded call whole-sentence: only my side (`mine`), or both sides again. Stops as
     * soon as a session starts; the history keeps what it had then.
     */
    private fun runPass(s: History.Session, mine: Boolean) {
        passRunning = true
        state.redoing = if (mine) null else s.id
        val stop = { session != null || engine.isRecording }
        thread(name = "second-pass") {
            val t0 = SystemClock.elapsedRealtime()
            var ok = false
            try {
                val pcm = Recorder.decode(app, s.recording!!, stop) ?: return@thread
                val mt = engine.sentenceMt()
                // genders (Igor 06.12): the other side's as set or heard, mine from the settings; one-to-one
                var otherGender = s.otherGender
                fun lines(samples: ShortArray, side: String, idBase: Int): List<History.Line>? {
                    mt.genders = {
                        if (side == "me") Genders(LiveSettings.me, otherGender.ifEmpty { null }, oneToOne = true)
                        else Genders(otherGender.ifEmpty { null }, LiveSettings.me, oneToOne = true)
                    }
                    mt.onSpeaker = { g -> if (side == "other" && otherGender.isEmpty()) otherGender = g }
                    val phrases = engine.transcribe(samples, stop)
                    if (stop()) return null
                    val out = mutableListOf<History.Line>()
                    val context = ArrayDeque<Pair<String, String>>()
                    // A pause may hold several sentences (an answering machine reads on): one line each, as live.
                    val sentences = phrases.flatMap { p -> sentencesOf(p.text).map { LiveEngine.Phrase(p.start, p.end, it) } }
                    for ((i, p) in sentences.withIndex()) {
                        if (stop()) return null
                        if (!LiveText.hasWords(p.text)) continue
                        val he = LiveText.heardFix(p.text).let { if (MenuWords.enabled) MenuWords.fix(it) else it }
                        val r = mt.generate(he, "", context.toList(), close = true, why = "second_pass")
                        val ru = LiveText.balanceQuotes(r.words).joinToString(" ")
                        out += History.Line(idBase + i, side, p.start, p.text, ru, true)
                        if (LiveText.saysSomething(ru)) {
                            context.addLast(LiveText.asEnded(p.text) to LiveText.asEnded(ru))
                            while (context.size > LiveSettings.context) context.removeFirst()
                        }
                    }
                    return out
                }
                val other = if (mine) null else lines(pcm.first, "other", 1) ?: return@thread
                val heard = other ?: s.lines.filter { it.side != "me" }
                // My channel also catches the other side from the loudspeaker (Pixel 28.11: my side «said» the
                // answering machine's words): a line that repeats the other side is not mine.
                // my phrases said through the app (0.24.4) are kept; the recording's right side repeats them in Hebrew
                val live = s.lines.filter { it.side == "me" && it.id >= MINE_ID }
                val me = if (s.sides == "both") (lines(pcm.second, "me", 100_000) ?: return@thread).filter { line ->
                    val echo = heard.any { sameWords(line.he, it.he) }
                    if (echo) Trace.event("me_echo", "id" to s.id, "at" to line.at)
                    !echo && live.none { line.at in it.at - 20.0..it.at + 2.0 }
                } else emptyList()
                main.post {
                    if (other != null) s.lines.removeAll { it.side == "other" }
                    s.lines.removeAll { it.side == "me" && it.id < MINE_ID }
                    other?.let { s.lines += it }
                    s.lines += me
                    s.lines.sortBy { it.at }
                    s.meDone = true
                    s.secondDone = false
                    if (s.otherGender.isEmpty()) s.otherGender = otherGender
                    keep(s)
                }
                ok = true
            } catch (e: Throwable) {
                Trace.error("second_pass", e, "id" to s.id)
            } finally {
                Trace.event("second_pass", "id" to s.id, "mine" to mine, "ok" to ok, "seconds" to (SystemClock.elapsedRealtime() - t0) / 1000.0)
                main.post {
                    passRunning = false
                    state.redoing = null
                    if (!ok && !mine) state.note = "Перевести заново не получилось"
                    if (!ok && mine) s.meDone = !stop()   // a session interrupted it: try again later
                    if (ok || !stop()) pendingPasses()
                }
            }
        }
    }

    private fun phrases(n: Int) = when {
        n % 10 == 1 && n % 100 != 11 -> "фраза"
        n % 10 in 2..4 && n % 100 !in 12..14 -> "фразы"
        else -> "фраз"
    }

    private fun sentencesOf(text: String): List<String> =
        text.split(Regex("(?<=[.?!…])\\s+")).map { it.trim() }.filter { it.isNotEmpty() }

    private fun wordSet(text: String) = text.split(Regex("\\s+")).map { w -> w.trim { !it.isLetterOrDigit() } }.filter { it.length > 1 }.toSet()

    /** Half or more of the words shared, three words or more: the same sentence heard twice. */
    private fun sameWords(a: String, b: String): Boolean {
        val x = wordSet(a)
        val y = wordSet(b)
        if (x.size < 3 || y.isEmpty()) return false
        return x.count { it in y } >= .5 * x.size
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

    /** The call has sound to save: "call" (its recording, both sides) and/or "asr" (what the recognizer heard, debug WAV). */
    override fun wavKinds(id: String): List<String> {
        val s = history.get(id) ?: return emptyList()
        return listOfNotNull("call".takeIf { s.recording != null }, "asr".takeIf { File(sessionsDir, "$id.wav").exists() })
    }

    /**
     * «Сохранить запись (.wav)» (0.19.3, Igor 01.12: «скачивание wav записи»): `kind` "call" decodes the call's recording
     * (Opus) to a 16 kHz WAV, stereo when both sides were recorded (the other side left, me right); "asr" copies the
     * debug WAV of the session, the other side exactly as the recognizer heard it (16 kHz mono, lossless). Into
     * Downloads/Hebrew Live.
     */
    override fun saveWav(id: String, kind: String) {
        val s = history.get(id) ?: return
        if (cardsOwner?.id == id && engine.isRecording) { state.note = "Сначала закончи сессию: запись ещё пишется"; return }
        if (state.savingWav != null) return
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date(s.startMs))
        val name = if (kind == "asr") "hebrew-live-$stamp-asr.wav" else "hebrew-live-$stamp.wav"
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
                    Trace.downloadStream(name, "audio/wav") { out -> bytes = Wav.write(out, LiveEngine.RATE, left, if (stereo) right else null) }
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
        if (engine.isRecording) { state.logLine = "Сначала останови перевод: журнал сессии ещё пишется"; return }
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
        if (engine.isRecording) {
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
        const val BALANCE_FLOOR = 0.15f
        /** The other side's loudness for me while «Сказать» is on (Igor 10.12: quiet, not off). */
        const val SAY_OTHER_GAIN = 0.2f
        /** After a release with nothing heard since, «Сказать» gives the call back. */
        const val SAY_EMPTY_MS = 3_000L
        /** The longest a phrase may take to go out before «Сказать» gives the call back anyway. */
        const val SAY_STUCK_MS = 45_000L
        /** Switches kept in the app's preferences, not in LiveSettings. */
        /** The way back from «Сказать» waits for the other side this quiet (dBFS of 100 ms) this long, at most 3 s. */
        const val OTHER_QUIET_DB = -45.0
        const val OTHER_QUIET_MS = 600L
        const val SAY_RETURN_MAX_MS = 3000L
        val VOICE_SPEEDS = listOf(0.9f, 1f, 1.1f, 1.2f, 1.3f, 1.4f)
        val PREF_KNOBS = setOf("debug_wav", "say_to_me", "me_chosen")
        /** A menu item heard again sooner than this is the same round (the ASR's second pass, an echo), not said again. */
        const val MENU_REPEAT_MS = 30_000L

        /** (the other side, the translator) at a balance of 0..100. */
        fun balanceGains(v: Int): Pair<Float, Float> = when {
            v < 50 -> 1f to BALANCE_FLOOR + (1 - BALANCE_FLOOR) * v / 50f
            v > 50 -> BALANCE_FLOOR + (1 - BALANCE_FLOOR) * (100 - v) / 50f to 1f
            else -> 1f to 1f
        }

        /** Ids of my phrases in a call's history (0.24.4), above the cards' and the second pass's. */
        const val MINE_ID = 1_000_000
        /** An English call's phrases, translated once at load (0.25.0): the journal's «mt_en_check». */
        val EN_CHECKS = listOf(
            "Thank you for calling. For service in English, press four.",
            "Your appointment is on Tuesday, December eighth, at ten thirty in the morning.",
        )
        /** The call of 06.12 18:47 as recognized, and as said (0.25.0): the journal's «mt_he_check». */
        val HE_CHECKS = listOf(
            "למעבר לנציג בנושא אורתודנטי אנא פיטר, למעבר לנציג שירות אנא הקישו 4.",
            "למעבר לנציג בנושא אורתודנטי",
            "למעבר לנציג בנושא אורתודונטי",
            "למעבר לנציג בנושא אורתודנטיה אנא הקישו 7.",
            "למעבר לנציג בנושא אורתודונטיה אנא הקישו 7.",
            "מרפאת אורתודונטיה",
            "למעבר לנציג בנושא אורתודנטיה אנא הקישו 7.".let { com.markin.hebrewlive.live.LiveText.heardFix(it) },
            "לאורתודונטיה אנא הקישו 7.",
            "לקבלת שירות בוואטסאפ ההנהג ישו אחת, להשמעה וביטול מועד תור קיים, ההנאה הקישו 2.",
            "לקבלת שירות בוואטסאפ אנא הקישו 1.",
        )
        val TERM_MARKS = listOf(com.markin.hebrewlive.live.Terms.markOf(0), "Q9301", "X1")
        val RU_EN_CHECKS = listOf(
            "Здравствуйте, я хотел бы записаться к стоматологу на следующую неделю.",
            "Мой номер ноль пять четыре, сто двадцать три, сорок пять, шестьдесят семь.",
        )
        /** My phrases with numbers, translated once at load (0.24.3): the journal's «mt_numbers_check». */
        val NUMBER_CHECKS = listOf(
            "Раз-два три-четыре пять-шесть семь восемь девять десять, как хорошо меня слышно?",
            "Запишите меня на двадцать пятое мая в десять утра.",
            "Мой номер ноль пять четыре, сто двадцать три, сорок пять, шестьдесят семь.",
        )
        /** «Пробный звонок» (0.26.0): what a clinic's answering machine and its clerk say, for the phone's voice. */
        val SIM_PHRASES = listOf(
            "שלום וברוכים הבאים למכבי דנט.",
            "לקביעת תור, הקישו 1.",
            "לביטול או שינוי של תור קיים, הקישו 2.",
            "לקבלת שירות בוואטסאפ, אנא הקישו 3.",
            "למעבר לנציג בנושא אורתודונטיה, אנא הקישו 7.",
            "כל הנציגים שלנו עסוקים כרגע, אנא המתינו על הקו.",
            "שלום, מדברת מירב, במה אוכל לעזור?",
            "יש לנו תור פנוי ביום שלישי בשעה עשר בבוקר. זה מתאים לך?",
            "אני צריכה את מספר תעודת הזהות שלך, בבקשה.",
            "תודה, התור נקבע. יום טוב!",
        )
        const val SIM_TTS_FILE = "phrases-he.wav"
        /** The Hebrew recognizer in the APK: scripts/fetch-deps.sh downloads it at this revision (a test keeps them equal). */
        const val HE_ASR_REPO = "ivrit-ai/zipformer2-66m-streaming-he"
        const val HE_ASR_REV = "ee769a2a13b887f91572eec349458bfb0fe79e7a"
        private const val CHECK_PHRASE = "שלום, אני רוצה לקבוע תור לרופא שיניים ביום שלישי בשעה עשר בבוקר"

        fun gb(bytes: Long) = String.format(Locale("ru"), "%.1f ГБ", bytes / 1e9)
        fun mb(bytes: Long) = String.format(Locale("ru"), "%.0f МБ", bytes / 1e6)
        private fun percent(done: Long, total: Long) = "${done * 100 / maxOf(total, 1)} %"
        fun clock(seconds: Double): String {
            val s = seconds.toLong().coerceAtLeast(0)
            return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
        }
    }
}
