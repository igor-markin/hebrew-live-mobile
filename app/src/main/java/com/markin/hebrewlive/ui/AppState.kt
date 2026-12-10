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

/** One phrase of mine sent into the call in Hebrew (0.22): as heard, in Hebrew, and what became of it. */
data class MineUi(val id: Int, val ru: String, val he: String?, val status: String, val at: Double = 0.0)

/** One button of the answering machine's menu. */
data class MenuItemUi(val digit: Char, val label: String, val hebrew: String, val now: Boolean)

/** One «other side» for «Пробный звонок» (0.26.0). */
data class SimSourceUi(val id: String, val title: String, val hint: String)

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
    /** «Пробный звонок» (0.26.0). */
    val sim: Boolean = false,
)

/** The app's own shell process for call audio (started over Wireless debugging, no Shizuku). */
enum class CallAccessUi { NOT_PAIRED, OFF, STARTING, READY }

/** The model download / check line on the debug and setup screens. */
data class ModelUi(val line: String, val action: String?, val progress: Float?, val ready: Boolean)

/** Everything the screens show; written on the main thread only. */
/** One model as «Настройки → О моделях» shows it (0.25.4): everything from the app's code and files, nothing typed in. */
data class ModelAbout(val purpose: String, val name: String, val version: String, val size: Long?, val source: String,
                      val license: String, val status: String)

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
    var showHebrew by mutableStateOf(true)
    var textSize by mutableStateOf("large")
    var modelsLine by mutableStateOf("")
    /** «О моделях» (0.25.4). */
    var about by mutableStateOf(emptyList<ModelAbout>())
    /** «Пробный звонок» (0.26.0): the files to play as the other side, and what is being prepared. */
    var simSources by mutableStateOf(emptyList<SimSourceUi>())
    var simNote by mutableStateOf("")

    // debug
    var status by mutableStateOf("")
    var metrics by mutableStateOf("")
    /** «Память» in Модели (0.19.1.1): which model is in memory now, and the memory of the app and of the phone. */
    var memLine by mutableStateOf("")
    /** The call whose WAV is being saved now. */
    var savingWav by mutableStateOf<String?>(null)
    var lagLine by mutableStateOf("")
    /** The translator's speed in this session: «MiLMMT-1B 8 бит: 28 ток/с · 36 мс/токен · …» (0.19.0). */
    var speedLine by mutableStateOf("")
    var oldLine by mutableStateOf("")
    var oldBytes by mutableStateOf(0L)
    var sharing by mutableStateOf(false)
    /** The last journal save: where it went, or why not. */
    var logLine by mutableStateOf("")
    var version by mutableStateOf("")
    /** «Голос в звонок» probe (0.21.0): the voices found, the chosen ones and the last result. */
    var voiceLine by mutableStateOf("")
    var voiceResult by mutableStateOf("")
    var heVoices by mutableStateOf(emptyList<String>())
    var ruVoices by mutableStateOf(emptyList<String>())
    var heVoice by mutableStateOf("")
    /** How fast the other side hears my voice, 0.9–1.4 (Igor 10.12: a choice in «Голоса»). */
    var voiceSpeed by mutableStateOf(1f)
    /** My voice in the call: "off" (as usual) or "hold" (while «Сказать» is on); what it does now. */
    var mineMode by mutableStateOf("off")
    var mineLine by mutableStateOf("")
    /** My microphone is off in the call (0.24.5): the call's mute, and nothing of mine is recognized or sent. */
    var micOff by mutableStateOf(false)
    /**
     * «Сказать» (10.12): "idle" (my own voice in the call), "starting" (the call switches to go through the app, about
     * 1.8 s: «⏳ Включаю»), "speaking" («🔴 Говорю»), "sending" (the last word and its speech going out: «⏳
     * Отправляю»), "ending" (the call back to usual).
     */
    var say by mutableStateOf("idle")
    /** The call that just ended, for «💾 Сохранить» and «📤 Отправить» on the live screen. */
    var lastCall by mutableStateOf<String?>(null)
    /** Its title: the other side's name or number, or «Звонок». */
    var lastTitle by mutableStateOf("Звонок")
    var minePartial by mutableStateOf<String?>(null)
    val mineLines = mutableStateListOf<MineUi>()
    /** The Russian recognizer for my own speech (Vosk small). */
    var ruPack by mutableStateOf(ModelUi("Не скачано", "Скачать", null, false))
    /**
     * The Russian voice I hear the other side in (0.23.3, Igor 06.12: «русский язык - нужно разделение на мужской и
     * женский. по умолчанию женский star02, мужской star05»): a woman's, also while the gender is not known, and a man's.
     */
    var ruVoice by mutableStateOf("")
    var ruVoiceMale by mutableStateOf("")
    /** The English voice the other side hears me in (0.25.0), and the phone's English voices. */
    var enVoice by mutableStateOf("")
    var enVoices by mutableStateOf(emptyList<String>())
    /** The other side's English recognizer (0.25.0): downloaded on a press, like [ruPack]. */
    var enPack by mutableStateOf(ModelUi("Не скачано", "Скачать", null, false))
    /** BlueTTS (0.23): its models here; my voice recorded; why not ready; recording now (seconds, level dB); busy; result. */
    var blueReady by mutableStateOf(false)
    var blueMine by mutableStateOf(false)
    var blueLine by mutableStateOf("")
    var blueRec by mutableStateOf<Float?>(null)
    var blueLevel by mutableStateOf(-90f)
    var blueBusy by mutableStateOf(false)
    var blueResult by mutableStateOf("")

    val ready: Boolean
        get() = micAllowed && callAccess == CallAccessUi.READY && overlayAllowed && asrReady && translatorReady
}

