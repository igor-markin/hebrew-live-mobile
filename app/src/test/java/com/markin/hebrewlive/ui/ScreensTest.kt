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
    private val SETTINGS_MODELS = "settings/models"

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
        override fun knob(name: String) = mapOf("deadline" to "3.0", "context" to "1", "pause" to "0.8", "weekdays" to "true",
            "model:live" to "milmmt-1b-q8", "model:second" to "milmmt-4b-q4km", "model:summary" to "gemma4-e4b-q4km",
            "shortlist:milmmt-1b-q8" to "ru", "shortlist:milmmt-4b-q4km" to "ru_en", "shortlist:milmmt-4b-q6k" to "off")[name] ?: "true"
    }

    private fun ready() = AppState().apply {
        micAllowed = true; callAccess = CallAccessUi.READY; overlayAllowed = true; asrReady = true; translatorReady = true
        callLogAllowed = true; notificationsAllowed = true
        model = ModelUi("MiLMMT-1B 8 бит загружена", null, null, true)
        history += call; history += mic
        vocabularyLine = "Маккаби, Шиба, Кармиэль и ещё 101"
        modelsLine = "Распознавание 70 МБ, перевод 1,1 ГБ"
        version = "0.12.0-pixel"
    }

    private fun inCall() = ready().apply {
        session = SessionUi("call", "Звонок", now - 72_000, "звонок, голос собеседника", recording = true, bothSides = true)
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
    @Test fun live() { shot("live", inCall(), "live"); rule.onNodeWithText("Запись идёт").assertExists() }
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
    @Test fun liveLanguages() { shot("live-languages", languages(), "live"); rule.onNodeWithText("СОБЕСЕДНИК · 0:13 · ПО-АНГЛИЙСКИ").assertExists() }
    @Test fun packButtonReachesTheActions() {
        val pressed = mutableListOf<Boolean>()
        val st = ready().apply { speechPack = ModelUi("Не скачаны", "Скачать", null, false) }
        val acts = object : AppActions {
            override fun speechAction(delete: Boolean) { pressed += delete; st.speechPack = ModelUi("Подключаюсь…", "Стоп", 0f, false) }
        }
        rule.setContent { Frame(false, 1f) { HebrewLiveApp(st, acts, SETTINGS_MODELS) } }
        rule.waitForIdle()
        rule.onNodeWithText("Скачать").performScrollTo().performClick()
        rule.waitForIdle()
        org.junit.Assert.assertEquals(listOf(false), pressed)
        rule.onNodeWithText("Подключаюсь…").assertExists()
    }
    @Test fun settingsLanguages() { shot("settings-languages", languages().apply { session = null }, SETTINGS_MODELS); rule.onNodeWithText("Модель английского и русского").performScrollTo().assertExists() }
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
        rule.onNodeWithText("На английский").performScrollTo().performClick()
        rule.waitForIdle()
        org.junit.Assert.assertEquals(listOf("transcribe ru", "translate en"), got)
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
    /** 0.19.1: the second translation (4B) is shown, its speed, and «Сравнить с 1B» puts the live line under it. */
    @Test fun callSecondTranslation() {
        val c = History.Session("20261130-190500", "call", now - 600_000, now - 600_000 + 60_000).apply {
            lines += History.Line(1, "other", 2.0, "מכבי דנט, שלום", "«Маккаби Дент», привет.", true, ru2 = "«Маккаби Дент», здравствуйте.")
            lines += History.Line(2, "other", 6.0, "התור נקבע ליום ראשון", "Очередь назначена на воскресенье.", true, ru2 = "Очередь назначена на воскресенье.")
            second = "milmmt-4b-q4km"; secondDone = true; secondSeconds = 14.0
            secondSpeed = com.markin.hebrewlive.Speed(model = "milmmt-4b-q4km", calls = 2, tokens = 20, genMs = 2000.0, passes = 12, firstMs = 400.0,
                kleidiai = true, shortlist = "ru", guess = true, draft = true)
        }
        val st = ready().apply { history.clear(); history += c }
        rule.setContent { Frame(false, 1f) { HebrewLiveApp(st, actions, "call:${c.id}") } }
        rule.waitForIdle()
        rule.onNodeWithText("«Маккаби Дент», здравствуйте.").assertExists()
        rule.onNodeWithText("1B: «Маккаби Дент», привет.").assertDoesNotExist()
        rule.onNodeWithText("Сравнить с 1B").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("1B: «Маккаби Дент», привет.").assertExists()
        rule.onNodeWithText("1B: Очередь назначена на воскресенье.").assertDoesNotExist()   // the same: nothing to compare
        save("call-second")
    }
    /** A call without it: «Второй перевод: <the chosen model>» reaches the actions. */
    @Test fun callSecondButton() {
        val got = mutableListOf<String>()
        val st = ready().apply { history.clear(); history += mic }
        val acts = object : AppActions {
            override fun secondPass(id: String) { got += "second $id" }
            override fun knob(name: String) = if (name == "model:second") "gemma4-e4b-q4km" else ""
        }
        rule.setContent { Frame(false, 1f) { HebrewLiveApp(st, acts, "call:${mic.id}") } }
        rule.waitForIdle()
        rule.onNodeWithText("Второй перевод: ${com.markin.hebrewlive.Catalog.byId("gemma4-e4b-q4km")!!.label}").performScrollTo().performClick()
        assertEquals(listOf("second ${mic.id}"), got)
    }
    @Test fun callDetailDark() = shot("call-dark", ready(), "call:${call.id}", dark = true)
    /** 0.19.1.1: the first page is a list of sections with icons; a tap opens the section. */
    @Test fun settings() {
        shot("settings", ready(), "settings")
        for (t in listOf("Звонки", "Перевод", "Записи", "Модели", "Скорость", "Журнал")) rule.onNodeWithText(t).assertExists()
        rule.onNodeWithText("Модели").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Какая модель что делает").assertExists()
        save("settings-models-page")
    }
    @Test fun settingsDark() = shot("settings-dark", ready(), "settings", dark = true)
    @Test fun settingsCalls() { shot("settings-calls", ready(), "settings/calls"); rule.onNodeWithText("Автозапуск на звонке").assertExists() }
    @Test fun settingsTranslation() { shot("settings-translation", ready(), "settings/translation"); rule.onNodeWithText("Второй перевод").assertExists() }
    @Test fun settingsRecords() = shot("settings-records", ready(), "settings/records")

    /** The journal: one tap to Downloads. */
    @Test fun settingsJournal() {
        shot("settings-journal", ready().apply { logLine = "" }, "settings/log")
        rule.onNodeWithText("Сохранить журнал").assertExists()
        rule.onNodeWithText("Отправить").assertExists()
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
        rule.onNodeWithText("Сохранить журнал").assertDoesNotExist()
    }
    @Test fun settingsXl() = shot("settings-xl", ready(), "settings", font = 2f)
    @Test fun settingsModelsXl() = shot("settings-models-xl", catalog(), SETTINGS_MODELS, font = 2f)

    /** 0.19.0: the catalog with one model downloaded, one downloading; KleidiAI waiting for a restart; a speed test. */
    private fun catalog() = ready().apply {
        downloaded += "milmmt-1b-q8"
        models["milmmt-1b-q8"] = ModelUi("Скачана, 1,1 ГБ", "Удалить", null, true)
        models["milmmt-4b-q4km"] = ModelUi("Скачано 1,2 ГБ из 2,5 ГБ (48 %)", "Стоп", .48f, false)
        models["milmmt-4b-q6k"] = ModelUi("Не скачана, 3,2 ГБ", "Скачать", null, false)
        models["gemma4-e4b-q4km"] = ModelUi("Не скачана, 5,0 ГБ", "Скачать", null, false)
        kleidiaiWanted = false
        kleidiaiLoaded = true
        benchLine = "MiLMMT-1B 8 бит (KleidiAI вкл, шортлист русский, угадывание вкл): 31,2 ток/с · 32 мс/токен · 1,48 ток/проход · первый токен 180 мс · 40 вызовов, 612 токенов, 26 с"
        benchWhich = "speed"
        benchHistory += "30.11 18:40 " + benchLine
    }

    /** The models we use; a spare one (Q6_K, Gemma E2B, Qwen) only once it is on the phone. */
    @Test fun settingsCatalog() {
        shot("settings-catalog", catalog(), SETTINGS_MODELS)
        rule.onNodeWithText("MiLMMT-4B Q4_K_M").performScrollTo()
        save("settings-catalog-2")
        rule.onNodeWithText("MiLMMT-4B Q6_K").assertDoesNotExist()
        rule.onNodeWithText("Qwen3.5-4B Q4_K_M").assertDoesNotExist()
    }
    /** «Память»: what is in memory now, and «Выгрузить все модели» is always there and reaches the actions (0.19.3). */
    @Test fun memoryBlock() {
        val st = catalog().apply { memLine = "Сейчас в памяти: распознавание и MiLMMT-1B 8 бит. Приложение 1,1 ГБ, свободно на телефоне 5,8 ГБ из 16,0 ГБ" }
        val got = mutableListOf<String>()
        val acts = object : AppActions by actions { override fun unloadAll() { got += "unload" } }
        rule.setContent { Frame(false, 1f) { HebrewLiveApp(st, acts, SETTINGS_MODELS) } }
        rule.onNodeWithText("Выгрузить все модели").performScrollTo().performClick()
        assertEquals(listOf("unload"), got)
        save("settings-memory")
    }
    @Test fun spareModelOnThePhoneShows() {
        shot("settings-spare", catalog().apply {
            downloaded += "milmmt-4b-q6k"; models["milmmt-4b-q6k"] = ModelUi("Скачана, 3,2 ГБ", "Удалить", null, true)
        }, SETTINGS_MODELS)
        rule.onNodeWithText("MiLMMT-4B Q6_K").performScrollTo().assertExists()
    }
    @Test fun settingsSpeed() {
        shot("settings-speed", catalog(), "settings/speed")
        rule.onNodeWithText("Скорость модели").assertExists()
        rule.onAllNodesWithText("MiLMMT-1B 8 бит")[0].assertExists()   // its shortlist
    }

    /** 0.19.3 (Igor 01.12): the tests are cards with their own result; the past ones are folded until opened. */
    @Test fun pastSpeedTestsFolded() {
        val st = catalog().apply { benchHistory += "29.11 10:00 MiLMMT-1B 8 бит: 28,0 ток/с" }
        rule.setContent { Frame(false, 1f) { HebrewLiveApp(st, actions, "settings/speed") } }
        rule.onNodeWithText("Прошлые замеры: 2").performScrollTo().assertExists()
        rule.onNodeWithText("29.11 10:00 MiLMMT-1B 8 бит: 28,0 ток/с").assertDoesNotExist()
        rule.onNodeWithText("Прошлые замеры: 2").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("29.11 10:00 MiLMMT-1B 8 бит: 28,0 ток/с").assertExists()
        save("settings-speed-open")
    }

    /** 0.19.1.1 (Igor 30.11): a menu stays open while the screen is redrawn each second, and its choice reaches the actions. */
    @Test fun dropdownStaysOpen() {
        val st = catalog()
        val got = mutableListOf<String>()
        val acts = object : AppActions by actions {
            override fun chooseModel(task: String, id: String) { got += "$task $id" }
        }
        rule.setContent { Frame(false, 1f) { HebrewLiveApp(st, acts, SETTINGS_MODELS) } }
        rule.onNodeWithText("Перевод во время звонка").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("✓ MiLMMT-1B 8 бит").assertExists()
        repeat(3) { st.tick++; rule.waitForIdle() }
        rule.onNodeWithText("✓ MiLMMT-1B 8 бит").assertExists().performClick()
        assertEquals(listOf("live milmmt-1b-q8"), got)
    }

    @Test fun speedTestReachesTheActions() {
        val st = catalog()
        val got = mutableListOf<String>()
        val acts = object : AppActions by actions {
            override fun benchSpeed(id: String) { got += "bench $id" }
            override fun restartApp() { got += "restart" }
        }
        rule.setContent { Frame(false, 1f) { HebrewLiveApp(st, acts, "settings/speed") } }
        rule.onNodeWithText("Перезапустить приложение").performScrollTo().performClick()
        rule.onAllNodesWithText("Замерить")[0].performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(listOf("restart", "bench milmmt-1b-q8"), got)
    }

    @Test fun liveSpeed() {
        shot("live-speed", inCall().apply { speedLine = "MiLMMT-1B 8 бит: 30,5 ток/с · 33 мс/токен · 1,52 ток/проход · первый токен 210 мс" }, "live")
        rule.onNodeWithText("MiLMMT-1B 8 бит: 30,5 ток/с · 33 мс/токен · 1,52 ток/проход · первый токен 210 мс").assertExists()
    }
    @Test fun setup() { shot("setup", firstRun(), "setup"); rule.onNodeWithText("Связать").assertExists() }
    @Test fun setupDark() = shot("setup-dark", firstRun(), "setup", dark = true)
    @Test fun debug() = shot("debug", ready().apply { metrics = "ввод выключен\nраспознавание 0.150 с на 1 с звука"; oldLine = "Других файлов моделей нет" }, "debug")

    @Test fun overlay() = overlayShot("overlay", false, 1f)
    @Test fun overlayDark() = overlayShot("overlay-dark", true, 1f)
    @Test fun overlayXl() = overlayShot("overlay-xl", false, 2f)
    @Test fun bubble() {
        rule.setContent { Frame(false, 1f) { Box(Modifier.fillMaxSize().background(Color(0xFF1B1C20))) { OverlayPanel(inCall(), true, {}, {}, {}, {}) } } }
        save("bubble")
    }

    private fun overlayShot(name: String, dark: Boolean, font: Float) {
        rule.setContent {
            Frame(dark, font) { Box(Modifier.fillMaxSize().background(Color(0xFF1B1C20))) { OverlayPanel(inCall(), false, {}, {}, {}, {}) } }
        }
        rule.waitForIdle()
        save(name)
    }
}
