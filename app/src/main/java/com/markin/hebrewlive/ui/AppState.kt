package com.markin.hebrewlive.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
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
    /** Result of the test call: null before one, else whether the other side was heard. */
    var testHeard by mutableStateOf<Boolean?>(null)
    var testArmed by mutableStateOf(false)

    // the session
    var session by mutableStateOf<SessionUi?>(null)
    val cards = mutableStateListOf<CardUi>()
    val menu = mutableStateListOf<MenuItemUi>()
    /** A short line after «Нажать» or another action: shown for a few seconds. */
    var note by mutableStateOf<String?>(null)
    var elapsed by mutableStateOf(0L)

    // the history
    val history = mutableStateListOf<History.Session>()
    /** Goes up when a call of the history changed inside (its lines): the screens read it to show the change. */
    var historyVersion by mutableIntStateOf(0)
    var playing by mutableStateOf<String?>(null)
    var playPosition by mutableStateOf(0.0)

    // settings mirrored from AppPrefs / LiveSettings
    var autostart by mutableStateOf(true)
    var overlayOn by mutableStateOf(true)
    var record by mutableStateOf(true)
    var keepDays by mutableIntStateOf(30)
    var showHebrew by mutableStateOf(true)
    /** The other side's translation read to me in Russian (T-737, 16.12); the female and the male voice by name. */
    var speakRu by mutableStateOf(false)
    var voiceF by mutableStateOf("")
    var voiceM by mutableStateOf("")
    var voiceRate by mutableStateOf("1.5")
    var voiceVolume by mutableStateOf("1.0")
    var voiceDuck by mutableStateOf("1.0")
    var voiceRoute by mutableStateOf("call")
    /** Trial: the other side through the app ("off", "0", "1", "2") and its loudness. */
    var relayOut by mutableStateOf("off")
    var relayGain by mutableStateOf("1.0")
    var textSize by mutableStateOf("large")
    /** «Пробный звонок» (0.26.0): the files to play as the other side, and what is being prepared. */
    var simSources by mutableStateOf(emptyList<SimSourceUi>())
    var simNote by mutableStateOf("")

    // debug
    var status by mutableStateOf("")
    var metrics by mutableStateOf("")
    /** «Память» in «Для отладки»: what runs now, and the memory of the app and of the phone. */
    var memLine by mutableStateOf("")
    /** The call whose WAV is being saved now. */
    var savingWav by mutableStateOf<String?>(null)
    var sharing by mutableStateOf(false)
    /** The last journal save: where it went, or why not. */
    var logLine by mutableStateOf("")
    var version by mutableStateOf("")
    /** My microphone is off in the call (0.24.5): the call's mute. */
    var micOff by mutableStateOf(false)
    /** The call that just ended, for «💾 Сохранить» and «📤 Отправить» on the live screen. */
    var lastCall by mutableStateOf<String?>(null)
    /** Its title: the other side's name or number, or «Звонок». */
    var lastTitle by mutableStateOf("Звонок")
    val ready: Boolean
        get() = micAllowed && callAccess == CallAccessUi.READY && overlayAllowed
}

/** What the screens can ask for; the app's [com.markin.hebrewlive.Core] does it. Defaults do nothing (tests). */
interface AppActions {
    fun startMic() {}
    /** A call translated without autostart: «Звонок» on «Перевод на Маке» while a call is on. */
    fun startCall() {}
    fun stopSession() {}
    /** The other side's gender for the Mac: "f", "m" or "" (auto). */
    fun setOtherGender(gender: String) {}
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
    /** «💾 Сохранить» after a call: its recording is kept past «Хранить записи». */
    fun keepCall(id: String) {}
    /** «Микрофон» on or off in the call (0.24.5). */
    fun micToggle() {}
    fun setPref(name: String, value: String) {}
    /** The phone's Russian voices without network (the settings' choice). */
    fun ruVoices(): List<String> = emptyList()
    /** ▶: a sample in the voice for "f" or "m". */
    fun hearVoice(gender: String) {}
    fun setKnob(name: String, value: String): Boolean = true
    fun knob(name: String): String = ""
    fun share() {}
    /** Saves the journal to Downloads, no share sheet. */
    fun saveLog() {}
    /** «Очистить журнал»: the journals and debug WAVs go, a new journal begins (asked first on the screen). */
    fun clearLog() {}
    fun nameOf(s: History.Session): String? = null
    fun play(id: String, at: Double?) {}
    fun seek(id: String, delta: Double) {}
    fun shareCall(id: String) {}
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