/** What the screens can ask for; the app's [com.markin.hebrewlive.Core] does it. Defaults do nothing (tests). */
interface AppActions {
    /**
     * The voices: start, he/ru (choose a voice, arg its name), sample_he/sample_ru (▶, arg the voice), record_me and
     * stop_me («Мой голос»), and the old probe's hear_he, hear_ru, call0, call1, mute_on, mute_off, level.
     */
    fun voice(action: String, arg: String = "") {}
    fun startMic() {}
    /** «Мой голос» from a ready file (0.23): the system file picker, then the voice is taken from the file. */
    fun pickVoiceFile() {}
    fun stopSession() {}
    /** «Пробный звонок» (0.26.0): the sources to choose from, read again. */
    fun refreshSim() {}
    /** Starts a sim call with the source `id` ([SimSourceUi.id]). */
    fun startSim(id: String) {}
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
    /** Download, stop or delete the language pack. */
    fun speechAction(delete: Boolean = false) {}
    /** The Russian recognizer for my own speech: download, stop, or delete. */
    fun ruPackAction(delete: Boolean = false) {}
    fun enPackAction(delete: Boolean = false) {}
    /** «Сказать» pressed (`down`: a tap or a hold) or let go (a release or a second tap). */
    fun say(down: Boolean) {}
    /** «💾 Сохранить» after a call: its recording is kept past «Хранить записи». */
    fun keepCall(id: String) {}
    /** «Микрофон» on or off in the call (0.24.5). */
    fun micToggle() {}
    /** The owner says what language card `id` of the live screen is: "he", "ru" or "en". */
    fun setLanguage(id: Int, lang: String) {}
    fun setPref(name: String, value: String) {}
    fun setKnob(name: String, value: String): Boolean = true
    fun knob(name: String): String = ""
    fun share() {}
    /** Saves the journal to Downloads, no share sheet. */
    fun saveLog() {}
    fun cleanup() {}
    /** «Очистить журнал»: the journals and debug WAVs go, a new journal begins (asked first on the screen). */
    fun clearLog() {}
    fun nameOf(s: History.Session): String? = null
    fun play(id: String, at: Double?) {}
    fun seek(id: String, delta: Double) {}
    fun redo(id: String) {}
    /** The other side of a call is "m", "f" or "" (not known): its translation is done again with it. */
    fun setCallGender(id: String, gender: String) {}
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
