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
import androidx.compose.ui.test.performTouchInput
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
    private val SETTINGS_MODELS = "settings/languages"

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
            "other" to "f", "me" to "m")[name] ?: "true"
    }

    private fun ready() = AppState().apply {
        micAllowed = true; callAccess = CallAccessUi.READY; overlayAllowed = true; asrReady = true; translatorReady = true
        callLogAllowed = true; notificationsAllowed = true
        model = ModelUi("Переводчик загружен", null, null, true)
        history += call; history += mic
        modelsLine = "ASR he 72 МБ (в APK)\nBergamot: иврит, русский 111 МБ\nASR en/ru 671 МБ"
        memLine = "загружено: ASR he, Bergamot enru,heen\nработает: —\nприложение 412 МБ, ОЗУ свободно 3.2 из 11.6 ГБ"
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
        micAllowed = true; callAccess = CallAccessUi.NOT_PAIRED; asrReady = true
        model = ModelUi("Скачано 0,8 из 1,1 ГБ", "Стоп", .7f, false)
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
    /** 10.12: the other side by name, the recording in words, the menu in one row, the grid of buttons. */
    @Test fun live() {
        shot("live", inCall(), "live")
        rule.onNodeWithText("Маккаби Дент · ", substring = true).assertExists()
        rule.onNodeWithText("МАККАБИ ДЕНТ · 0:16", substring = true).assertExists()
        rule.onNodeWithText("запись и расшифровка").assertExists()
        rule.onNodeWithText("Меню: 5 пунктов").assertExists()
        rule.onNodeWithText("Сказать").assertExists()
        rule.onNodeWithText("Звонилка").assertExists()
        rule.onNodeWithText("Пауза перевода").assertDoesNotExist()
        rule.onNodeWithText("Говорю сам").assertDoesNotExist()
        rule.onNodeWithText("Собеседник говорит:").assertDoesNotExist()
        rule.onNodeWithText("черновик").assertExists()
        rule.onNodeWithText("перевожу").assertDoesNotExist()
    }
    /** My phrases in the feed, each with what became of it. */
    @Test fun liveMine() {
        shot("live-mine", inCall().apply {
            mineLines += MineUi(1, "Здравствуйте, я хотел записаться", "שלום, רציתי לקבוע תור", "сказано", at = 30.0)
            mineLines += MineUi(2, "На следующую неделю, если можно", "לשבוע הבא, אם אפשר", "говорю…", at = 40.0)
        }, "live")
        rule.onNodeWithText("Здравствуйте, я хотел записаться").assertExists()
        rule.onNodeWithText("✓ ушло на иврите").assertExists()
        rule.onNodeWithText("⏳ озвучиваю").assertExists()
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
    /** «Сказать»: a tap reaches the actions as a press and a release. */
    @Test fun sayReachesTheActions() {
        val got = mutableListOf<Boolean>()
        val st = inCall()
        val acts = object : AppActions by actions { override fun say(down: Boolean) { got += down } }
        rule.setContent { Frame(false, 1f) { HebrewLiveApp(st, acts, "live") } }
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Сказать: нажми или держи и говори").performTouchInput { down(center); up() }
        rule.waitForIdle()
        assertEquals(listOf(true, false), got)
    }
    /**
     * 10.12 12:12: a 65 ms tap, with «starting» set by the press but not yet drawn, was taken for a hold and ended at
     * once. A quick tap latches it on; the second tap ends it.
     */
    @Test fun quickTapLatchesBeforeRedraw() {
        val got = mutableListOf<Boolean>()
        val st = inCall()
        val acts = object : AppActions by actions {
            override fun say(down: Boolean) { got += down; st.say = if (down) "starting" else "sending" }
        }
        rule.setContent { Frame(false, 1f) { HebrewLiveApp(st, acts, "live") } }
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Сказать: нажми или держи и говори").performTouchInput { down(center); up() }
        rule.waitForIdle()
        assertEquals(listOf(true), got)
        st.say = "speaking"
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Говорю: нажми ещё раз или отпусти, когда договоришь").performTouchInput { down(center); up() }
        rule.waitForIdle()
        assertEquals(listOf(true, false), got)
    }
    /** On: orange «🔴 Говорю» and the yellow line; going out: green «⏳ Отправляю». Words and icons, not colours alone. */
    @Test fun saySpeaking() {
        shot("live-speaking", inCall().apply { say = "speaking"; minePartial = "Мне подходит воскресенье после обеда" }, "live")
        rule.onNodeWithText("Говорю").assertExists()
        rule.onNodeWithText("🔉 Собеседник тихо", substring = true).assertExists()
        rule.onNodeWithText("Мне подходит воскресенье после обеда…").assertExists()
    }
    @Test fun saySending() {
        shot("live-sending", inCall().apply { say = "sending"; mineLines += MineUi(3, "Мне подходит воскресенье", "יום ראשון מתאים לי", "говорю…", at = 60.0) }, "live")
        rule.onNodeWithText("Отправляю").assertExists()
        rule.onNodeWithText("громкость собеседника вернётся сама", substring = true).assertExists()
    }
    /** The other side's gender and language: one tap on the emoji. */
    @Test fun genderAndLanguage() {
        val got = mutableListOf<String>()
        val st = inCall()
        val acts = object : AppActions by actions {
            override fun setKnob(name: String, value: String): Boolean { got += "$name=$value"; st.tick++; return true }
        }
        rule.setContent { Frame(false, 1f) { HebrewLiveApp(st, acts, "live") } }
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Собеседник — мужчина").performClick()
        rule.onNodeWithContentDescription("Собеседник говорит по-английски").performClick()
        rule.waitForIdle()
        assertEquals(listOf("other=m", "lang=en"), got)
        rule.onNodeWithContentDescription("Собеседник говорит на иврите, выбрано").assertExists()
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
        speechPack = ModelUi("Загружены (670 МБ): русский показываю как есть, английский перевожу", "Удалить", null, true)
    }
    @Test fun liveLanguages() { shot("live-languages", languages(), "live"); rule.onNodeWithText("МАККАБИ · 0:13 · ПО-АНГЛИЙСКИ").assertExists() }
    @Test fun packButtonReachesTheActions() {
        val pressed = mutableListOf<Boolean>()
        val st = ready().apply {
            speechPack = ModelUi("Не скачаны", "Скачать", null, false)
            ruPack = ModelUi("Скачано", "Удалить", null, true)
            enPack = ModelUi("Скачано", "Удалить", null, true)
        }
        val acts = object : AppActions {
            override fun speechAction(delete: Boolean) { pressed += delete; st.speechPack = ModelUi("Подключаюсь…", "Стоп", 0f, false) }
        }
        rule.setContent { Frame(false, 1f) { HebrewLiveApp(st, acts, "debug") } }
        rule.waitForIdle()
        rule.onNodeWithText("Скачать").performScrollTo().performClick()
        rule.waitForIdle()
        org.junit.Assert.assertEquals(listOf(false), pressed)
        rule.onNodeWithText("Подключаюсь…").assertExists()
    }
    /** 0.25.0: the English recognizer for the other side has its own button. */
    @Test fun enPackButtonReachesTheActions() {
        val pressed = mutableListOf<Boolean>()
        val st = ready().apply {
            speechPack = ModelUi("Загружены", "Удалить", null, true)
            ruPack = ModelUi("Скачано", "Удалить", null, true)
            enPack = ModelUi("Не скачано", "Скачать", null, false)
        }
        val acts = object : AppActions {
            override fun enPackAction(delete: Boolean) { pressed += delete; st.enPack = ModelUi("Подключаюсь…", "Стоп", 0f, false) }
        }
        rule.setContent { Frame(false, 1f) { HebrewLiveApp(st, acts, "debug") } }
        rule.waitForIdle()
        rule.onNodeWithText("Скачать").performScrollTo().performClick()
        rule.waitForIdle()
        org.junit.Assert.assertEquals(listOf(false), pressed)
        rule.onNodeWithText("Подключаюсь…").assertExists()
    }
    /** 0.22: the Russian recognizer for my own speech has its own button. */
    @Test fun ruPackButtonReachesTheActions() {
        val pressed = mutableListOf<Boolean>()
        val st = ready().apply {
            speechPack = ModelUi("Загружены", "Удалить", null, true)
            ruPack = ModelUi("Не скачано", "Скачать", null, false)
            enPack = ModelUi("Скачано", "Удалить", null, true)
        }
        val acts = object : AppActions {
            override fun ruPackAction(delete: Boolean) { pressed += delete; st.ruPack = ModelUi("Подключаюсь…", "Стоп", 0f, false) }
        }
        rule.setContent { Frame(false, 1f) { HebrewLiveApp(st, acts, "debug") } }
        rule.waitForIdle()
        rule.onNodeWithText("Скачать").performScrollTo().performClick()
        rule.waitForIdle()
        org.junit.Assert.assertEquals(listOf(false), pressed)
        rule.onNodeWithText("Подключаюсь…").assertExists()
    }
    /** 0.20.2 (Igor 06.12): the languages page has only the sets; memory, space and English/Russian speech are in «Для отладки». */
    @Test fun settingsLanguages() {
        shot("settings-languages", languages().apply { session = null }, SETTINGS_MODELS)
        for (t in listOf("Распознавание английского и русского", "Память", "Место")) rule.onNodeWithText(t).assertDoesNotExist()
    }
    @Test fun debugHasMemoryAndSpace() {
        shot("debug-memory", languages().apply { session = null; oldBytes = 1L; oldLine = "Файлы старых моделей (MiLMMT, Gemma): 1, 0,6 ГБ" }, "debug")
        for (t in listOf("Память", "Место", "Удалить старые модели", "Распознавание английского и русского", "Голос в звонок (проба)", "Через приложение: трубка"))
            rule.onNodeWithText(t).performScrollTo().assertExists()
        for (t in listOf("Ждать слово", "Пауза в речи")) rule.onNodeWithText(t).assertDoesNotExist()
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
    /** A Russian call: «Расшифровать заново» → «Русский» reaches the actions; «Перевести» → «На английский» too. */
    @Test fun callLanguageButtons() {
        val got = mutableListOf<String>()
        val st = ready().apply { history.clear(); history += call }
        val acts = object : AppActions {
            override fun transcribeCall(id: String, lang: String) { got += "transcribe $lang" }
            override fun translateCall(id: String, to: String) { got += "translate $to" }
        }
        rule.setContent { Frame(false, 1f) { HebrewLiveApp(st, acts, "call:${call.id}") } }
        rule.waitForIdle()
        rule.onNodeWithText("Расшифровать").performScrollTo().performClick()
        rule.onNodeWithText("На каком языке говорили?").assertExists()
        rule.onNodeWithText("Русский").performScrollTo().performClick()
        rule.onNodeWithText("Перевести").performScrollTo().performClick()
        // 0.19.4: Russian only (Igor 01.12), as on the desktop
        rule.onNodeWithText("На английский").assertDoesNotExist()
        rule.onNodeWithText("На иврит").assertDoesNotExist()
        rule.onNodeWithText("На русский").performScrollTo().performClick()
        rule.waitForIdle()
        org.junit.Assert.assertEquals(listOf("transcribe ru", "translate ru"), got)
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
    /**
     * 0.14.0 on the Pixel: the transcript was done but the screen kept the old lines, since the same session set
     * again is no change to the list. The new lines must show.
     */
    @Test fun aNewTranscriptShowsAtOnce() {
        val st = ready().apply { history.clear(); history += call }
        val acts = object : AppActions {
            override fun transcribeCall(id: String, lang: String) {
                call.lines.clear()
                call.lines += History.Line(1, "other", 2.0, "", "", true, "ru", "Это новая русская строка.")
                call.lang = lang; call.transcript = "recording"; call.target = ""
                st.history[0] = call
                st.historyVersion++
            }
        }
        rule.setContent { Frame(false, 1f) { HebrewLiveApp(st, acts, "call:${call.id}") } }
        rule.waitForIdle()
        rule.onNodeWithText("Расшифровать").performScrollTo().performClick()
        rule.onNodeWithText("Русский").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Это новая русская строка.").assertExists()
        rule.onNodeWithText("Перевод: нет").assertExists()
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
        for (t in listOf("Звонки", "Перевод", "Голоса", "Записи", "Языки", "Журнал")) rule.onNodeWithText(t).assertExists()
        rule.onNodeWithText("Модели").assertDoesNotExist()
        rule.onNodeWithText("Скорость").assertDoesNotExist()
        rule.onNodeWithText("Языки").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Наборы языков переводчика").assertExists()
        save("settings-languages-page")
    }
    @Test fun settingsDark() = shot("settings-dark", ready(), "settings", dark = true)
    @Test fun settingsCalls() {
        shot("settings-calls", ready(), "settings/calls")
        rule.onNodeWithText("Автозапуск на звонке").assertExists()
        rule.onNodeWithText("Я говорю как").assertExists()
        rule.onNodeWithText("👩 Женщина").assertExists()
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
    /** 10.12 (Igor: «Добавь ползунок в настройки»): the speed of my voice, and its sample at once at the new speed. */
    @Test fun voiceSpeed() {
        val got = mutableListOf<String>()
        val st = ready().apply { heVoices = listOf("he-il-x-heb-local"); heVoice = "he-il-x-heb-local"; ruVoices = listOf("ru-ru-x-dfc-local") }
        val acts = object : AppActions by actions {
            override fun setPref(name: String, value: String) { got += "$name=$value"; if (name == "voice_speed") st.voiceSpeed = value.toFloat() }
            override fun voice(action: String, arg: String) { got += action }
        }
        rule.setContent { Frame(false, 1f) { HebrewLiveApp(st, acts, "settings/voices") } }
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Скорость твоего голоса: 1,0 — обычная").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("1,2 — быстрее").performClick()
        rule.waitForIdle()
        assertEquals(listOf("voice_speed=1.2", "sample_he"), got.filter { it != "start" })
        rule.onNodeWithContentDescription("Скорость твоего голоса: 1,2 — быстрее").assertExists()
    }
    /** 10.12 (Igor: «меняется что-то только если уйти куда-то и вернуться обратно»): the choice shows at once. */
    @Test fun speakerChoiceRedraws() {
        val st = ready()
        val knobs = mutableMapOf("me" to "m", "me_chosen" to "false")
        val acts = object : AppActions by actions {
            override fun knob(name: String) = knobs[name] ?: ""
            override fun setKnob(name: String, value: String): Boolean { knobs[name] = value; st.tick++; return true }
        }
        rule.setContent { Frame(false, 1f) { HebrewLiveApp(st, acts, "settings/calls") } }
        rule.waitForIdle()
        rule.onNodeWithText("👩 Женщина").performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Я говорю как женщина, выбрано").assertExists()
        rule.onNodeWithText("👨 Мужчина").performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Я говорю как мужчина, выбрано").assertExists()
    }
    @Test fun settingsTranslation() { shot("settings-translation", ready(), "settings/translation"); rule.onNodeWithText("Показывать иврит").assertExists(); rule.onNodeWithText("Второй перевод").assertDoesNotExist() }
    @Test fun settingsRecords() = shot("settings-records", ready(), "settings/records")

    /** 0.22.5 (Igor 06.12): both voices of a call are chosen in the settings; ▶ plays a voice without choosing it. */
    @Test fun settingsVoices() {
        val asked = mutableListOf<String>()
        val st = ready().apply {
            heVoices = listOf("he-il-x-heb-local", "he-il-x-hec-local"); heVoice = "he-il-x-heb-local"
            ruVoices = listOf("ru-ru-x-dfc-local", "ru-ru-x-rud-local"); ruVoice = "ru-ru-x-rud-local"; ruVoiceMale = "ru-ru-x-dfc-local"
        }
        val acts = object : AppActions {
            override fun voice(action: String, arg: String) { asked += if (arg.isEmpty()) action else "$action=$arg" }
        }
        rule.setContent { Frame(false, 1f) { HebrewLiveApp(st, acts, "settings/voices") } }
        rule.waitForIdle()
        save("settings-voices")
        rule.onNodeWithContentDescription("Голос 1 · heb, выбран").assertExists()
        // 0.23.3: a woman's and a man's Russian voice, each chosen in its own list
        rule.onNodeWithContentDescription("Женский: Голос 2 · rud, выбран").performScrollTo().assertExists()
        rule.onNodeWithContentDescription("Мужской: Голос 1 · dfc, выбран").performScrollTo().assertExists()
        rule.onNodeWithContentDescription("Послушать Голос 2 · hec").performScrollTo().performClick()
        rule.onNodeWithContentDescription("Голос 2 · hec").performScrollTo().performClick()
        rule.onNodeWithContentDescription("Мужской: Голос 2 · rud").performScrollTo().performClick()
        rule.onNodeWithContentDescription("Послушать Мужской: Голос 2 · rud").performScrollTo().performClick()
        rule.onNodeWithContentDescription("Женский: Голос 1 · dfc").performScrollTo().performClick()
        org.junit.Assert.assertEquals(listOf("start", "sample_he=he-il-x-hec-local", "he=he-il-x-hec-local",
            "ru_m=ru-ru-x-rud-local", "sample_ru=ru-ru-x-rud-local", "ru=ru-ru-x-dfc-local"), asked)
    }

    /**
     * «Мой голос» (0.23): the text to read, «Записать» and «Выбрать файл»; my voice and BlueTTS's first in the Hebrew
     * list, the phone's voices numbered among themselves.
     */
    @Test fun settingsMyVoice() {
        val asked = mutableListOf<String>()
        val st = ready().apply {
            blueReady = true; blueMine = true; blueResult = "Голос снят (файл): 14.2 с речи"
            heVoices = listOf("blue:me", "blue:adam", "he-il-x-heb-local"); heVoice = "blue:me"
            ruVoices = listOf("ru-ru-x-dfc-local"); ruVoice = "ru-ru-x-dfc-local"
        }
        val acts = object : AppActions {
            override fun voice(action: String, arg: String) { asked += if (arg.isEmpty()) action else "$action=$arg" }
            override fun pickVoiceFile() { asked += "pick" }
        }
        rule.setContent { Frame(false, 1f) { HebrewLiveApp(st, acts, "settings/voices") } }
        rule.waitForIdle()
        save("settings-my-voice")
        rule.onNodeWithText(com.markin.hebrewlive.blue.BlueVoice.SAMPLE_TEXT).assertExists()
        rule.onNodeWithText("Перезаписать").performClick()
        rule.onNodeWithText("Выбрать файл").performClick()
        rule.onNodeWithContentDescription("Мой голос, выбран").performScrollTo().assertExists()
        rule.onNodeWithContentDescription("Голос 1 · heb").performScrollTo().assertExists()
        rule.onNodeWithContentDescription("Послушать BlueTTS · adam").performScrollTo().performClick()
        assertEquals(listOf("start", "record_me", "pick", "sample_he=blue:adam"), asked)
    }

    /** While it records: the seconds, the level and «Остановить». */
    @Test fun myVoiceRecording() {
        val asked = mutableListOf<String>()
        val st = ready().apply { blueReady = true; blueRec = 6.3f; blueLevel = -52f; blueBusy = true }
        val acts = object : AppActions {
            override fun voice(action: String, arg: String) { asked += action }
        }
        rule.setContent { Frame(false, 1f) { HebrewLiveApp(st, acts, "settings/voices") } }
        rule.waitForIdle()
        rule.onNodeWithText("Запись: 6 из 15 с · громкость -52 дБ · тихо, говори громче").assertExists()
        rule.onNodeWithText("Остановить").performClick()
        assertEquals(listOf("start", "stop_me"), asked)
    }

    /** Without the models: what is missing, no buttons. */
    @Test fun myVoiceWithoutModels() {
        val st = ready().apply { blueLine = "Нужны модели BlueTTS (около 0,6 ГБ), их ставят с компьютера. Не хватает: onnx/vocoder.onnx" }
        shot("settings-my-voice-missing", st, "settings/voices")
        rule.onNodeWithText(st.blueLine).assertExists()
        assertEquals(0, rule.onAllNodesWithText("Выбрать файл").fetchSemanticsNodes().size)
    }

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
    @Test fun settingsModelsXl() = shot("settings-models-xl", packs(), SETTINGS_MODELS, font = 2f)

    /** 0.20.0: Hebrew downloaded, Russian not yet. */
    private fun packs() = ready().apply {
        downloaded += "he"
        models["he"] = ModelUi("Скачан, 22 МБ", "Удалить", null, true)
        models["ru"] = ModelUi("Не скачан, 69 МБ", "Скачать", null, false)
        speechPack = ModelUi("Загружены (670 МБ)", null, null, true)
    }

    /** 0.20.0 (Igor 06.12): a set is downloaded and deleted on the languages page; deleting asks first. */
    @Test fun languageSets() {
        val st = packs()
        val got = mutableListOf<String>()
        val acts = object : AppActions by actions {
            override fun modelAction(id: String) { got += "get $id" }
            override fun deleteModel(id: String) { got += "delete $id" }
        }
        rule.setContent { Frame(false, 1f) { HebrewLiveApp(st, acts, SETTINGS_MODELS) } }
        rule.onNodeWithText("Иврит").assertExists()
        rule.onNodeWithText("Скачать").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(listOf("get ru"), got)
        rule.onNodeWithText("Удалить").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(listOf("get ru"), got)
        rule.onNodeWithText("Удалить набор «Иврит»?").assertExists()
        save("settings-languages-delete")
        rule.onAllNodesWithText("Удалить")[1].performClick()
        rule.waitForIdle()
        assertEquals(listOf("get ru", "delete he"), got)
    }

    @Test fun liveSpeed() {
        // 0.24.1: the translator's speed is not on the call screen any more
        shot("live-speed", inCall().apply { speedLine = "12 мс на перевод (до 40 мс), переводов: 85" }, "live")
        rule.onNodeWithText("12 мс на перевод (до 40 мс), переводов: 85").assertDoesNotExist()
    }
    @Test fun setup() { shot("setup", firstRun(), "setup"); rule.onNodeWithText("Ты говоришь как").assertExists(); rule.onNodeWithText("Связать").assertExists(); rule.onNodeWithText("Пробный звонок", substring = true).assertDoesNotExist() }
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
    @Test fun debug() = shot("debug", ready().apply { metrics = "ввод выключен\nраспознавание 0.150 с на 1 с звука"; oldLine = "Других файлов моделей нет" }, "debug")

    @Test fun bubble() {
        rule.setContent { Frame(false, 1f) { Box(Modifier.fillMaxSize().background(Color(0xFF1B1C20))) { ReturnBubble(inCall(), {}, {}) } } }
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Hebrew Live: вернуться к переводу звонка").assertExists()
        save("bubble")
    }
}
