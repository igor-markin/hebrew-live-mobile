package com.markin.hebrewlive.ui

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import com.markin.hebrewlive.History
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Draws every screen of 0.12 on the JVM, light, dark and at the phone's largest font: they compose without a
 * crash, and with -Pscreens.out=<dir> each is saved as a PNG (for the contrast check and to look at).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi", application = android.app.Application::class)
class ScreensTest {

    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val now = System.currentTimeMillis()

    private val call = History.Session("20261128-105200", "call", now - 3_600_000, now - 3_600_000 + 134_000).apply {
        lines += History.Line(1, "other", 16.0, "מכבי דנט, שלום המרפאות והמוקד סגורים כעת", "«Маккаби Дент», здравствуйте. Клиники и центр сейчас закрыты.", true)
        lines += History.Line(2, "other", 20.0, "מועדי פעילות המוקד הינם בימים א' עד ה'", "Центр работает с воскресенья по четверг с 8:00 до 20:00.", true)
        lines += History.Line(100_001, "me", 80.0, "שלום, אני רוצה לקבוע תור לרופא שיניים", "Здравствуйте, я хочу записаться к стоматологу.", true)
        presses += History.Press('5', "Получить ссылку на приложение", 58.0)
        recording = "file:///x.ogg"
        sides = "both"
        meDone = true
        peaksOther = ByteArray(536) { ((it * 37) % 90).toByte() }
        peaksMe = ByteArray(536) { if (it in 300..360) 70 else 5 }
    }
    private val mic = History.Session("20261127-114000", "mic", now - 86_400_000L * 2, now - 86_400_000L * 2 + 180_000).apply {
        lines += History.Line(1, "mic", 3.0, "קחו מספר וחכו, יקראו לכם", "Возьмите талон и подождите, вас вызовут.", true)
    }

    private val actions = object : AppActions {
        override fun nameOf(s: History.Session) = if (s.kind == "mic") "Микрофон" else "Маккаби Дент"
        override fun knob(name: String) = mapOf("deadline" to "3.0", "pause" to "0.8", "weekdays" to "true", "lang" to "he",
            "other" to "f")[name] ?: "true"
    }

    private fun ready() = AppState().apply {
        micAllowed = true; callAccess = CallAccessUi.READY; overlayAllowed = true
        callLogAllowed = true; notificationsAllowed = true
        history += call; history += mic
        memLine = "работает: —\nприложение 212 МБ, ОЗУ свободно 3.2 из 11.6 ГБ"
        version = "0.12.0-pixel"
    }

    private fun inCall() = ready().apply {
        session = SessionUi("call", "Маккаби Дент", now - 72_000, "звонок, голос собеседника", recording = true, bothSides = true)
        elapsed = 72
        cards += CardUi(1, "מכבי דנט שלום, המרפאות והמוקד סגורים כעת".split(' '), 7, "«Маккаби Дент», здравствуйте. Клиники и центр сейчас закрыты.", at = 16.0, final = true)
        cards += CardUi(2, "מועדי פעילות המוקד הינם בימים א' עד ה'".split(' '), 8, "Центр работает с воскресенья по четверг с 8:00 до 20:00.", at = 20.0, final = true)
        cards += CardUi(3, "לקבלת קישור להורדת אפליקציית מכבי דנט למכשיר".split(' '), 4, "Для получения ссылки на загрузку приложения…", open = true, at = 50.0)
        menu += MenuItemUi('1', "Клиники Рамат-Ган", "למרפאת רמת גן", false)
        menu += MenuItemUi('2', "Клиники Хайфа", "למרפאת חיפה", false)
        menu += MenuItemUi('3', "Самостоятельные действия без необходимости…", "כפעולות עצמאיות ללא צורך בהמתנות נציג", false)
        menu += MenuItemUi('4', "Часы работы", "לשעות הפעילות", false)
        menu += MenuItemUi('5', "Получить ссылку на приложение", "לקבלת קישור", true)
    }

    private fun firstRun() = AppState().apply {
        micAllowed = true; callAccess = CallAccessUi.NOT_PAIRED
    }

    private fun shot(name: String, state: AppState, start: String, dark: Boolean = false, font: Float = 1f) {
        rule.setContent {
            Frame(dark, font) { HebrewLiveApp(state, actions, start) }
        }
        rule.waitForIdle()
        save(name)
    }

    @Composable
    private fun Frame(dark: Boolean, font: Float, content: @Composable () -> Unit) {
        val d = LocalDensity.current
        CompositionLocalProvider(LocalForceDark provides dark, LocalDensity provides Density(d.density, font), content = content)
    }

