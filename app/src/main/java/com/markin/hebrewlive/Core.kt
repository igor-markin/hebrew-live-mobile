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
    val history = History(File(app.filesDir, "history"))
    private var translator: MtEngine? = null
    @Volatile private var loadGen = 0
    private var lastCallAccess: CallAudio.State? = null
    // ---- models (0.19.0); declared before init, which already uses them ----
    /** Models being downloaded or checked now, by id. */
    private val busyModels = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    @Volatile private var loadFailed: String? = null
    @Volatile private var loading = false
    /** What waits for the translator to be loaded (a pass after the call, «Перевести заново»). */
    private val afterLoad = mutableListOf<() -> Unit>()
    /** The session's cards all have their last translation (or the session never had any). */
    @Volatile private var finalsDone = true
    private var idleSince = 0L
    @Volatile private var benchRunning = false
    /** The second translation (0.19.1) runs by itself for calls from this moment on (the first start of 0.19.1); older ones on a press. */
    private val secondSince: Long by lazy {
        if (!prefs.contains("second_since")) prefs.edit().putLong("second_since", System.currentTimeMillis()).apply()
        prefs.getLong("second_since", 0L)
    }
    /** Calls whose second translation the owner asked for («Второй перевод» on the call's screen). */
    private val secondWanted = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    private fun isIdle() = session == null && !passRunning && !benchRunning && !loading && afterLoad.isEmpty()

    /** «Выгрузить все модели» runs: every background job stops at its next token, nothing new starts. */
    @Volatile private var unloadingAll = false
    /** After «Выгрузить все модели» nothing loads by itself (no idle reload, no passes) until a session or a press. */
    @Volatile private var holdUnloaded = false

    /**
     * «Выгрузить все модели» (0.19.3, Igor 01.12: «кнопка гарантированной выгрузки всех моделей»). Stops whatever runs in
     * the background (the second translation, my side, a speed test, a load), waits for it, then closes every model:
     * the translators open now (also the second translation's and the tests'), the English/Russian recognizer and the
     * Hebrew recognizer. Then checks that none is left and says how much memory came back. Refused during a session.
     */
    override fun unloadAll() {
        if (unloadingAll) return
        if (session != null || engine.isRecording) {
            state.unloadLine = "Идёт перевод, ему нужны модели. Закончи сессию и нажми ещё раз"
            return
        }
        unloadingAll = true
        holdUnloaded = true
        state.unloading = true
        prompterWanted = false
        afterLoad.clear()
        main.removeCallbacks(idleRunnable)
        val pssBefore = android.os.Debug.getPss() / 1024
        val openBefore = NativeTranslator.open.values.toList()
        Trace.event("unload_all", "pass" to passRunning, "bench" to benchRunning, "loading" to loading, "pss_mb" to pssBefore,
            "open" to openBefore, "foreign" to (engine.foreignAsr != null), "recognizer" to engine.recognizerLoaded)
        state.unloadLine = if (passRunning || benchRunning || loading) "Останавливаю фоновую работу…" else "Выгружаю…"
        thread(name = "unload-all") {
            val until = SystemClock.elapsedRealtime() + 30_000
            while ((passRunning || benchRunning || loading) && SystemClock.elapsedRealtime() < until) Thread.sleep(100)
            val stillBusy = passRunning || benchRunning || loading
            // the fields the main thread owns are taken there
            val taken = java.util.concurrent.FutureTask {
                val t = translator
                translator = null
                loadGen++
                val f = engine.foreignAsr
                engine.foreignAsr = null
                t to f
            }
            main.post(taken)
            val (t, foreign) = taken.get()
            val old = engine.attachTranslator(null)
            runCatching { old?.close() }
            runCatching { t?.close() }
            runCatching { foreign?.close() }
            // a pass that did not stop in 30 s may still be reading with the recognizer: it is not released under it
            val recognizerFreed = !stillBusy && engine.releaseRecognizer()
            // an earlier unload's thread may still be closing its model; a model left open by a job that did not stop in
            // time is closed only by that job, never under it
            val settle = SystemClock.elapsedRealtime() + 3000
            while (NativeTranslator.open.isNotEmpty() && SystemClock.elapsedRealtime() < settle) Thread.sleep(100)
            val left = NativeTranslator.open.values.toList()
            Runtime.getRuntime().gc()
            Thread.sleep(500)
            val pssAfter = android.os.Debug.getPss() / 1024
            Trace.event("unload_all_done", "pss_before_mb" to pssBefore, "pss_after_mb" to pssAfter, "left" to left,
                "recognizer_freed" to recognizerFreed, "still_busy" to stillBusy)
            Trace.system("unload_all")
            main.post {
                unloadingAll = false
                state.unloading = false
                val ok = left.isEmpty() && recognizerFreed
                state.unloadLine = (if (ok) "Все модели выгружены" else "⚠ Не всё выгрузилось: " +
                    (left.map { Catalog.byFile(it)?.label ?: it } + listOfNotNull("распознавание иврита".takeIf { !recognizerFreed })).joinToString(", ") +
                    ". Пришли журнал") +
                    String.format(Locale("ru"), ". Память приложения: было %.1f ГБ, стало %.1f ГБ. Следующий звонок загрузит их заново", pssBefore / 1024.0, pssAfter / 1024.0)
                refreshModel()
                refreshPack()
                metrics()
            }
        }
    }

    /** A session or the owner's press: models load again as they are needed. */
    private fun releaseHold() {
        if (!holdUnloaded) return
        holdUnloaded = false
        if (pack.isReady() && engine.foreignAsr == null && !packBusy) loadPack()
    }

    private val idleRunnable = Runnable {
        val idle = isIdle()
        if (!idle) { idleSince = 0L; return@Runnable }
        if (idleSince == 0L) idleSince = SystemClock.elapsedRealtime()
        // the engine's final passes end with onSessionDone; if that never comes, two minutes of quiet are enough
        if (finalsDone || SystemClock.elapsedRealtime() - idleSince > 120_000) {
            if (hasPendingPass()) { pendingPasses(); return@Runnable }
            idleSince = 0L
            unloadTranslator("idle")
        } else idleCheck()
    }


    // the session
    private var session: History.Session? = null
    /** «Замер подсказок» pressed while old calls were being finished: it runs as soon as they are (0.19.2.1). */
    @Volatile private var prompterWanted = false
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
        state.version = BuildConfig.VERSION_NAME
        readPrefs()
        state.history.addAll(history.all())
        engine.keepWav = prefs.getBoolean("debug_wav", true)
        refreshAll()
        thread(name = "asr-load") {
            val ms = engine.warmUpRecognizer()
            Trace.event("asr_loaded", "ms" to ms, "model" to "ivrit-ai zipformer2-66m int8")
            main.post {
                state.asrReady = true
                pendingPasses()
                state.vocabularyLine = vocabularyLine()
                state.status = "Распознавание загружено за $ms мс"
            }
        }
        refreshOld()
        // models are loaded for a task (0.19.0): kept loaded from the start only when «Выгружать после звонка» is off
        if (!LiveSettings.unload && store.isReady(liveSpec)) loadTranslator()
        readBench()
        refreshPack()
        if (pack.isReady()) loadPack()
        main.postDelayed(object : Runnable {
            override fun run() {
                everySecond()
                main.postDelayed(this, 1000)
            }
        }, 1000)
        thread(name = "retention") { expire() }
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
        state.speedLine = engine.speed.main()?.let { sp -> (Catalog.byId(sp.model)?.label ?: sp.model) + ": " + sp.line() } ?: ""
        state.lagLine = if (lags.isEmpty()) "" else String.format(Locale.US,
            "Задержка %.1f с, у 9 из 10 слов до %.1f с", lags[lags.size / 2], lags[minOf(lags.size - 1, (lags.size * 9) / 10)]) +
            (engine.lastStats?.let { String.format(Locale.US, " · %.0f ток/с", it.tokensPerSecond) } ?: "")
        val input = when {
            !engine.isRecording -> "ввод выключен"
            engine.silenced -> "⚠ ${engine.source}: Android глушит звук"
            else -> String.format(Locale.US, "%s, уровень %.0f дБ", engine.source, engine.levelDb)
        }
        state.metrics = String.format(Locale.US, "%s\nраспознавание %.3f с на 1 с звука\nпамять приложения %d МБ, свободно %.1f ГБ\nслов с задержкой: %d",
            input, rtf, pss, mem.availMem / 1e9, lags.size)
        // 0.19.2.2 (Igor 01.12 «телефон тормозит, хотя написано, что загружена только 1B»): every model actually open,
        // whoever opened it, and what the processor is busy with now
        val inMemory = NativeTranslator.open.values.map { Catalog.byFile(it)?.label ?: it }
        val busy = listOfNotNull(
            state.session?.let { if (it.kind == "call") "звонок" else "запись с микрофона" },
            state.secondWhat.takeIf { state.secondFor != null && it.isNotBlank() },
            state.redoWhat.takeIf { state.redoing != null && it.isNotBlank() }?.let { "обработка записи: $it" },
            // the pass over my side of an old call runs by itself and shows nowhere else
            "фоновая расшифровка и перевод моей стороны старого звонка".takeIf { passRunning && state.redoing == null && state.secondFor == null },
            "замер".takeIf { benchRunning },
            "загрузка модели".takeIf { loading })
        // 0.19.3: «Выгрузить все модели» closes the recognizer too, so it is named only while it is loaded
        val all = listOfNotNull("распознавание".takeIf { engine.recognizerLoaded }) + inMemory
        state.memLine = "Сейчас в памяти: " + (if (all.isEmpty()) "ничего" else all.joinToString(", ")) +
            ". Сейчас работает: " + (if (busy.isEmpty()) "ничего" else busy.joinToString("; ")) +
            String.format(Locale("ru"), ". Приложение %.1f ГБ, свободно на телефоне %.1f ГБ из %.1f ГБ", pss / 1024.0, mem.availMem / 1e9, mem.totalMem / 1e9) +
            (if (holdUnloaded) ". Модели выгружены кнопкой: загрузятся на звонке или по нажатию" else "")
    }

    // ---------- settings ----------

    private fun readPrefs() {
        state.autostart = prefs.getBoolean("autostart", true)
        state.overlayOn = prefs.getBoolean("overlay", true)
        state.record = prefs.getBoolean("record", true)
        state.keepDays = prefs.getInt("keep_days", 30)
        state.showHebrew = prefs.getBoolean("show_hebrew", true)
        state.textSize = prefs.getString("text_size", "large") ?: "large"
        state.finalPass = LiveSettings.finalPass
        state.modelsLine = modelsLine()
        state.kleidiaiWanted = prefs.getBoolean("kleidiai", true)
        state.kleidiaiLoaded = NativeTranslator.kleidiaiLoaded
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
            "final_pass" -> { setKnob("final_pass", value); state.finalPass = LiveSettings.finalPass }
            "debug_wav" -> { prefs.edit().putBoolean(name, value.toBoolean()).apply(); engine.keepWav = value.toBoolean() }
        }
        state.tick++
    }

    fun pref(name: String): String = when (name) {
        "debug_wav" -> prefs.getBoolean(name, true).toString()
        else -> ""
    }

    override fun knob(name: String): String = if (name == "debug_wav") pref(name) else LiveSettings.snapshot()[name].toString()

    /** Writes one switch: LiveSettings, the saved value, the journal. False if LiveSettings refused it. */
    override fun setKnob(name: String, value: String): Boolean {
        if (name == "debug_wav") { setPref(name, value); return true }
        val from = LiveSettings.snapshot()[name]
        if (!LiveSettings.set(name, value)) return false
        knobs.edit().putString("knob_$name", value).apply()
        Trace.event("settings", "changed" to name, "from" to from, "to" to value, "settings" to LiveSettings.snapshot())
        state.finalPass = LiveSettings.finalPass
        state.tick++
        return true
    }

    private fun restoreKnobs() {
        for (name in LiveSettings.snapshot().keys - FIXED) knobs.getString("knob_$name", null)?.let { LiveSettings.set(name, it) }
        Trace.event("settings", "changed" to null, "settings" to LiveSettings.snapshot())
    }

    private fun vocabularyLine(): String {
        val v = engine.vocabulary.entries
        if (v.isEmpty()) return "Пусто"
        val names = v.take(3).joinToString(", ") { it.ru.ifEmpty { it.he } }
        return if (v.size > 3) "$names и ещё ${v.size - 3}" else names
    }

    private fun modelsLine(): String {
        val asr = runCatching { app.assets.list("asr")?.sumOf { name -> app.assets.openFd("asr/$name").use { it.length } } ?: 0L }.getOrDefault(0L)
        val mt = store.usedBytes()
        val langs = if (pack.isReady()) ", английский и русский ${mb(SpeechPack.SIZE)}" else ""
        return "Распознавание ${mb(asr)}, модели ${if (mt > 0) gb(mt) else "не скачаны"}$langs"
    }

    // ---------- the models: the catalog, the live translator ----------

    private val liveSpec: ModelSpec get() = Catalog.byId(LiveSettings.liveModel) ?: Catalog.LIVE_DEFAULT

    private fun refreshModel() {
        val m = liveSpec
        state.translatorReady = translator != null || (store.isReady(m) && loadFailed == null)
        state.model = when {
            translator != null -> ModelUi("${m.label} загружена", null, null, true)
            m.id in busyModels -> state.models[m.id] ?: state.model
            loadFailed != null -> ModelUi(loadFailed!!, null, null, false)
            store.isReady(m) && loading -> ModelUi("${m.label} загружается…", null, null, false)
            store.isReady(m) -> ModelUi("${m.label} скачана. Загружается на время звонка", null, null, true)
            else -> catalogUi(m)
        }
        refreshCatalog()
    }

    /** The line and button of one model of the catalog. */
    private fun catalogUi(m: ModelSpec): ModelUi = when {
        m.id in busyModels -> state.models[m.id] ?: ModelUi("…", "Стоп", null, false)
        store.isReady(m) -> ModelUi("Скачана, ${gb(m.size)}" + if (translator?.modelId == m.id) ", загружена" else "", "Удалить", null, true)
        store.needsCheck(m) -> ModelUi("Скопирована, нужна проверка", "Проверить", null, false)
        else -> {
            val part = store.partialBytes(m)
            if (part > 0) ModelUi("Скачано ${gb(part)} из ${gb(m.size)}", "Докачать", part.toFloat() / m.size, false)
            else ModelUi("Не скачана, ${gb(m.size)}", "Скачать", null, false)
        }
    }

    private fun refreshCatalog() {
        for (m in Catalog.ALL) if (m.id !in busyModels) state.models[m.id] = catalogUi(m)
        state.downloaded.clear()
        state.downloaded.addAll(Catalog.ALL.filter { store.isReady(it) }.map { it.id })
    }

    /** The live translator's button on the first-run screen. */
    override fun modelAction() = modelAction(liveSpec.id)

    /** Download, check or stop one model of the catalog (a ready model is deleted with [deleteModel]). */
    override fun modelAction(id: String) {
        val m = Catalog.byId(id) ?: return
        if (m.id in busyModels) {
            store.cancelled[m.id] = true
            return
        }
        if (store.isReady(m)) return
        busyModels += m.id
        val checking = store.needsCheck(m)
        state.models[m.id] = (state.models[m.id] ?: catalogUi(m)).copy(action = "Стоп")
        refreshModel()
        Trace.event("model_action", "model" to m.id, "check" to checking)
        thread(name = "model-${m.id}") {
            fun show(ui: ModelUi) = main.post {
                state.models[m.id] = ui
                if (m.id == liveSpec.id) state.model = ui
            }
            try {
                if (checking) {
                    store.cancelled[m.id] = false
                    val ok = store.verify(m) { done, total -> show(ModelUi("Проверяю ${percent(done, total)}", "Стоп", done.toFloat() / maxOf(total, 1), false)) }
                    if (!ok) throw IllegalStateException("Файл модели не совпал с контрольной суммой")
                } else {
                    store.download(m) { done, total ->
                        show(ModelUi("Скачано ${gb(done)} из ${gb(total)} (${percent(done, total)})", "Стоп", done.toFloat() / maxOf(total, 1), false))
                    }
                }
                Trace.event("model_ready", "model" to m.id, "bytes" to m.size)
                main.post {
                    busyModels -= m.id
                    if (m.id == liveSpec.id) loadFailed = null
                    refreshModel()
                    state.modelsLine = modelsLine()
                    if (m.id == liveSpec.id && (!LiveSettings.unload || session != null)) loadTranslator()
                }
            } catch (e: Throwable) {
                Trace.error("model_action", e, "model" to m.id)
                main.post {
                    busyModels -= m.id
                    refreshModel()
                    state.models[m.id] = catalogUi(m).copy(line = "Не получилось: ${e.message}")
                    if (m.id == liveSpec.id) state.model = state.model.copy(line = "Модель: ${e.message}")
                }
            }
        }
    }

    /** Deletes one model's files on the owner's press (the settings ask first). The live translator in use is closed first. */
    override fun deleteModel(id: String) {
        val m = Catalog.byId(id) ?: return
        if (m.id in busyModels) return
        if (translator?.modelId == m.id) {
            if (session != null || passRunning || benchRunning) { state.note = "Сейчас модель занята, удалю после звонка"; return }
            unloadTranslator("delete")
        }
        thread(name = "model-delete") {
            val freed = runCatching { store.delete(m) }
            Trace.event("model_deleted", "model" to m.id, "freed" to freed.getOrNull(), "error" to freed.exceptionOrNull()?.message)
            main.post {
                state.status = freed.fold({ "Удалил ${m.label}: освободилось ${gb(it)}" }, { "Не удалось удалить: ${it.message}" })
                refreshModel()
                state.modelsLine = modelsLine()
            }
        }
    }

    /** The model of a task: the next load of that task takes it. */
    override fun chooseModel(task: String, id: String) {
        if (!setKnob("model:$task", id)) return
        if (task == "live" && translator != null && translator?.modelId != id) {
            // the new one is loaded now if the old one was kept loaded, or at the next call
            if (session == null && !passRunning && !benchRunning) {
                unloadTranslator("model_changed")
                if (!LiveSettings.unload && store.isReady(liveSpec)) loadTranslator()
            } else state.note = "Новая модель перевода начнёт работать со следующего звонка"
        }
        refreshModel()
    }


    /** Loads the live translator if it is not loaded (0.19.0: for a session or a pass), then runs `then` on the main thread. */
    private fun withTranslator(then: (() -> Unit)? = null) {
        if (translator != null) { then?.invoke(); return }
        if (then == null && holdUnloaded) return   // «Выгрузить все модели»: no reload by itself
        if (!store.isReady(liveSpec)) {
            if (then != null) state.note = "Модель перевода не скачана: Настройки → Модели"
            return
        }
        if (then != null) afterLoad += then
        if (!loading) loadTranslator()
    }

    /** The load that set [loading]. */
    private var loadingGen = 0

    /** A load whose model was unloaded before it was in place: [loading] ends unless a newer load runs (before 0.19.3 it stayed on). */
    private fun superseded(gen: Int) {
        if (loadingGen != gen) return
        loading = false
        engine.translatorLoading = false
        afterLoad.clear()
        refreshModel()
    }

    /** Loads the translator and puts it in place of the one in use between two calls; on failure the old one stays. */
    private fun loadTranslator() {
        val gen = ++loadGen
        val m = liveSpec
        if (!store.isReady(m)) return
        loadingGen = gen
        loading = true
        engine.translatorLoading = true
        state.status = "Загружаю ${m.label}…"
        refreshModel()
        thread(name = "mt-load") {
            val t0 = SystemClock.elapsedRealtime()
            try {
                val f = store.file(m)
                val t = Translator(f, THREADS)
                if (gen != loadGen) { t.close(); main.post { superseded(gen) }; return@thread }
                t.russianTarget = LiveSettings.targetFor(m.id, "ru")
                val loadMs = SystemClock.elapsedRealtime() - t0
                val check = t.translate(CHECK_PHRASE)
                val ms = SystemClock.elapsedRealtime() - t0
                val sane = Translator.looksRussian(check)
                Trace.event("mt_loaded", "model" to f.name, "id" to m.id, "bytes" to f.length(), "threads" to THREADS,
                    "n_ctx" to 2048, "load_ms" to loadMs, "warmup_ms" to ms - loadMs, "kleidiai" to NativeTranslator.kleidiaiLoaded,
                    "check_he" to CHECK_PHRASE, "check_ru" to check, "check_ok" to sane, "warmup_stats" to t.lastStats.toString())
                Trace.system("mt_loaded")
                if (!sane) {
                    runCatching { t.close() }
                    main.post {
                        loading = false
                        engine.translatorLoading = false
                        loadFailed = "Модель выдаёт не перевод"
                        afterLoad.clear()
                        state.status = "${m.label} выдаёт не перевод: «${check.take(80)}». Перевод выключен, пришли журнал"
                        refreshModel()
                    }
                    return@thread
                }
                if (gen != loadGen) {   // unloaded while it warmed up («Выгрузить все модели», a model change)
                    runCatching { t.close() }
                    main.post { superseded(gen) }
                    return@thread
                }
                val old = engine.attachTranslator(t)
                if (old !== t) old?.close()
                main.post {
                    translator = t
                    loading = false
                    engine.translatorLoading = false
                    loadFailed = null
                    val speed = String.format(Locale.US, "%.0f ток/с", t.lastStats.tokensPerSecond)
                    state.status = "${m.label} загружена за ${"%.1f".format(Locale.US, ms / 1000.0)} с, $speed: «$check»"
                    refreshModel()
                    val waiting = afterLoad.toList()
                    afterLoad.clear()
                    waiting.forEach { it() }
                    pendingPasses()
                    idleCheck()
                }
            } catch (e: Throwable) {
                Trace.error("mt_load_error", e, "model" to m.file)
                main.post {
                    loading = false
                    engine.translatorLoading = false
                    afterLoad.clear()
                    loadFailed = "Модель не загрузилась: ${e.message}"
                    state.status = "${m.label} не загрузилась: ${e.message}"
                    refreshModel()
                }
            }
        }
    }

    /** Closes the translator (between two calls, the engine holds its lock while a call runs). */
    private fun unloadTranslator(why: String) {
        val t = translator ?: return
        translator = null
        loadGen++
        thread(name = "mt-unload") {
            val old = engine.attachTranslator(null)
            runCatching { (old ?: t).close() }
            if (old != null && old !== t) runCatching { t.close() }
            Trace.event("mt_unloaded", "model" to t.modelName, "why" to why)
            Trace.system("mt_unloaded")
            main.post { refreshModel() }
        }
    }


    /**
     * After a call (0.19.0, «выгрузка после звонка»): once nothing uses the translator (no session, its cards done, no
     * pass after the call, no speed test), it is closed and its memory goes back to the phone; the next call loads it.
     */
    private fun idleCheck() {
        main.removeCallbacks(idleRunnable)
        if (!LiveSettings.unload || translator == null) return
        main.postDelayed(idleRunnable, IDLE_MS)
    }


    private fun refreshOld() {
        val old = store.oldFiles()
        state.oldBytes = old.sumOf { it.length() }
        state.oldLine = if (old.isEmpty()) "Других файлов моделей нет" else "Файлы прошлых моделей: ${old.size}, ${gb(state.oldBytes)}"
    }

    override fun cleanup() {
        if (busyModels.isNotEmpty()) {
            state.status = "Подожди: файл модели ещё готовится"
            return
        }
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

    // ---------- KleidiAI and the speed test ----------

    /** KleidiAI switch: saved now, the library is chosen at the next start of the app. */
    override fun setKleidiai(on: Boolean) {
        prefs.edit().putBoolean("kleidiai", on).apply()
        state.kleidiaiWanted = on
        Trace.event("prefs", "changed" to "kleidiai", "to" to on, "loaded" to NativeTranslator.kleidiaiLoaded)
    }

    /** Restarts the app's process so a new KleidiAI choice takes effect; refused during a call. */
    override fun restartApp() {
        if (session != null || passRunning || benchRunning) { state.note = "Сейчас занято, перезапущу после звонка"; return }
        Trace.event("restart", "kleidiai" to state.kleidiaiWanted)
        Restart.now(app)
    }


    /**
     * «Замер скорости»: the same 20 phrases (Speed test) through `id` with the switches set now; each phrase first half,
     * then whole, as the live screen translates a growing sentence. With «Угадывать по черновику 1B» and a model other
     * than the 1B, the 1B translates the phrases first and its drafts are the guesses of the measured model.
     */
    override fun benchSpeed(id: String) {
        state.benchWhich = "speed"
        if (unloadingAll) { state.benchLine = "Подожди: выгружаю модели"; return }
        releaseHold()
        val m = Catalog.byId(id)?.takeIf { it.isTranslator } ?: return
        if (!store.isReady(m)) { state.benchLine = "${m.label} не скачана"; return }
        if (session != null || passRunning || benchRunning) { state.benchLine = "Сейчас занято, попробуй после звонка"; return }
        benchRunning = true
        state.benchRunning = true
        val draftFrom = Catalog.LIVE_DEFAULT.takeIf { LiveSettings.draftGuess && m.id != it.id && store.isReady(it) }
        val switches = Speed(model = m.id, kleidiai = NativeTranslator.kleidiaiLoaded, shortlist = LiveSettings.shortlistOf(m.id),
            guess = LiveSettings.guess, draft = draftFrom != null)
        state.benchLine = "Замер ${m.label}: ${switches.switches()}…"
        // one big model in memory at a time: the live translator goes for the test, the next call loads it again
        unloadTranslator("bench")
        main.removeCallbacks(idleRunnable)
        val stop = { session != null || unloadingAll }
        thread(name = "bench") {
            val t0 = SystemClock.elapsedRealtime()
            var result: Speed? = null
            var error: String? = null
            try {
                Thread.sleep(300)
                val drafts = draftFrom?.let { d ->
                    main.post { state.benchLine = "Замер ${m.label}: сначала черновики ${d.label}…" }
                    Translator(store.file(d), THREADS).use { t -> SpeedTest.drafts(t, LiveSettings.targetFor(d.id, "ru"), stop) }
                }
                Translator(store.file(m), THREADS).use { t ->
                    t.guess = if (LiveSettings.guess || drafts != null) Translator.GUESS else 0
                    result = SpeedTest.run(t, LiveSettings.targetFor(m.id, "ru"), drafts, switches, stop) { done, total ->
                        main.post { state.benchLine = "Замер ${m.label}: $done из $total" }
                    }
                }
            } catch (e: Throwable) {
                Trace.error("bench_speed", e, "model" to m.id)
                error = if (stop()) "начался звонок" else e.message ?: e.javaClass.simpleName
            }
            val seconds = (SystemClock.elapsedRealtime() - t0) / 1000.0
            val r = result
            if (r != null) {
                Trace.event("bench_speed", "model" to m.id, "seconds" to seconds, "speed" to r.toJson().toString(), "library" to NativeTranslator.library)
                val line = SpeedTest.resultLine(m.label, r, seconds)
                runCatching { File(app.getExternalFilesDir(null), "bench.txt").appendText(SimpleDateFormat("dd.MM HH:mm", Locale.US).format(Date()) + " " + line + "\n") }
            }
            main.post {
                benchRunning = false
                state.benchRunning = false
                state.benchLine = r?.let { SpeedTest.resultLine(m.label, it, seconds) } ?: "Замер не получился: $error"
                readBench()
                if (!LiveSettings.unload && store.isReady(liveSpec)) withTranslator()
                pendingPasses()
            }
        }
    }


    /** The last speed tests, newest first (bench.txt, kept with the journal). */
    private fun readBench() {
        val lines = runCatching { File(app.getExternalFilesDir(null), "bench.txt").readLines() }.getOrDefault(emptyList())
        state.benchHistory.clear()
        state.benchHistory.addAll(lines.filter { it.contains("ток/с") }.takeLast(8).reversed())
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
        if (session?.kind == "call") return
        if (session != null) stopSession()
        begin("call")
    }

    /** The phone call ended. */
    fun callEnded() {
        if (session?.kind == "call") stopSession()
    }

    override fun startMic() {
        if (!state.micAllowed) {
            state.note = "Нужен доступ к микрофону"
            return
        }
        if (audio.mode == AudioManager.MODE_IN_CALL) {
            callStarted()
            return
        }
        if (session != null) return
        begin("mic")
    }

    private fun begin(kind: String) {
        releaseHold()
        val id = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val s = History.Session(id, kind, System.currentTimeMillis())
        session = s
        cardsOwner = s
        startedAt = SystemClock.elapsedRealtime()
        menu.reset()
        state.cards.clear()
        state.menu.clear()
        state.partial = null
        state.elapsed = 0
        val record = kind == "call" && state.record
        state.session = SessionUi(kind, if (kind == "call") "Звонок" else "Микрофон", s.startMs, recording = record)
        if (state.testArmed && kind == "call") Trace.event("test_call", "armed" to true)
        CallService.update(app, mic = kind == "mic")
        engine.tap = null
        if (record) {
            val r = Recorder(app, "HebrewLive-$id")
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
        }
        engine.speed.reset()
        finalsDone = false
        main.removeCallbacks(idleRunnable)
        withTranslator()   // loaded for the session (0.19.0); a model call waits for it while it loads
        engine.start(if (kind == "call") LiveEngine.Mode.CALL else LiveEngine.Mode.MIC, id)
        Trace.event("session_begin", "id" to id, "kind" to kind, "record" to record)
        changed()
    }

    /** My own voice for the recording, while the call session runs; tries again if it was not given at once. */
    private fun uplinkLoop(r: Recorder) {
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
        val r = recorder
        recorder = null
        val sec = second
        state.session = null
        state.partial = null
        changed()
        thread(name = "session-stop") {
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
                finalsDone = true
                (history.get(name) ?: cardsOwner?.takeIf { it.id == name })?.let { owner -> engine.speed.main()?.let { owner.speed = it } }
            }
            idleCheck()
            val s = history.get(name) ?: cardsOwner?.takeIf { it.id == name } ?: return@post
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
            val ok = tone || (calls.isConnected && calls.key(digit))
            Trace.event("dtmf", "digit" to digit.toString(), "ok" to ok, "how" to (if (tone) "tone" else "key"),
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
        val snap = CardUi(card.id, card.words.map { it.text }, card.covered, card.russianText(), !card.closing && !card.closed,
            card.start, side, card.settled, card.lang,
            card.speech.map { SpeechUi(it.speech.lang, it.speech.text, it.ru ?: if (it.speech.lang == "ru") it.speech.text else null) }, card.langSet)
        val owner = cardsOwner
        main.post {
            if (owner === session || owner === cardsOwner) {
                if (owner === session) {
                    val at = state.cards.indexOfFirst { it.id == snap.id }
                    if (at >= 0) state.cards[at] = snap else state.cards.add(snap)
                    while (state.cards.size > 200) state.cards.removeAt(0)
                    if (menu.update(snap.id, snap.hebrew, snap.russian, snap.at)) {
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
        state.history.firstOrNull { it.kind == "call" && it.sides == "both" && !it.meDone && it.recording != null }

    private fun hasPendingPass(): Boolean = (state.asrReady && nextPending() != null) || nextSecond() != null

    /** The model of the second translation (the «second» task), MiLMMT-4B by default. */
    private val secondSpec: ModelSpec get() = Catalog.byId(LiveSettings.models["second"] ?: "") ?: Catalog.byId(Catalog.DEFAULTS.getValue("second"))!!

    /** A call that wants its second translation now (0.19.1): after its cards are closed and my side is done. */
    private fun nextSecond(): History.Session? {
        val m = secondSpec
        if (!store.isReady(m)) return null
        return state.history.firstOrNull {
            (it.id in secondWanted || (LiveSettings.secondPass && it.startMs >= secondSince)) && SecondPass.needed(it, m.id) &&
                !(cardsOwner?.id == it.id && cardsDone != it.id) && !(it.sides == "both" && !it.meDone && it.recording != null)
        }
    }

    /** After a call: my side with the live translator, then the second translation with its own model, then idle. */
    private fun pendingPasses() {
        if (holdUnloaded || unloadingAll) return
        if (passRunning || benchRunning || session != null || loading) return
        if (prompterWanted) { benchPrompter(); return }
        val mine = if (state.asrReady) nextPending() else null
        if (mine != null) {
            if (translator == null) { withTranslator { pendingPasses() }; return }
            runPass(mine, mine = true)
            return
        }
        nextSecond()?.let { runSecond(it); return }
        idleCheck()
    }

    /** «Второй перевод» on the call's screen: this call next, whenever it was. */
    override fun secondPass(id: String) {
        val s = history.get(id) ?: return
        val m = secondSpec
        if (!store.isReady(m)) { state.note = "${m.label} не скачана: Настройки → Модели"; return }
        if (!SecondPass.needed(s, m.id)) {
            if (s.second == m.id && s.secondDone) { s.secondDone = false; s.secondSpeed = null }   // once more, on the owner's press
            else { state.note = if (s.target != "ru") "Второй перевод только на русский" else "Переводить нечего"; return }
        }
        secondWanted += id
        releaseHold()
        if (passRunning || benchRunning || session != null) { state.note = "Переведу, когда процессор освободится"; return }
        pendingPasses()
    }

    /**
     * The second translation of `s` (0.19.1): the live translator is closed, the «second» model loaded for it alone (one
     * big model in memory at a time) and closed after it. A call that begins stops it at the next token; the lines done
     * stay, the rest follows after that call.
     */
    private fun runSecond(s: History.Session) {
        val m = secondSpec
        passRunning = true
        secondWanted.remove(s.id)
        SecondPass.begin(s, m.id)
        val lines = SecondPass.lines(s)
        state.secondFor = s.id
        state.secondWhat = "Второй перевод: загружаю ${m.label}…"
        main.removeCallbacks(idleRunnable)
        unloadTranslator("second")
        val stop = { session != null || engine.isRecording || unloadingAll }
        val draft = LiveSettings.draftGuess
        var sNow = s
        var lastKept = false   // the last call's result is kept already (by the queue step)
        thread(name = "second-4b") {
            val t0 = SystemClock.elapsedRealtime()
            var complete = false
            var failed: String? = null
            var speed = Speed(model = m.id, kleidiai = NativeTranslator.kleidiaiLoaded, shortlist = LiveSettings.shortlistOf(m.id),
                guess = LiveSettings.guess, draft = draft)
            try {
                val until = SystemClock.elapsedRealtime() + 5000
                while (engine.attached != null && SystemClock.elapsedRealtime() < until) Thread.sleep(50)
                if (stop()) return@thread
                Trace.system("second_load")
                Translator(store.file(m), LiveSettings.secondThreads).use { t ->
                    t.guess = if (LiveSettings.guess || draft) Translator.GUESS else 0
                    val raw = DirectModel(t, m.id, stop) { st -> if (st.tokens > 0) speed += st }
                    val mt = com.markin.hebrewlive.live.ClauseMt(raw, { engine.vocabulary }) { f ->
                        Trace.event("second_${f["ev"]}", *f.filterKeys { it != "ev" }.map { it.key to it.value }.toTypedArray())
                    }
                    Trace.system("second_loaded")
                    var cur = s
                    var curLines = lines
                    while (true) {
                        val one = cur
                        val oneT0 = SystemClock.elapsedRealtime()
                        complete = SecondPass.translate(curLines, mt, if (draft) { h -> t.hint(h) } else null, LiveSettings.secondContext, stop,
                            { n, total -> main.post { state.secondWhat = "Второй перевод ${m.label}: $n из $total" } }) { l, ru ->
                            main.post {
                                val i = one.lines.indexOfFirst { it.side == l.side && it.id == l.id }
                                if (i >= 0 && one.second == m.id) one.lines[i] = one.lines[i].copy(ru2 = ru)
                                state.historyVersion++
                            }
                        }
                        if (!complete || stop()) break
                        // 0.19.1.7 (Igor 01.12 «зачем»): the next call in the queue takes the model as it is loaded (7.5 s a load);
                        // it is closed only after the last one, so the next live call has its memory
                        val next = java.util.concurrent.FutureTask {
                            val sp = speed
                            val secs = (SystemClock.elapsedRealtime() - oneT0) / 1000.0
                            one.secondDone = true
                            one.secondSpeed = sp.takeIf { !it.isEmpty }
                            one.secondSeconds = secs
                            keep(one)
                            Trace.event("second_4b", "id" to one.id, "model" to m.id, "lines" to curLines.size, "complete" to true, "stopped" to false,
                                "seconds" to secs, "speed" to sp.toJson().toString(), "library" to NativeTranslator.library, "kept" to true)
                            nextSecond()?.takeIf { it.id != one.id && secondSpec.id == m.id }?.also {
                                secondWanted.remove(it.id)
                                SecondPass.begin(it, m.id)
                                state.secondFor = it.id
                            }
                        }
                        main.post(next)
                        cur = next.get() ?: run { lastKept = true; null } ?: break
                        curLines = SecondPass.lines(cur)
                        sNow = cur
                        speed = Speed(model = m.id, kleidiai = NativeTranslator.kleidiaiLoaded, shortlist = LiveSettings.shortlistOf(m.id),
                            guess = LiveSettings.guess, draft = draft)
                        t.forget()
                    }
                }
            } catch (e: Throwable) {
                Trace.error("second_4b", e, "id" to s.id, "model" to m.id)
                if (!stop()) failed = e.message ?: e.javaClass.simpleName
            } finally {
                val seconds = (SystemClock.elapsedRealtime() - t0) / 1000.0
                val s = sNow
                if (!lastKept) Trace.event("second_4b", "id" to s.id, "model" to m.id, "lines" to SecondPass.lines(s).size, "complete" to complete, "stopped" to stop(),
                    "seconds" to seconds, "speed" to speed.toJson().toString(), "library" to NativeTranslator.library, "threads" to LiveSettings.secondThreads)
                Trace.system("second_done")
                main.post {
                    passRunning = false
                    state.secondFor = null
                    state.secondWhat = ""
                    if (complete && !lastKept) {
                        s.secondDone = true
                        s.secondSpeed = speed.takeIf { !it.isEmpty }
                        s.secondSeconds = seconds
                    } else if (!complete && failed != null) {
                        s.secondDone = true   // not again by itself: a model that fails would fail after every call
                        state.note = "Второй перевод не получился: $failed"
                    }
                    keep(s)
                    if (!LiveSettings.unload && store.isReady(liveSpec) && session == null) withTranslator()
                    if (!stop()) pendingPasses()
                }
            }
        }
    }

    /**
     * «1B + 4B одновременно» (0.19.1, Igor 30.11): would the live translation keep up with a 4B translating beside it?
     * The 1B runs the speed test while the 4B translates the same phrases whole, round and round, until the 1B is done.
     * Shows the 1B's speed beside the 4B, the 4B's seconds per phrase, and the memory left with both loaded.
     */
    override fun benchParallel() {
        state.benchWhich = "parallel"
        if (unloadingAll) { state.benchLine = "Подожди: выгружаю модели"; return }
        releaseHold()
        val live = liveSpec
        val big = secondSpec
        if (!store.isReady(live) || !store.isReady(big)) { state.benchLine = "Нужны обе модели: ${live.label} и ${big.label}"; return }
        if (session != null || passRunning || benchRunning) { state.benchLine = "Сейчас занято, попробуй после звонка"; return }
        benchRunning = true
        state.benchRunning = true
        state.benchLine = "Замер ${live.label} + ${big.label} одновременно: загружаю…"
        unloadTranslator("bench")
        main.removeCallbacks(idleRunnable)
        val stop = { session != null || unloadingAll }
        val am = app.getSystemService(ActivityManager::class.java)
        fun freeMb(): Long = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.availMem / (1 shl 20)
        fun lowMemory(): Boolean = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.lowMemory
        thread(name = "bench-parallel") {
            val t0 = SystemClock.elapsedRealtime()
            var line: String? = null
            var error: String? = null
            try {
                Thread.sleep(300)
                val before = freeMb()
                Translator(store.file(big), THREADS).use { t4 ->
                    Translator(store.file(live), THREADS).use { t1 ->
                        val both = freeMb()
                        val low = lowMemory()
                        t1.guess = if (LiveSettings.guess) Translator.GUESS else 0
                        t4.guess = if (LiveSettings.guess) Translator.GUESS else 0
                        t4.russianTarget = LiveSettings.targetFor(big.id, "ru")
                        t4.translate(SpeedTest.PHRASES.first())   // warm-up, not counted
                        val over = java.util.concurrent.atomic.AtomicBoolean(false)
                        var bigSpeed = Speed(model = big.id, kleidiai = NativeTranslator.kleidiaiLoaded, shortlist = LiveSettings.shortlistOf(big.id), guess = LiveSettings.guess)
                        var phrases = 0
                        var bigMs = 0L
                        val worker = thread(name = "bench-4b") {
                            var i = 0
                            while (!over.get() && !stop()) {
                                val a = SystemClock.elapsedRealtime()
                                t4.forget()
                                t4.translate(SpeedTest.PHRASES[i % SpeedTest.PHRASES.size])
                                if (over.get() && phrases > 0) break   // cut by the end: not a whole phrase in the race
                                bigMs += SystemClock.elapsedRealtime() - a
                                bigSpeed += t4.lastStats
                                phrases++
                                i++
                            }
                        }
                        val switches = Speed(model = live.id, kleidiai = NativeTranslator.kleidiaiLoaded, shortlist = LiveSettings.shortlistOf(live.id),
                            guess = LiveSettings.guess)
                        val small = SpeedTest.run(t1, LiveSettings.targetFor(live.id, "ru"), null, switches, stop) { done, total ->
                            main.post { state.benchLine = "Замер ${live.label} + ${big.label} одновременно: $done из $total" }
                        }
                        over.set(true)
                        worker.join()
                        val lowAfter = lowMemory()
                        val seconds = (SystemClock.elapsedRealtime() - t0) / 1000.0
                        Trace.event("bench_parallel", "live" to live.id, "second" to big.id, "seconds" to seconds,
                            "live_speed" to small.toJson().toString(), "second_speed" to bigSpeed.toJson().toString(),
                            "second_phrases" to phrases, "second_ms" to bigMs, "free_mb_before" to before, "free_mb_both" to both,
                            "low_memory" to (low || lowAfter), "library" to NativeTranslator.library)
                        line = SpeedTest.parallelLine(live.label, small, big.label, bigSpeed, phrases, bigMs / 1000.0, before, both, low || lowAfter)
                    }
                }
            } catch (e: Throwable) {
                Trace.error("bench_parallel", e)
                error = if (stop()) "начался звонок" else e.message ?: e.javaClass.simpleName
            }
            line?.let { l -> runCatching { File(app.getExternalFilesDir(null), "bench.txt").appendText(SimpleDateFormat("dd.MM HH:mm", Locale.US).format(Date()) + " " + l + "\n") } }
            main.post {
                benchRunning = false
                state.benchRunning = false
                state.benchLine = line ?: "Замер не получился: $error"
                readBench()
                if (!LiveSettings.unload && store.isReady(liveSpec)) withTranslator()
                pendingPasses()
            }
        }
    }

    /**
     * «Замер подсказок» (0.19.2.0, Igor 01.12 «Замерь на Pixel»): the reply-card prototype of the Mac (hebrew-live PR #49) on
     * the phone. Gemma 4 E4B (the summary's model) writes the cards for a goal (step A), then picks 3 of the Mac's 26 cards for
     * 15 invented clerk lines (step B); then MiLMMT-1B is loaded beside it, drafts the lines, and Gemma picks again. Writes
     * `bench_prompter` with every answer, the time and the memory; Gemma's cards go to files/prompter-<time>.json.
     */
    override fun benchPrompter() {
        state.benchWhich = "prompter"
        if (unloadingAll) { state.benchLine = "Подожди: выгружаю модели"; return }
        releaseHold()
        val gemma = Catalog.byId("gemma4-e4b-q4km")
        val live = liveSpec
        if (gemma == null || !store.isReady(gemma) || !store.isReady(live)) {
            state.benchLine = "Нужны обе модели: Gemma 4 E4B и ${live.label}"; return
        }
        // 0.19.2.1 (Igor 01.12 «Сейчас занято… я звонил очень давно»): after an update the app finishes old calls in the
        // background (my side, the second translation), and the bench refused. Now it says what is busy and waits its turn.
        if (benchRunning) { state.benchLine = "Замер уже идёт"; return }
        if (session != null) { state.benchLine = "Замер подсказок: сейчас идёт ${if (state.session?.kind == "call") "звонок" else "запись с микрофона"}, останови её и нажми ещё раз"; return }
        if (passRunning || loading) {
            prompterWanted = true
            val what = state.secondWhat.ifBlank { state.redoWhat }.ifBlank { "фоновый перевод старых звонков" }
            state.benchLine = "Замер подсказок начнётся сам, когда закончится: $what"
            Trace.event("bench_prompter_queued", "pass_running" to passRunning, "loading" to loading, "what" to what)
            return
        }
        prompterWanted = false
        benchRunning = true
        state.benchRunning = true
        state.benchLine = "Замер подсказок: загружаю Gemma…"
        unloadTranslator("bench")
        main.removeCallbacks(idleRunnable)
        val stop = { session != null || unloadingAll }
        val am = app.getSystemService(ActivityManager::class.java)
        fun freeMb(): Long = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.availMem / (1 shl 20)
        fun lowMemory(): Boolean = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.lowMemory
        fun show(text: String) = main.post { state.benchLine = "Замер подсказок: $text" }
        thread(name = "bench-prompter") {
            var line: String? = null
            var error: String? = null
            try {
                Thread.sleep(300)
                val freeBefore = freeMb()
                var low = lowMemory()
                val a = SystemClock.elapsedRealtime()
                Translator(store.file(gemma), LiveSettings.secondThreads).use { g ->
                    val loadMs = SystemClock.elapsedRealtime() - a
                    val freeGemma = freeMb()
                    g.guess = if (LiveSettings.guess) Translator.GUESS else 0
                    g.target("")   // Hebrew and Russian both: no shortlist
                    // Step A: the cards before the call
                    show("Gemma пишет карточки (2–4 мин)…")
                    var chars = 0
                    val b = SystemClock.elapsedRealtime()
                    val raw = g.generateRaw(Prompter.preparePrompt(), 1500, null, -1) { text, _ ->
                        if (text.length - chars > 200) { chars = text.length; show("Gemma пишет карточки, ${text.length} знаков…") }
                        !stop()
                    }
                    val prepMs = SystemClock.elapsedRealtime() - b
                    val prep = g.lastStats
                    val cards = Prompter.cardsIn(raw)
                    if (stop()) throw IllegalStateException("начался звонок")
                    runCatching { File(app.filesDir, "prompter-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".json").writeText(raw) }
                    Trace.event("bench_prompter_cards", "ms" to prepMs, "prompt_tokens" to prep.promptTokens, "prompt_ms" to prep.promptMs,
                        "first_token_ms" to prep.firstTokenMs, "tokens" to prep.tokens, "gen_ms" to prep.genMs, "stop" to prep.stop,
                        "cards" to cards, "text" to raw, "threads" to LiveSettings.secondThreads, "free_mb" to freeMb(), "pss_mb" to android.os.Debug.getPss() / 1024)
                    // Step B: Gemma alone, the Mac's 1B drafts
                    fun pick(id: String, he: String, draft: String): Prompter.Pick {
                        val c = SystemClock.elapsedRealtime()
                        val out = g.generateRaw(Prompter.pickPrompt(he, draft), 24, null, -1) { _, _ -> !stop() }
                        val st = g.lastStats
                        return Prompter.Pick(id, SystemClock.elapsedRealtime() - c, st.promptTokens, st.reusedTokens, st.tokens, out, Prompter.picked(out))
                    }
                    val alone = Prompter.LINES.mapIndexed { k, (id, he, draft) ->
                        if (stop()) throw IllegalStateException("начался звонок")
                        show("подбор карточек ${k + 1} из ${Prompter.LINES.size}")
                        pick(id, he, draft)
                    }
                    Trace.event("bench_prompter_pick", "with_1b" to false, "picks" to org.json.JSONArray(alone.map { org.json.JSONObject(mapOf(
                        "id" to it.id, "ms" to it.ms, "prompt_tokens" to it.promptTokens, "reused" to it.reused, "tokens" to it.tokens,
                        "text" to it.text, "hit" to it.hit)) }).toString())
                    // With MiLMMT-1B beside it: its drafts, then Gemma picks again
                    show("загружаю ${live.label} рядом с Gemma…")
                    val d = SystemClock.elapsedRealtime()
                    Translator(store.file(live), THREADS).use { t1 ->
                        val oneLoadMs = SystemClock.elapsedRealtime() - d
                        val freeBoth = freeMb()
                        val pssBoth = android.os.Debug.getPss() / 1024
                        low = low || lowMemory()
                        t1.guess = if (LiveSettings.guess) Translator.GUESS else 0
                        t1.russianTarget = LiveSettings.targetFor(live.id, "ru")
                        val oneMs = ArrayList<Long>()
                        val drafts = Prompter.LINES.map { (_, he, _) ->
                            val e = SystemClock.elapsedRealtime()
                            val ru = t1.translate(he)
                            oneMs += SystemClock.elapsedRealtime() - e
                            ru
                        }
                        val both = Prompter.LINES.mapIndexed { k, (id, he, _) ->
                            if (stop()) throw IllegalStateException("начался звонок")
                            show("подбор с 1B в памяти ${k + 1} из ${Prompter.LINES.size}")
                            pick(id, he, drafts[k])
                        }
                        low = low || lowMemory()
                        Trace.event("bench_prompter_pick", "with_1b" to true, "drafts" to org.json.JSONArray(drafts).toString(),
                            "one_ms" to org.json.JSONArray(oneMs).toString(), "one_load_ms" to oneLoadMs,
                            "picks" to org.json.JSONArray(both.map { org.json.JSONObject(mapOf(
                                "id" to it.id, "ms" to it.ms, "prompt_tokens" to it.promptTokens, "reused" to it.reused, "tokens" to it.tokens,
                                "text" to it.text, "hit" to it.hit)) }).toString(),
                            "free_mb_before" to freeBefore, "free_mb_gemma" to freeGemma, "free_mb_both" to freeBoth, "pss_mb_both" to pssBoth, "low_memory" to low)
                        line = Prompter.resultLine(loadMs, prep, prepMs, cards, alone, oneLoadMs, oneMs, both, freeBefore, freeGemma, freeBoth, pssBoth, low)
                    }
                }
                Trace.event("bench_prompter", "line" to line, "library" to NativeTranslator.library)
            } catch (e: Throwable) {
                Trace.error("bench_prompter", e)
                error = if (stop()) "начался звонок" else e.message ?: e.javaClass.simpleName
            }
            line?.let { l -> runCatching { File(app.getExternalFilesDir(null), "bench.txt").appendText(SimpleDateFormat("dd.MM HH:mm", Locale.US).format(Date()) + " " + l + "\n") } }
            main.post {
                benchRunning = false
                state.benchRunning = false
                state.benchLine = line ?: "Замер подсказок не получился: $error"
                readBench()
                if (!LiveSettings.unload && store.isReady(liveSpec)) withTranslator()
                pendingPasses()
            }
        }
    }

    override fun redo(id: String) {
        val s = history.get(id) ?: return
        if (unloadingAll) { state.note = "Подожди: выгружаю модели"; return }
        releaseHold()
        if (s.recording == null) { state.note = "Записи нет: переводить нечего"; return }
        if (passRunning || benchRunning || session != null) { state.note = "Сейчас занято, попробуй после звонка"; return }
        if (translator == null) { state.note = "Загружаю модель перевода…"; withTranslator { redo(id) }; return }
        runPass(s, mine = false)
    }

    // ---------- a recorded call: its language, transcript and translation, each on the owner's press ----------

    private fun busyWith(id: String, what: String): Boolean {
        if (unloadingAll) { state.note = "Подожди: выгружаю модели"; return true }
        releaseHold()
        if (passRunning || benchRunning || session != null || engine.isRecording) { state.note = "Сейчас занято, попробуй после звонка"; return true }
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
            if (!ok) state.note = if (stop()) (if (unloadingAll) "Остановил: выгружаю модели" else "Остановил: начался звонок") else failed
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
        val stop = { session != null || engine.isRecording || unloadingAll }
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
        val stop = { session != null || engine.isRecording || unloadingAll }
        thread(name = "translate") {
            val t0 = SystemClock.elapsedRealtime()
            var ok = false
            try {
                val mt = engine.sentenceMt()
                val lines = s.lines.toList()
                val done = mutableMapOf<Pair<String, Int>, String>()
                var n = 0
                for (side in lines.map { it.side }.distinct()) {
                    val context = ArrayDeque<Pair<String, String>>()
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
        val stop = { session != null || engine.isRecording || unloadingAll }
        thread(name = "second-pass") {
            val t0 = SystemClock.elapsedRealtime()
            var ok = false
            try {
                val pcm = Recorder.decode(app, s.recording!!, stop) ?: return@thread
                val mt = engine.sentenceMt()
                fun lines(samples: ShortArray, side: String, idBase: Int): List<History.Line>? {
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
                val me = if (s.sides == "both") (lines(pcm.second, "me", 100_000) ?: return@thread).filter { line ->
                    val echo = heard.any { sameWords(line.he, it.he) }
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
                    s.secondDone = false   // new lines: the second translation does them too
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

    override fun deleteCall(id: String) {
        val s = history.get(id) ?: return
        if (playerId == id) stopPlayer()
        s.recording?.let { Recorder.delete(app, it) }
        history.delete(id)
        state.history.removeAll { it.id == id }
        Trace.event("history_delete", "id" to id)
    }

    /** Recordings older than the kept days go; their text stays. */
    private fun expire() {
        for (s in history.expired(state.keepDays)) {
            s.recording?.let { Recorder.delete(app, it) }
            s.recording = null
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
        private const val THREADS = 4
        /** Quiet after a call before the translator is closed (0.19.0). */
        private const val IDLE_MS = 15_000L
        private val FIXED = setOf("translator", "threads", "alignatt", "recheck", "recheck_split")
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
