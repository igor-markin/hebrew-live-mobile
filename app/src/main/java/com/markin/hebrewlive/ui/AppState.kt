package com.markin.hebrewlive.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.markin.hebrewlive.History

/** One card of the live screen as the screen shows it: a snapshot, the engine's card keeps changing. */
data class CardUi(
    val id: Int,
    val hebrew: List<String>,
    val covered: Int,
    val russian: String,
    val open: Boolean = false,
    /** Seconds from the session's start. */
    val at: Double = 0.0,
    /** "other", "me" or "mic". */
    val side: String = "other",
    /** The final pass is done (replaced, or the draft kept): «чистовик». */
    val final: Boolean = false,
    /** "he"; "ru" or "en": the card is Russian or English speech, `russian` is it (or its translation). */
    val lang: String = "he",
    /** English and Russian phrases heard in the card's time: all of it, or a part of a Hebrew card. */
    val speech: List<SpeechUi> = emptyList(),
    /** The owner chose the language. */
    val langSet: Boolean = false,
)

/** One English or Russian phrase of a card: as heard, and in Russian (null while it is being translated). */
data class SpeechUi(val lang: String, val text: String, val ru: String?)

/** One button of the answering machine's menu. */
data class MenuItemUi(val digit: Char, val label: String, val hebrew: String, val now: Boolean)

/** A session going on now. */
data class SessionUi(
    val kind: String,              // "call" or "mic"
    val title: String,
    val startMs: Long,
    /** What is heard now («звонок, голос собеседника», «микрофон»), null while nothing is open. */
    val input: String? = null,
    val recording: Boolean = false,
    /** The recording has my side too. */
    val bothSides: Boolean = false,
    val paused: Boolean = false,
)

/** The app's own shell process for call audio (started over Wireless debugging, no Shizuku). */
enum class CallAccessUi { NOT_PAIRED, OFF, STARTING, READY }

/** The model download / check line on the debug and setup screens. */
data class ModelUi(val line: String, val action: String?, val progress: Float?, val ready: Boolean)

/** Everything the screens show; written on the main thread only. */
class AppState {
    var tick by mutableIntStateOf(0)
    /** A screen the app was asked to open (from the notification or the panel over the dialer). */
    var route by mutableStateOf<String?>(null)

    // readiness
    var micAllowed by mutableStateOf(false)
    var callAccess by mutableStateOf(CallAccessUi.NOT_PAIRED)
    /** Why the last start of the call-audio process failed, empty when it did not. */
    var callAccessError by mutableStateOf("")
    /** The app may switch Wireless debugging on by itself (after a reboot too). */
    var canSwitchWireless by mutableStateOf(false)
    var callLogAllowed by mutableStateOf(false)
    var overlayAllowed by mutableStateOf(false)
    var notificationsAllowed by mutableStateOf(false)
    var asrReady by mutableStateOf(false)
    var translatorReady by mutableStateOf(false)
    var model by mutableStateOf(ModelUi("Модель перевода не найдена", "Скачать", null, false))
    /** Every model of the catalog: its line and button, by id (0.19.0). */
    val models = mutableStateMapOf<String, ModelUi>()
    /** Ids of the models downloaded and checked. */
    val downloaded = mutableStateListOf<String>()
    /** KleidiAI: the saved switch, and whether the translator's library loaded now has it (they differ until a restart). */
    var kleidiaiWanted by mutableStateOf(true)
    var kleidiaiLoaded by mutableStateOf(false)
    /** «Замер скорости»: running, its last line, the last results (newest first). */
    var benchRunning by mutableStateOf(false)
    var benchLine by mutableStateOf("")
    val benchHistory = mutableStateListOf<String>()
    /** The call whose second translation (0.19.1, 4B) runs now, and how far it is. */
    var secondFor by mutableStateOf<String?>(null)
    var secondWhat by mutableStateOf("")
    /** The language pack: English and Russian in calls. */
    var speechPack by mutableStateOf(ModelUi("Не скачаны", "Скачать", null, false))
    /** Result of the test call: null before one, else whether the other side was heard. */
    var testHeard by mutableStateOf<Boolean?>(null)
    var testArmed by mutableStateOf(false)

    // the session
    var session by mutableStateOf<SessionUi?>(null)
    val cards = mutableStateListOf<CardUi>()
    var partial by mutableStateOf<String?>(null)
    val menu = mutableStateListOf<MenuItemUi>()
    /** A short line after «Нажать» or another action: shown for a few seconds. */
    var note by mutableStateOf<String?>(null)
    var elapsed by mutableStateOf(0L)
    var levelDb by mutableStateOf(-90.0)

    // the history
    val history = mutableStateListOf<History.Session>()
    /** The call shown on the call's screen is being translated again. */
    var redoing by mutableStateOf<String?>(null)
    /** Goes up when a call of the history changed inside (its lines): the screens read it to show the change. */
    var historyVersion by mutableIntStateOf(0)
    /** What is being done to it: «Расшифровываю…», «Перевожу: 3 из 20». */
    var redoWhat by mutableStateOf("")
    var playing by mutableStateOf<String?>(null)
    var playPosition by mutableStateOf(0.0)