    private fun save(name: String) {
        val dir = System.getProperty("screens.out") ?: return
        // captureToImage waits for a redraw that never comes under Robolectric here: the window is drawn by hand
        rule.waitForIdle()
        val v = rule.activity.window.decorView
        val bitmap = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(android.graphics.Canvas(bitmap))
        File(dir).mkdirs()
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun home() { shot("home", ready(), "home"); rule.onNodeWithText("Готов к звонку").assertExists() }
    @Test fun homeDark() = shot("home-dark", ready(), "home", dark = true)
    @Test fun homeNotReady() { shot("home-notready", firstRun(), "home"); rule.onNodeWithText("Не всё готово к звонку").assertExists() }
    /** 16.12: one row of signs and words (recording, Mac, other side, menu); the last phrase big; two buttons below. */
    @Test fun live() {
        shot("live", inCall(), "live")
        rule.onNodeWithText("Маккаби Дент · ", substring = true).assertExists()
        rule.onNodeWithText("МАККАБИ ДЕНТ · 0:16", substring = true).assertExists()
        rule.onNodeWithText("Запись").assertExists()
        rule.onNodeWithText("Мак выкл.").assertExists()
        rule.onNodeWithText("Авто").assertExists()
        rule.onNodeWithText("Меню 5").assertExists()
        rule.onNodeWithText("Без озвучки").assertExists()
        rule.onNodeWithText("запись и расшифровка").assertDoesNotExist()
        rule.onNodeWithText("Собеседник").assertDoesNotExist()
        rule.onNodeWithText("чистовик").assertDoesNotExist()
        rule.onNodeWithText("מועדי פעילות המוקד הינם בימים א' עד ה'").assertDoesNotExist()   // an earlier phrase: Hebrew on a tap
        rule.onNodeWithText("Центр работает с воскресенья по четверг с 8:00 до 20:00.").performClick()
        rule.onNodeWithText("מועדי פעילות המוקד הינם בימים א' עד ה'").assertExists()
        rule.onNodeWithText("Сказать").assertDoesNotExist()
        rule.onNodeWithText("Звонилка").assertExists()
        rule.onNodeWithText("Пауза перевода").assertDoesNotExist()
        rule.onNodeWithText("Говорю сам").assertDoesNotExist()
        rule.onNodeWithText("Собеседник говорит:").assertDoesNotExist()
        rule.onNodeWithText("черновик").assertExists()
        rule.onNodeWithText("перевожу").assertDoesNotExist()
    }
    /** 16.12: scrolling up by hand stops following the last phrase; «К последней фразе» brings it back and follows again. */
    @Test fun liveScrollByHand() {
        val state = inCall().apply {
            cards.clear(); menu.clear()
            for (i in 1..30) cards += CardUi(i, "שלום עולם $i".split(' '), 2, "Фраза номер $i.", at = i * 3.0, final = true)
        }
        shot("live-scroll", state, "live")
        rule.onNodeWithText("Фраза номер 30.").assertExists()
        rule.onNodeWithText("К последней фразе").assertDoesNotExist()
        rule.onNode(hasScrollAction()).performTouchInput { swipeDown() }
        rule.waitForIdle()
        rule.onNodeWithText("К последней фразе").assertExists()
        rule.onNodeWithText("Фраза номер 30.").assertDoesNotExist()
        state.cards += CardUi(31, "שלום עולם 31".split(' '), 2, "Фраза номер 31.", at = 93.0, final = true)
        rule.waitForIdle()
        rule.onNodeWithText("Фраза номер 31.").assertDoesNotExist()      // a new phrase does not pull the text down
        save("live-scroll-up")
        rule.onNodeWithText("К последней фразе").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Фраза номер 31.").assertExists()
        rule.onNodeWithText("К последней фразе").assertDoesNotExist()
        rule.onNode(hasScrollAction()).performTouchInput { swipeDown() }
        rule.onNode(hasScrollAction()).performTouchInput { swipeUp(); swipeUp(); swipeUp() }
        rule.waitForIdle()
        rule.onNodeWithText("К последней фразе").assertDoesNotExist()   // back at the end by hand: following again
    }
    /**
     * The other side's gender for the Mac, a sign and a word: a call starts on auto (16.12), the sign shows whom the Mac
     * hears, a tap goes to the actions.
     */
    @Test fun otherGender() {
        val got = mutableListOf<String>()
        val acts = object : AppActions by actions { override fun setOtherGender(gender: String) { got += gender } }
        com.markin.hebrewlive.MacLink.heardGender = ""
        rule.setContent { Frame(false, 1f) { HebrewLiveApp(inCall(), acts, "live") } }
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Собеседник: авто. Изменить").assertExists()
        com.markin.hebrewlive.MacLink.heardGender = "m"
        rule.waitForIdle()
        save("live-gender")
        rule.onNodeWithText("Авто: муж.").assertExists()
        rule.onNodeWithContentDescription("Собеседник: авто, слышу мужчину. Изменить").performClick()
        rule.waitForIdle()
        save("live-gender-menu")
        rule.onNodeWithContentDescription("Собеседник: определять по речи, выбрано").assertExists()
        rule.onNodeWithContentDescription("Собеседник: женщина").performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Собеседник: авто, слышу мужчину. Изменить").performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Собеседник: мужчина").performClick()
        assertEquals(listOf("f", "m"), got)
        com.markin.hebrewlive.MacLink.heardGender = ""
    }
    /** 16.12: «🔇 Без звука» in the call's row turns the Russian voice on. */
    @Test fun voiceChip() {
        val got = mutableListOf<String>()
        val acts = object : AppActions by actions { override fun setPref(name: String, value: String) { got += "$name=$value" } }
        rule.setContent { Frame(false, 1f) { HebrewLiveApp(inCall(), acts, "live") } }
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Озвучка перевода выключена. Включить").performClick()
        assertEquals(listOf("speak_ru=true"), got)
    }
    @Test fun macScreen() {
        shot("mac", ready(), "mac")
        rule.onNodeWithText("Мужчина").assertExists()
        rule.onNodeWithText("Авто").assertExists()
    }
    /** 🎙️ on by default, framed; a tap turns it off and the picture is 🔇. */
    @Test fun micToggles() {
        val got = mutableListOf<String>()
        val st = inCall()
        val acts = object : AppActions by actions { override fun micToggle() { got += "mic"; st.micOff = !st.micOff } }
        rule.setContent { Frame(false, 1f) { HebrewLiveApp(st, acts, "live") } }
        rule.waitForIdle()
        rule.onNodeWithText("🎙️").assertExists()
        rule.onNodeWithContentDescription("Микрофон включён").assertExists().performClick()
        rule.waitForIdle()
        assertEquals(listOf("mic"), got)
        rule.onNodeWithText("🔇").assertExists()
        rule.onNodeWithContentDescription("Микрофон выключен").assertExists()
        save("live-mic-off")
    }
    /** After the call: 💾 Сохранить, 📤 Отправить, ✅ Готово. */
    @Test fun afterCall() {
        val got = mutableListOf<String>()
        val st = inCall().apply { session = null; lastCall = call.id; lastTitle = "Маккаби Дент" }
        val acts = object : AppActions by actions {
            override fun keepCall(id: String) { got += "keep $id" }
            override fun shareCall(id: String) { got += "share $id" }
        }
        rule.setContent { Frame(false, 1f) { HebrewLiveApp(st, acts, "live") } }
        rule.waitForIdle()
        save("live-after")
        rule.onNodeWithText("Сохранить").performClick()
        rule.onNodeWithText("Отправить").performClick()
        rule.waitForIdle()
        assertEquals(listOf("keep ${call.id}", "share ${call.id}"), got)
        rule.onNodeWithText("Готово").assertExists()
        rule.onNodeWithText("Сказать").assertDoesNotExist()
    }
    @Test fun liveDark() = shot("live-dark", inCall(), "live", dark = true)
    @Test fun liveXl() = shot("live-xl", inCall(), "live", font = 2f)
    /** 0.13: a menu with Russian and English in it, and a card in Russian. */
    private fun languages() = ready().apply {
        session = SessionUi("call", "Маккаби", System.currentTimeMillis() - 95_000, input = "звонок, голос собеседника", recording = true)
        cards += CardUi(1, "וברוכים הבאים למוקד מכבי ללא הפסקה.".split(' '), 6, "Добро пожаловать в центр «Маккаби» без перерыва.", at = 0.7, final = true)
        cards += CardUi(2, "ללכד מאה בלורת אל-ערבייה".split(' '), 4, "Для обслуживания на русском языке, пожалуйста, нажмите три.", at = 6.2,
            final = true, lang = "ru", speech = listOf(SpeechUi("ru", "Для обслуживания на русском языке, пожалуйста, нажмите три.", null)))
        cards += CardUi(3, "פור סרוויס באנגלית פרספור".split(' '), 4, "Для обслуживания на английском нажмите 4.", at = 13.4,
            final = true, lang = "en", speech = listOf(SpeechUi("en", "For service in English, press four.", "Для обслуживания на английском нажмите 4.")))
        cards += CardUi(4, "המערכת ממתינה לבחירתכם, בשירות בשפה העברית, אנא הקישו אחת".split(' '), 9, "Система ждёт вашего выбора. Для обслуживания на иврите нажмите 1.",
            at = 24.1, final = true, speech = listOf(SpeechUi("ru", "Пожалуйста, нажмите три.", null)))
    }
    @Test fun liveLanguages() { shot("live-languages", languages(), "live"); rule.onNodeWithText("МАККАБИ · 0:13 · ПО-АНГЛИЙСКИ").assertExists() }
    /** 0.38.0: the phone has no models of its own: «Для отладки» has the memory, not the space and packs of models. */
    @Test fun debugHasMemoryNoModels() {
        shot("debug-memory", languages().apply { session = null }, "debug")
        rule.onNodeWithText("Память").performScrollTo().assertExists()
        for (t in listOf("Место", "Распознавание английского и русского", "Распознавание собеседника по-английски", "Черновой перевод"))
            rule.onNodeWithText(t).assertDoesNotExist()
    }
    @Test fun menu() { shot("menu", inCall(), "menu"); rule.onNodeWithText("звучит сейчас").assertExists() }
    @Test fun menuXl() = shot("menu-xl", inCall(), "menu", font = 2f)
    @Test fun history() = shot("history", ready(), "history")
    @Test fun historyDark() = shot("history-dark", ready(), "history", dark = true)
    @Test fun callDetail() {
        shot("call", ready(), "call:${call.id}")
        rule.onNodeWithText("Язык: иврит · определён сам").assertExists()
        rule.onNodeWithText("Расшифровка: есть · во время звонка").assertExists()
        rule.onNodeWithText("Перевод: есть · на русский").assertExists()
    }
    /** 0.19.3 (Igor 01.12: «скачивание wav записи»): «Ещё» has the recording and the recognizer's sound as WAV. */
    @Test fun callWavMenu() {
        val got = mutableListOf<String>()
        val st = ready().apply { history.clear(); history += call }
        val acts = object : AppActions {
            override fun wavKinds(id: String) = listOf("call", "asr")
            override fun saveWav(id: String, kind: String) { got += "$id $kind" }
        }
        rule.setContent { Frame(false, 1f) { HebrewLiveApp(st, acts, "call:${call.id}") } }
        rule.onNodeWithContentDescription("Ещё").performClick()
        rule.waitForIdle()
        save("call-menu-wav")
        rule.onNodeWithText("Сохранить звук распознавания (.wav)").assertExists()
        rule.onNodeWithText("Сохранить запись (.wav)").performClick()
        rule.waitForIdle()
        assertEquals(listOf("${call.id} call"), got)
    }
    /** After «Расшифровать» in Russian: the labels say so, the Russian is shown as said, with no translation. */
    @Test fun callTranscribedInRussian() {
        val ru = History.Session("20261128-134900", "call", now - 3_600_000, now - 3_600_000 + 75_000).apply {
            lines += History.Line(1, "other", 2.0, "", "", true, "ru", "Привет, это я, звоню насчёт субботы.")
            lines += History.Line(2, "other", 6.0, "", "", true, "ru", "Вот и всё.")
            recording = "file:///x.ogg"; lang = "ru"; transcript = "recording"; target = ""
            peaksOther = ByteArray(300) { ((it * 37) % 90).toByte() }
        }
        val st = ready().apply { history.clear(); history += ru }
        shot("call-russian", st, "call:${ru.id}")
        rule.onNodeWithText("Язык: русский · выбран тобой").assertExists()
        rule.onNodeWithText("Расшифровка: есть · по записи целиком").assertExists()
        rule.onNodeWithText("Перевод: нет").assertExists()
        rule.onNodeWithText("Привет, это я, звоню насчёт субботы.").assertExists()
    }
    @Test fun callDetailDark() = shot("call-dark", ready(), "call:${call.id}", dark = true)
    /** 0.19.1.1: the first page is a list of sections with icons; a tap opens the section. */
    @Test fun settings() {
        shot("settings", ready(), "settings")
        for (t in listOf("Звонки", "Перевод", "Записи", "Журнал")) rule.onNodeWithText(t).assertExists()
        for (t in listOf("Голоса", "Языки", "Скорость", "Модели перевода", "О моделях")) rule.onNodeWithText(t).assertDoesNotExist()
    }
    @Test fun settingsDark() = shot("settings-dark", ready(), "settings", dark = true)
    @Test fun settingsCalls() {
        shot("settings-calls", ready(), "settings/calls")
        rule.onNodeWithText("Автозапуск на звонке").assertExists()
        // 10.12 (Igor): the app is text only: nothing about my voice in a call; how the translation speaks to me stays
        for (t in listOf("Я говорю как", "Сказать себе")) rule.onNodeWithText(t).assertDoesNotExist()
        // 0.38.0: the Mac translates, the phone's gender of address went with the phone's translator
        rule.onNodeWithText("Ко мне обращаются как").assertDoesNotExist()
    }
    /** 10.12 (Igor: «невозможно остановить пробный звонок»): a sim call ends from its own screen. */
    @Test fun simEnds() {
        val got = mutableListOf<String>()
        val st = inCall().apply { session = session!!.copy(sim = true) }
        val acts = object : AppActions by actions {
            override fun stopSession() { got += "stop" }
            override fun toDialer() { got += "dialer" }
        }
        rule.setContent { Frame(false, 1f) { HebrewLiveApp(st, acts, "live") } }
        rule.waitForIdle()
        rule.onNodeWithText("Звонилка").assertDoesNotExist()
        rule.onNodeWithText("Закончить").performClick()
        rule.waitForIdle()
        assertEquals(listOf("stop"), got)
    }
    @Test fun settingsTranslation() { shot("settings-translation", ready(), "settings/translation"); rule.onNodeWithText("Показывать иврит").assertExists(); rule.onNodeWithText("Второй перевод").assertDoesNotExist() }
    @Test fun settingsRecords() = shot("settings-records", ready(), "settings/records")

