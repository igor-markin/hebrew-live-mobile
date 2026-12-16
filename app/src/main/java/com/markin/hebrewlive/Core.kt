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
    @Volatile private var packBusy = false
    val calls = CallAudio(app)
    private val sessionsDir = File(app.getExternalFilesDir(null), "sessions")
    val engine = LiveEngine(app.assets, audio, calls, sessionsDir, this)
    /** The other side's English recognizer (0.25.0), downloaded on a press. */
    val enPack = VoskPack(app, VoskPack.EN)
    @Volatile private var enPackBusy = false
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
        // our word list on the live translation (10.12): the desktop's vocabulary.json when the build has it
        runCatching { app.assets.open("vocabulary.json").bufferedReader().use { it.readText() } }.getOrNull()?.let {
            com.markin.hebrewlive.live.Terms.vocabulary = com.markin.hebrewlive.live.Vocabulary.parse(it).withBuiltIn()
        }
        Trace.event("vocabulary", "entries" to com.markin.hebrewlive.live.Terms.vocabulary.entries.size)
        // the dictionary shared with Tirgum for Android and Chrome (tirgum-core, T-605): without the file or on a bad one the app works as before
        runCatching { app.assets.open("tirgum-core/terms.tsv").bufferedReader().use { it.readText() } }.getOrNull()?.let {
            runCatching { com.markin.hebrewlive.live.SharedTerms.load(it) }
        }
        Trace.event("shared_terms", "loaded" to com.markin.hebrewlive.live.SharedTerms.isLoaded())
        state.version = BuildConfig.VERSION_NAME
        readPrefs()
        state.history.addAll(history.all())
        engine.keepWav = prefs.getBoolean("debug_wav", true)
        // 10.12 (Igor: drafts by the small model at once, the final pass on the whole phrase): once on this phone,
        // the old saved choices give way to the new defaults (and the saved choice of the Hebrew model is dropped)
        if (!knobs.getBoolean("defaults_1210", false)) {
            knobs.edit().remove("knob_drafts").remove("knob_he_model").putBoolean("defaults_1210", true).apply()
            LiveSettings.set("drafts", "true")
        }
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
        thread(name = "asr-load") {
            val ms = engine.warmUpRecognizer()
            Trace.event("asr_loaded", "ms" to ms, "model" to "ivrit-ai zipformer2-66m int8")
            main.post {
                state.asrReady = true
                pendingPasses()
                state.status = "Распознавание загружено за $ms мс"
            }
        }
        thread(name = "clean-up") { cleanUp() }
        // Bergamot loads in a second or two: loaded from the start and kept
        loadTranslator()
        refreshPack()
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

    private fun readPrefs() {
        state.autostart = prefs.getBoolean("autostart", true)
        state.overlayOn = prefs.getBoolean("overlay", true)
        state.record = prefs.getBoolean("record", true)
        state.keepDays = prefs.getInt("keep_days", 30)
        state.showHebrew = prefs.getBoolean("show_hebrew", true)
        state.textSize = prefs.getString("text_size", "large") ?: "large"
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
            "me_chosen" -> prefs.edit().putBoolean(name, value.toBoolean()).apply()
        }
        state.tick++
    }

    fun pref(name: String): String = when (name) {
        "debug_wav" -> prefs.getBoolean(name, true).toString()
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
        return "ASR he ${mb(asr)} (в APK)\nПеревод: " + (if (sets.isEmpty()) "—" else sets.joinToString(", ") { it.label.lowercase() } + " ${mb(store.usedBytes())}") + langs
    }

    // ---------- the translator: Bergamot and its language sets (0.20.0) ----------

    private fun refreshModel() {
        val missing = LangPacks.LIVE.filter { !store.isReady(it) }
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
        else -> {
            val part = store.downloadedBytes(p)
            if (part > 0) ModelUi("Скачано ${mb(part)} из ${mb(p.size)}", "Докачать", part.toFloat() / p.size, false)
            else ModelUi("Не скачан, ${mb(p.size)}", "Скачать", null, false)
        }
    }

    /**
     * «Настройки → О моделях» (0.25.4, Igor 07.12: «нужно название и версия каждой используемой модели»; 0.32.0, Igor
     * 10.12: «оставь только актуальное»): each model the app uses now with its purpose, name, version, size, source,
     * licence and whether it is here, from the constants the app downloads by and the files on the phone.
     */
    fun refreshAbout() {
        val out = ArrayList<com.markin.hebrewlive.ui.ModelAbout>()
        fun here(ok: Boolean) = if (ok) "Скачана" else "Не скачана"
        val asr = runCatching { app.assets.list("asr")?.sumOf { name -> app.assets.openFd("asr/$name").use { it.length } } ?: 0L }.getOrNull()
        out += com.markin.hebrewlive.ui.ModelAbout("Распознавание иврита (собеседник)", "zipformer2-66m streaming he, int8",
            "ревизия ${HE_ASR_REV.take(7)}", asr, "huggingface.co/$HE_ASR_REPO", "CC BY 4.0", "Внутри приложения")
        out += com.markin.hebrewlive.ui.ModelAbout("Распознавание английского (собеседник)", "Kroko streaming en (zipformer)",
            "${VoskPack.EN.folder}, ревизия ${VoskPack.EN.revision.take(7)}", VoskPack.EN.size, VoskPack.EN.base.substringBefore("/resolve/").removePrefix("https://"),
            "CC BY-SA (Banafo)", here(enPack.isReady()))
        out += com.markin.hebrewlive.ui.ModelAbout("Распознавание английского и русского в трубке", "NVIDIA Parakeet TDT 0.6B v3, int8",
            "ревизия ${SpeechPack.REVISION.take(7)}", SpeechPack.SIZE, SpeechPack.BASE.substringBefore("/resolve/").removePrefix("https://"),
            "CC BY 4.0", here(pack.isReady()))
        for (info in LangPacks.INFO) {
            val files = LangPacks.ALL.flatMap { it.files }.filter { it.pair == info.pair }
            val (from, to) = info.pair.take(2) to info.pair.drop(2)
            val role = if (info.pair == "heen") "черновик и чистовик" else "второй шаг до русского и английские звонки"
            out += com.markin.hebrewlive.ui.ModelAbout("Перевод $from→$to, $role", "Firefox Translations (Bergamot) ${info.pair}, ${info.kind}",
                "${info.version} (в реестре v2: ${info.v2})", files.sumOf { it.size },
                "Mozilla Remote Settings, translations-models", "MPL 2.0",
                if (store.dirs().containsKey(info.pair)) (if (translator?.pairs?.contains(info.pair) == true) "Скачана, загружена" else "Скачана") else "Не скачана")
        }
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
     * Once on this phone (0.32.0, Igor 10.12: «Остальные модели удаляй. Кеш удаляй»; run again by 0.32.2, Igor 11.12:
     * «убери big» takes the big Hebrew model off the phone): the models, voices and temporary files of what the app
     * no longer does, and the saved choices that went with them ([Cleanup]). Safe to run again; the mark is set only
     * when it went through.
     */
    private fun cleanUp() {
        if (prefs.getBoolean("cleanup_1211", false)) return
        val done = runCatching { Cleanup.run(app.getExternalFilesDir(null), app.cacheDir) }
            .onFailure { Trace.error("cleanup", it) }.getOrNull() ?: return
        prefs.edit().apply { for (k in OLD_PREFS) remove(k); putBoolean("cleanup_1211", true) }.apply()
        Trace.event("cleanup", "freed" to done.freed, "removed" to done.removed)
        main.post { state.modelsLine = modelsLine(); refreshModel() }
    }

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

    /** Runs `then` on the main thread once the translator is loaded; without the sets for Hebrew to Russian, says so. */
    private fun withTranslator(then: (() -> Unit)? = null) {
        if (translator != null) { then?.invoke(); return }
        if (LangPacks.LIVE.any { !store.isReady(it) }) {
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
                Trace.event("mt_loaded", "model" to t.modelName, "pairs" to t.pairs.sorted(), "load_ms" to loadMs,
                    "check_ms" to t.lastStats.genMs, "check_he" to CHECK_PHRASE, "check_ru" to check, "check_ok" to sane)
                Trace.system("mt_loaded")
                // 0.25.0: an English call's two ways, once at load (the journal's «mt_en_check»)
                if (sane) runCatching {
                    for (en in EN_CHECKS) Trace.event("mt_en_check", "en" to en, "ru" to t.translateText(en, "en", "ru"))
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

    /** The sound that was said to Igor is gone; what is left of those words in a call is the menu parser's. */
    /** What the other side said in Russian in this card: all of it for a Russian card, its Russian phrases otherwise. */
    private fun spokenRu(snap: CardUi): String? =
        if (snap.lang == "ru") snap.russian
        // an English call (0.25.0): «press 4 for…» is found in its Russian translation, «… нажмите 4»
        else if (snap.lang == "he" && LiveSettings.english) snap.russian.ifBlank { null }
        else snap.speech.filter { it.lang == "ru" }.joinToString(" ") { it.text }.ifBlank { null }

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
        // an English call (0.25.0): its history is English, and no Hebrew pass runs on it after the call
        if (kind == "call" && LiveSettings.english) s.lang = "en"
        s.sim = kind == "call" && Sim.on
        session = s
        cardsOwner = s
        startedAt = SystemClock.elapsedRealtime()
        menu.reset()
        state.cards.clear()
        state.menu.clear()
        state.partial = null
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
        MacLink.start(app, if (kind == "call") MacLink.Source.CALL else MacLink.Source.MIC, macSink(s))
        Trace.event("session_begin", "id" to id, "kind" to kind, "record" to record, "on" to "mac")
        changed()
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
            if (old >= 0) state.cards[old] = card else state.cards.add(card)
            while (state.cards.size > 200) state.cards.removeAt(0)
            if (menu.update(card.id, card.hebrew, card.russian, card.at, null)) {
                state.menu.clear()
                state.menu.addAll(menu.list.map { MenuItemUi(it.digit, it.label, it.hebrew, it.card == menu.lastCard) })
            }
            if (LiveText.saysSomething(line.he)) {
                val h = History.Line(line.id, side, card.at, line.he, line.ru, true, "he", line.he)
                val i = s.lines.indexOfFirst { it.id == line.id && it.side == side }
                if (i >= 0) s.lines[i] = h else s.lines += h
            }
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
        val sec = second
        state.lastCall = if (s.kind == "call" && !s.sim) s.id else null
        state.lastTitle = state.session?.title ?: "Звонок"
        lastSession = s
        state.session = null
        state.partial = null
        MacLink.stop()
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
                    s.lines.clear()
                    s.lines += other
                    s.lines += me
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
                        val r = mt.generate(he, "", context.toList(), close = true, why = "second_pass", final = true)
                        val ru = LiveText.balanceQuotes(r.words).joinToString(" ")
                        out += History.Line(idBase + i, side, p.start, p.text, ru, true)
                        if (LiveText.saysSomething(ru)) {
                            context.addLast(LiveText.asEnded(p.text) to LiveText.asEnded(ru))
                            while (context.size > LiveSettings.context) context.removeFirst()
                        }
                    }
                    return out
                }
                /**
                 * My side in the language I speak (0.34.0, call of 13.12: I answered an interview in English and my side,
                 * heard as Hebrew only, was empty): each phrase Hebrew, or English/Russian where the English/Russian
                 * recognizer hears it ([transcribeSide] "auto"), then translated from its language. Without that
                 * recognizer my side is Hebrew, as before.
                 */
                fun mineAuto(samples: ShortArray): List<History.Line>? {
                    if (engine.foreignAsr == null) return lines(samples, "me", 100_000)
                    val heard = transcribeSide(samples, "me", 100_000, "auto", stop) ?: return null
                    mt.genders = { Genders(LiveSettings.me, otherGender.ifEmpty { null }, oneToOne = true) }
                    mt.onSpeaker = { }
                    val context = ArrayDeque<Pair<String, String>>()
                    val out = mutableListOf<History.Line>()
                    for (l in heard) {
                        if (stop()) return null
                        val src = l.original.trim()
                        val ru = when {
                            src.isEmpty() -> ""
                            l.lang == "ru" -> src
                            else -> {
                                val text = if (l.lang == "he") LiveText.heardFix(src).let { if (MenuWords.enabled) MenuWords.fix(it) else it } else src
                                // the context only in the same language, as in [translateCall]
                                val pairs = context.filter { HEBREW_LETTER.containsMatchIn(it.first) == (l.lang == "he") }
                                LiveText.balanceQuotes(mt.translateSentence(text, l.lang, "ru", pairs, why = "second_pass").words).joinToString(" ")
                            }
                        }
                        out += l.copy(ru = ru)
                        if (l.lang != "ru" && LiveText.saysSomething(ru)) {
                            context.addLast(LiveText.asEnded(src) to LiveText.asEnded(ru))
                            while (context.size > LiveSettings.context) context.removeFirst()
                        }
                    }
                    Trace.event("me_auto", "id" to s.id, "lines" to out.size, "langs" to out.groupingBy { it.lang }.eachCount())
                    return out
                }
                val other = if (mine) null else lines(pcm.first, "other", 1) ?: return@thread
                val heard = other ?: s.lines.filter { it.side != "me" }
                // My channel also catches the other side from the loudspeaker (Pixel 28.11: my side «said» the
                // answering machine's words): a line that repeats the other side is not mine.
                val me = if (s.sides == "both") (mineAuto(pcm.second) ?: return@thread).filter { line ->
                    val echo = heard.any { sameWords(line.original, it.original) } || CallText.echo(line, heard)
                    if (echo) Trace.event("me_echo", "id" to s.id, "at" to line.at)
                    !echo
                } else emptyList()
                main.post {
                    if (other != null) s.lines.removeAll { it.side == "other" }
                    s.lines.removeAll { it.side == "me" }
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
        if (cardsOwner?.id == id && engine.isRecording) { state.note = "Сначала закончи сессию: запись ещё пишется"; return }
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
                        bytes = if (kind == "mix") Wav.write(out, LiveEngine.RATE, if (stereo) Wav.mix(left, right) else left)
                            else Wav.write(out, LiveEngine.RATE, left, if (stereo) right else null)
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
        /** Switches kept in the app's preferences, not in LiveSettings. */
        val PREF_KNOBS = setOf("debug_wav", "me_chosen")
        /** Saved choices of what 0.32.0 took out: the voices and their speed, the Russian voice for me. */
        private val OLD_PREFS = listOf("voice_he", "voice_ru_f", "voice_ru_m", "voice_en", "voice_speed", "say_to_me")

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
        /** The Hebrew recognizer in the APK: scripts/fetch-deps.sh downloads it at this revision (a test keeps them equal). */
        const val HE_ASR_REPO = "ivrit-ai/zipformer2-66m-streaming-he"
        const val HE_ASR_REV = "ee769a2a13b887f91572eec349458bfb0fe79e7a"
        private const val CHECK_PHRASE = "שלום, אני רוצה לקבוע תור לרופא שיניים ביום שלישי בשעה עשר בבוקר"

        fun mb(bytes: Long) = String.format(Locale("ru"), "%.0f МБ", bytes / 1e6)
        private fun percent(done: Long, total: Long) = "${done * 100 / maxOf(total, 1)} %"
        fun clock(seconds: Double): String {
            val s = seconds.toLong().coerceAtLeast(0)
            return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
        }
    }
}