    // settings mirrored from AppPrefs / LiveSettings
    var autostart by mutableStateOf(true)
    var overlayOn by mutableStateOf(true)
    var record by mutableStateOf(true)
    var keepDays by mutableIntStateOf(30)
    var finalPass by mutableStateOf(true)
    var showHebrew by mutableStateOf(true)
    var textSize by mutableStateOf("large")
    var vocabularyLine by mutableStateOf("")
    var modelsLine by mutableStateOf("")

    // debug
    var status by mutableStateOf("")
    var metrics by mutableStateOf("")
    /** «Память» in Модели (0.19.1.1): which model is in memory now, and the memory of the app and of the phone. */
    var memLine by mutableStateOf("")
    /** A translator is in memory and nothing uses it: «Выгрузить сейчас» can close it. */
    /** «Выгрузить все модели» (0.19.3): running now, and what it last said. */
    var unloading by mutableStateOf(false)
    var unloadLine by mutableStateOf("")
    /** The call whose WAV is being saved now. */
    var savingWav by mutableStateOf<String?>(null)
    /** Which test the last [benchLine] belongs to: "speed", "parallel" or "prompter" (0.19.3: its result under its button). */
    var benchWhich by mutableStateOf("")
    var lagLine by mutableStateOf("")
    /** The translator's speed in this session: «MiLMMT-1B 8 бит: 28 ток/с · 36 мс/токен · …» (0.19.0). */
    var speedLine by mutableStateOf("")
    var oldLine by mutableStateOf("")
    var oldBytes by mutableStateOf(0L)
    var sharing by mutableStateOf(false)
    /** The last journal save: where it went, or why not. */
    var logLine by mutableStateOf("")
    var version by mutableStateOf("")

    val ready: Boolean
        get() = micAllowed && callAccess == CallAccessUi.READY && overlayAllowed && asrReady && translatorReady
}

/** What the screens can ask for; the app's [com.markin.hebrewlive.Core] does it. Defaults do nothing (tests). */
interface AppActions {
    fun startMic() {}
    fun stopSession() {}
    fun togglePause() {}
    fun toDialer() {}
    fun press(digit: Char, fromApp: Boolean) {}
    fun requestMic() {}
    /** Opens Wireless debugging and waits for the pairing code in a notification. */
    fun pairCallAccess() {}
    /** Starts the call-audio process now. */
    fun startCallAccess() {}
    fun openWirelessDebugging() {}
    fun requestCallLog() {}
    fun requestOverlay() {}
    fun requestNotifications() {}
    fun armTest() {}
    fun modelAction() {}
    /** Download, check or stop one model of the catalog. */
    fun modelAction(id: String) {}
    /** Delete one downloaded model (asked first on the screen). */
    fun deleteModel(id: String) {}
    /** The model of a task: "live", "second", "summary". */
    fun chooseModel(task: String, id: String) {}
    /** KleidiAI on or off from the next start of the app. */
    fun setKleidiai(on: Boolean) {}
    /** Restarts the app so the KleidiAI switch takes effect. */
    fun restartApp() {}
    /** «Замер скорости» with model `id`. */
    fun benchSpeed(id: String) {}
    /** «1B + 4B одновременно»: the live model's speed test with the second model translating beside it (0.19.1). */
    fun benchParallel() {}
    /** «Замер подсказок»: Gemma writes reply cards for a goal and picks cards for clerk lines, alone and beside the 1B (0.19.2.0). */
    fun benchPrompter() {}
    /** The second translation (4B) of call `id`, now or when the processor is free. */
    fun secondPass(id: String) {}
    /** Download, stop or delete the language pack. */
    fun speechAction(delete: Boolean = false) {}
    /** The owner says what language card `id` of the live screen is: "he", "ru" or "en". */
    fun setLanguage(id: Int, lang: String) {}
    fun setPref(name: String, value: String) {}
    fun setKnob(name: String, value: String): Boolean = true
    fun knob(name: String): String = ""
    fun share() {}
    /** Saves the journal to Downloads, no share sheet. */
    fun saveLog() {}
    fun cleanup() {}
    /** «Выгрузить все модели»: stops background work and closes every model (0.19.3). */
    fun unloadAll() {}
    /** «Очистить журнал»: the journals and debug WAVs go, a new journal begins (asked first on the screen). */
    fun clearLog() {}
    fun nameOf(s: History.Session): String? = null
    fun play(id: String, at: Double?) {}
    fun seek(id: String, delta: Double) {}
    fun redo(id: String) {}
    fun shareCall(id: String) {}
    /** The call's recording recognized again, in `lang`: "auto", "he", "ru" or "en". The translation goes. */
    fun transcribeCall(id: String, lang: String) {}
    /** The call's transcript translated to `to`: "ru", "en" or "he". */
    fun translateCall(id: String, to: String) {}
    /** The call as a file to share: "txt" or "srt". */
    fun exportCall(id: String, format: String) {}
    /** What sound call `id` has to save as WAV: "call" (the recording), "asr" (the recognizer's debug WAV). */
    fun wavKinds(id: String): List<String> = emptyList()
    /** Saves call `id`'s sound as WAV to Downloads/Hebrew Live: `kind` "call" or "asr". */
    fun saveWav(id: String, kind: String) {}
    fun deleteCall(id: String) {}
    fun setupDone() {}
    fun leaveCall() {}
}