    /** The journal: one tap to Downloads. */
    @Test fun settingsJournal() {
        shot("settings-journal", ready().apply { logLine = "" }, "settings/log")
        // three in one row (Igor 06.12)
        val y = listOf("Сохранить", "Отправить", "Очистить").map { rule.onNodeWithText(it).fetchSemanticsNode().boundsInRoot.top }
        assertEquals(1, y.distinct().size)
    }
    /** 0.19.3: «Очистить» asks first; the journal is no longer repeated in «Для отладки». */
    @Test fun clearJournalAsksFirst() {
        val got = mutableListOf<String>()
        val acts = object : AppActions by actions { override fun clearLog() { got += "clear" } }
        rule.setContent { Frame(false, 1f) { HebrewLiveApp(ready(), acts, "settings/log") } }
        rule.onNodeWithText("Очистить").performClick()
        rule.waitForIdle()
        assertEquals(emptyList<String>(), got)
        save("settings-journal-clear")
        rule.onNodeWithText("Очистить журнал?").assertExists()
        rule.onAllNodesWithText("Очистить")[1].performClick()
        rule.waitForIdle()
        assertEquals(listOf("clear"), got)
    }
    @Test fun debugHasNoJournal() {
        shot("debug-no-journal", ready(), "debug")
        rule.onNodeWithText("Сохранить").assertDoesNotExist()
    }
    @Test fun settingsXl() = shot("settings-xl", ready(), "settings", font = 2f)
    @Test fun setup() { shot("setup", firstRun(), "setup"); rule.onNodeWithText("Ты говоришь как").assertDoesNotExist(); rule.onNodeWithText("Связать").assertExists(); rule.onNodeWithText("Пробный звонок", substring = true).assertDoesNotExist() }
    /** 0.20.2 (Igor 06.12): the first run opens on setup alone; back and «Готово» go home instead of nowhere. */
    @Test fun firstSetupGoesBack() {
        val got = mutableListOf<String>()
        val acts = object : AppActions by actions { override fun setupDone() { got += "done" } }
        rule.setContent { Frame(false, 1f) { HebrewLiveApp(firstRun(), acts, "setup") } }
        rule.onNodeWithContentDescription("Назад").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Не всё готово к звонку").assertExists()
    }
    @Test fun setupDoneGoesHome() {
        val got = mutableListOf<String>()
        val acts = object : AppActions by actions { override fun setupDone() { got += "done" } }
        rule.setContent { Frame(false, 1f) { HebrewLiveApp(firstRun(), acts, "setup") } }
        rule.onNodeWithText("Готово").performClick()
        rule.waitForIdle()
        assertEquals(listOf("done"), got)
        rule.onNodeWithText("Не всё готово к звонку").assertExists()
    }
    @Test fun setupDark() = shot("setup-dark", firstRun(), "setup", dark = true)
    @Test fun debug() = shot("debug", ready().apply { metrics = "ввод выключен\nраспознавание 0.150 с на 1 с звука" }, "debug")

    @Test fun bubble() {
        rule.setContent { Frame(false, 1f) { Box(Modifier.fillMaxSize().background(Color(0xFF1B1C20))) { ReturnBubble(inCall(), {}, {}) } } }
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Hebrew Live: вернуться к переводу звонка").assertExists()
        save("bubble")
    }
}
