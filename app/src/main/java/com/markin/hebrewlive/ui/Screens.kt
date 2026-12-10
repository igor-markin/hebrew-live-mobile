package com.markin.hebrewlive.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.markin.hebrewlive.CallVoice
import com.markin.hebrewlive.blue.BlueVoice
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.remember
import com.markin.hebrewlive.LangPack
import com.markin.hebrewlive.LangPacks
import com.markin.hebrewlive.Core
import com.markin.hebrewlive.History
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Hebrew Live's screens as in the mockups of 28.11: Главная, live translation (with the menu of the answering
 * machine), История and one call, Настройки, the first run, and the old control panel as «Для отладки».
 */
@Composable
fun HebrewLiveApp(state: AppState, actions: AppActions, start: String = "home") {
    HebrewLiveTheme(state.textSize) {
        var stack by rememberSaveable { mutableStateOf(listOf(start)) }
        val top = stack.last()
        fun go(route: String) {
            stack = when (route) {
                "home", "history", "settings" -> listOf(route)
                else -> if (stack.last() == route) stack else stack + route
            }
        }
        // the first run opens on «setup» alone: back goes home, not out of the app (Igor 06.12)
        fun back() {
            stack = if (stack.size > 1) stack.dropLast(1) else listOf("home")
        }
        BackHandler(stack.size > 1 || top == "setup") { back() }
        LaunchedEffect(state.route) {
            state.route?.let { go(it); state.route = null }
        }
        // a session that begins while the app is open shows its live screen; one already going when the app opens does
        // not (0.24.1: the panel over the dialer opens home, Igor 06.12, and home has «Открыть перевод»)
        var seenStart by rememberSaveable { mutableStateOf(state.session?.startMs) }
        LaunchedEffect(state.session?.startMs) {
            val at = state.session?.startMs
            if (at != null && at != seenStart && top != "live" && top != "menu") go("live")
            seenStart = at
        }
        val p = LocalPalette.current
        Box(Modifier.fillMaxSize().background(p.bg)) {
            when {
                top == "home" -> HomeScreen(state, actions, ::go)
                top == "live" -> LiveScreen(state, actions, ::go, ::back)
                top == "menu" -> MenuScreen(state, actions, ::back)
                top == "history" -> HistoryScreen(state, actions, ::go)
                top.startsWith("call:") -> CallScreen(state, actions, top.removePrefix("call:"), ::back)
                top == "settings" -> SettingsScreen(state, actions, ::go)
                top.startsWith("settings/") -> SettingsPage(state, actions, top.removePrefix("settings/"), ::go, ::back)
                top == "setup" -> SetupScreen(state, actions, ::back)
                top == "debug" -> DebugScreen(state, actions, ::back)
                top == "sim" -> SimScreen(state, actions, ::back)
            }
        }
    }
}

// ---------------------------------------------------------------- Главная

@Composable
fun HomeScreen(state: AppState, actions: AppActions, go: (String) -> Unit) {
    val p = LocalPalette.current
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Header("Hebrew Live")
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Spacer(Modifier.height(4.dp))
            val s = state.session
            if (s != null) {
                BoxCard(color = p.primaryBox, shape = RoundedCornerShape(24.dp), padding = PaddingValues(18.dp), gap = 14.dp) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(Modifier.size(40.dp).clip(CircleShape).background(p.primary), contentAlignment = Alignment.Center) {
                            Ico(if (s.kind == "call") Icons.Ears else Icons.Mic, p.onPrimary, 22.dp)
                        }
                        Column(Modifier.weight(1f)) {
                            T(if (s.kind == "call") "Идёт перевод звонка" else "Идёт перевод с микрофона", 18.sp, p.onPrimaryBox, FontWeight.Medium, 24.sp)
                            T(duration(state.elapsed), 14.sp, p.onPrimaryBox, line = 20.sp)
                        }
                    }
                    Btn("Открыть перевод", Modifier.fillMaxWidth(), minHeight = 48.dp) { go("live") }
                }
            } else if (state.ready) {
                // One line (Igor 28.11: the old card took half the screen): ready or not, and the autostart switch.
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(p.primaryBox)
                    .clickable { actions.setPref("autostart", (!state.autostart).toString()) }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.size(28.dp).clip(CircleShape).background(if (state.autostart) p.primary else p.outline),
                        contentAlignment = Alignment.Center) {
                        Ico(if (state.autostart) Icons.Check else Icons.Minimize, p.onPrimary, 16.dp)
                    }
                    Column(Modifier.weight(1f)) {
                        T(if (state.autostart) "Готов к звонку" else "Автозапуск выключен", 16.sp, p.onPrimaryBox, FontWeight.Medium, 22.sp)
                        if (!state.record) T("Запись звонков выключена", 13.sp, p.onPrimaryBox, line = 18.sp)
                    }
                    OnOff(state.autostart, "Автозапуск на звонке: ${if (state.autostart) "включено" else "выключено"}") {
                        actions.setPref("autostart", it.toString())
                    }
                }
            } else {
                Notice("Не всё готово к звонку") {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (line in missing(state)) T("• $line", 14.sp, p.onWarn, line = 20.sp)
                    }
                    Pill("Проверить и настроить", filled = true, onWarn = true) { go("setup") }
                }
            }
            if (s != null || !state.ready) {
                Row(Modifier.fillMaxWidth().clickable { actions.setPref("autostart", (!state.autostart).toString()) }.padding(4.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    T("Автозапуск на звонке", 16.sp, line = 24.sp, modifier = Modifier.weight(1f))
                    OnOff(state.autostart, "Автозапуск: ${if (state.autostart) "включено" else "выключено"}") {
                        actions.setPref("autostart", it.toString())
                    }
                }
            }
            if (s == null) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Btn("Переводить с микрофона", Modifier.fillMaxWidth(), icon = Icons.Mic,
                        enabled = state.asrReady) { if (state.micAllowed) actions.startMic() else actions.requestMic() }
                    T("Для разговора рядом: врач, магазин, собрание", 13.sp, p.muted, line = 18.sp, align = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth())
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    T("Последние звонки", 16.sp, weight = FontWeight.Medium, modifier = Modifier.weight(1f))
                    if (state.history.isNotEmpty()) Box(Modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(8.dp))
                        .clickable { go("history") }.padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
                        T("Все", 14.sp, p.primary, FontWeight.Medium)
                    }
                }
                if (state.history.isEmpty()) T("Пока пусто. Здесь будут звонки с переводом.", 14.sp, p.muted, line = 20.sp)
                for (h in state.history.take(3)) HistoryRow(h, actions, short = true) { go("call:${h.id}") }
            }
            Spacer(Modifier.height(8.dp))
        }
        BottomNav("home", go)
    }
}

/** What stands between the app and a call, in words. */
fun missing(state: AppState): List<String> = buildList {
    if (!state.micAllowed) add("Нет доступа к микрофону")
    when (state.callAccess) {
        CallAccessUi.NOT_PAIRED -> add("Звук звонка: нужно один раз связать с отладкой по Wi-Fi")
        CallAccessUi.OFF -> add("Звук звонка выключен: нужна отладка по Wi-Fi")
        CallAccessUi.STARTING -> add("Звук звонка запускается")
        CallAccessUi.READY -> {}
    }
    if (!state.overlayAllowed) add("Нет разрешения «Поверх других приложений»")
    if (!state.asrReady) add("Распознавание загружается")
    if (!state.translatorReady) add(state.model.line)
}

fun duration(seconds: Long): String = "%02d:%02d".format(seconds / 60, seconds % 60)

fun minutes(seconds: Long): String = when {
    seconds < 60 -> "$seconds с"
    else -> "${(seconds + 30) / 60} мин"
}

// ---------------------------------------------------------------- История

@Composable
fun HistoryRow(h: History.Session, actions: AppActions, short: Boolean, onClick: () -> Unit) {
    val p = LocalPalette.current
    val name = if (h.sim) "Пробный звонок" else actions.nameOf(h) ?: if (h.kind == "call") "Звонок" else "Микрофон"
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick)
        .padding(horizontal = 4.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        if (h.kind == "mic") Avatar(null, Icons.Mic) else Avatar(name.firstOrNull { it.isLetter() }?.uppercase())
        Column(Modifier.weight(1f)) {
            if (short) {
                T(name, 16.sp, line = 22.sp, maxLines = 1)
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    T(name, 16.sp, line = 22.sp, maxLines = 1, modifier = Modifier.weight(1f))
                    T("${time(h.startMs)} · ${minutes(h.seconds)}", 12.sp, p.muted)
                }
            }
            T(h.summary.ifEmpty { "Без перевода" }, 14.sp, p.muted, line = 20.sp, maxLines = 1)
            if (!short && h.recording == null) T(if (h.kind == "mic") "Без записи, только текст" else "Запись удалена, текст остался",
                12.sp, p.muted, line = 16.sp)
        }
        if (short) T("${day(h.startMs, true)}\n${minutes(h.seconds)}", 12.sp, p.muted, align = TextAlign.Right)
    }
}

private val ru = Locale("ru")
fun time(ms: Long): String = SimpleDateFormat("HH:mm", ru).format(Date(ms))

/** «Сегодня», «Вчера», «Пятница, 27 ноября»; `short`: «Пт». */
fun day(ms: Long, short: Boolean = false): String {
    val c = Calendar.getInstance().apply { timeInMillis = ms }
    val today = Calendar.getInstance()
    val days = ((today.apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis -
        Calendar.getInstance().apply { timeInMillis = ms; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis) / 86_400_000L)
    return when {
        days <= 0L -> "Сегодня"
        days == 1L -> "Вчера"
        short && days < 7 -> SimpleDateFormat("EE", ru).format(c.time).replaceFirstChar { it.uppercase() }
        short -> SimpleDateFormat("d MMM", ru).format(c.time)
        else -> SimpleDateFormat("EEEE, d MMMM", ru).format(c.time).replaceFirstChar { it.uppercase() }
    }
}

@Composable
fun HistoryScreen(state: AppState, actions: AppActions, go: (String) -> Unit) {
    val p = LocalPalette.current
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf("all") }
    @Suppress("UNUSED_VARIABLE") val version = state.historyVersion   // a call's lines changed: its summary too
    val shown = state.history.filter { h ->
        (filter == "all" || h.kind == filter) && (query.isBlank() || h.lines.any { it.ru.contains(query, true) || it.he.contains(query) } ||
            (actions.nameOf(h) ?: "").contains(query, true))
    }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Header("История")
        Row(Modifier.padding(horizontal = 16.dp).fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(26.dp)).background(p.surfaceHigh)
            .padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Ico(Icons.Search, p.muted, 20.dp)
            Box(Modifier.weight(1f)) {
                if (query.isEmpty()) T("Поиск по словам из звонков", 16.sp, p.muted)
                BasicTextField(query, { query = it }, Modifier.fillMaxWidth().semantics { contentDescription = "Поиск по словам из звонков" },
                    singleLine = true, textStyle = TextStyle(color = p.text, fontSize = 16.sp), cursorBrush = SolidColor(p.primary))
            }
            if (query.isNotEmpty()) IconBtn(Icons.Close, "Очистить поиск") { query = "" }
        }
        FlowRow(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((key, label) in listOf("all" to "Все", "call" to "Звонки", "mic" to "Микрофон")) {
                val on = filter == key
                Row(Modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(8.dp))
                    .background(if (on) p.secondaryBox else androidx.compose.ui.graphics.Color.Transparent)
                    .then(if (on) Modifier else Modifier.border(1.dp, p.outline, RoundedCornerShape(8.dp)))
                    .clickable(role = Role.RadioButton) { filter = key }.padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (on) Ico(Icons.Check, p.onSecondaryBox, 16.dp)
                    T(label, 14.sp, if (on) p.onSecondaryBox else p.muted, FontWeight.Medium)
                }
            }
        }
        LazyColumn(Modifier.weight(1f).padding(horizontal = 16.dp)) {
            var lastDay = ""
            for (h in shown) {
                val d = day(h.startMs)
                if (d != lastDay) {
                    lastDay = d
                    item(key = "day-$d-${h.id}") { T(d, 14.sp, p.muted, FontWeight.Medium, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp)) }
                }
                item(key = h.id) { HistoryRow(h, actions, short = false) { go("call:${h.id}") } }
            }
            item {
                T(if (state.keepDays > 0) "Записи хранятся ${state.keepDays} дней, потом удаляются. Текст перевода остаётся."
                else "Записи хранятся, пока ты их не удалишь.", 13.sp, p.muted, line = 18.sp, align = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 20.dp))
            }
        }
        BottomNav("history", go)
    }
}

// ---------------------------------------------------------------- Настройки

/** The sections of the settings (0.19.1.1, Igor 30.11: «всё в кучу»): route, icon, name. */
private val SECTIONS = listOf(
    Triple("calls", Icons.Phone, "Звонки"),
    Triple("translation", Icons.Translate, "Перевод"),
    Triple("voices", Icons.Ears, "Голоса"),
    Triple("records", Icons.Mic, "Записи"),
    Triple("languages", Icons.Layers, "Языки"),
    Triple("about", Icons.Doc, "О моделях"),
    Triple("log", Icons.Doc, "Журнал"),
)

/** The first page: one row per section, with what is in it now. */
@Composable
fun SettingsScreen(state: AppState, actions: AppActions, go: (String) -> Unit) {
    val p = LocalPalette.current
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Header("Настройки")
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            for ((route, icon, title) in SECTIONS) SectionRow(icon, title, sectionHint(state, route)) { go("settings/$route") }
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = p.outlineSoft)
            SectionRow(Icons.Lock, "Проверить разрешения", "Микрофон, звук звонка, панель, уведомления") { go("setup") }
            SectionRow(Icons.Gear, "Для отладки", "Состояние, память, место, проверки перевода") { go("debug") }
            T("Версия ${state.version}", 12.sp, p.muted, modifier = Modifier.padding(16.dp))
        }
        BottomNav("settings", go)
    }
}

private fun sectionHint(state: AppState, route: String): String = when (route) {
    "calls" -> (if (state.autostart) "Автозапуск" else "Запуск вручную") + " · звук звонка: " + when (state.callAccess) {
        CallAccessUi.READY -> "работает"
        CallAccessUi.STARTING -> "запускается"
        CallAccessUi.NOT_PAIRED -> "не настроен"
        CallAccessUi.OFF -> "выключен"
    }
    "translation" -> "Иврит и размер текста"
    "voices" -> if (state.heVoice.isEmpty()) "Каким голосом тебя слышат на иврите и ты собеседника по-русски"
        else "Тебя слышат: " + voiceLabel(state.heVoice, state.heVoices) + " · ты слышишь: Ж " + voiceLabel(state.ruVoice, state.ruVoices) +
            " / М " + voiceLabel(state.ruVoiceMale, state.ruVoices)
    "records" -> if (state.record) "Записываются, " + (if (state.keepDays > 0) "хранятся ${state.keepDays} дней" else "хранятся всегда")
        else "Не записываются"
    "languages" -> LangPacks.ALL.filter { state.models[it.lang]?.ready == true }.map { it.label }
        .let { if (it.isEmpty()) "Наборы языков переводчика: скачать и удалить" else "Скачаны: " + it.joinToString(", ") }
    "about" -> "Название, версия, размер и лицензия каждой модели"
    else -> "Сохранить, отправить или очистить журнал"
}

/** One section of the settings, on its own page. */
@Composable
fun SettingsPage(state: AppState, actions: AppActions, route: String, go: (String) -> Unit, back: () -> Unit) {
    val p = LocalPalette.current
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Header(SECTIONS.firstOrNull { it.first == route }?.third ?: "Настройки", back = back)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            when (route) {
                "calls" -> CallsBlock(state, actions, go)
                "translation" -> TranslationBlock(state, actions)
                "voices" -> VoicesBlock(state, actions)
                "records" -> RecordsBlock(state, actions)
                "languages" -> LanguagesBlock(state, actions)
                "about" -> AboutBlock(state, actions)
                "log" -> LogBlock(state, actions)
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun CallsBlock(state: AppState, actions: AppActions, go: (String) -> Unit) {
    val p = LocalPalette.current
    SwitchRow("Автозапуск на звонке", "Перевод сам включается, когда начался звонок", state.autostart) { actions.setPref("autostart", it.toString()) }
    SpeakerChoice(state, actions)
    SwitchRow("Кружок поверх звонилки", if (state.overlayAllowed) "Из звонилки назад к переводу одним нажатием"
    else "Нужно разрешение «Поверх других приложений»", state.overlayOn && state.overlayAllowed) {
        if (it && !state.overlayAllowed) actions.requestOverlay()
        actions.setPref("overlay", it.toString())
    }
    SettingRow("Звук звонка", when (state.callAccess) {
        CallAccessUi.READY -> "Работает"
        CallAccessUi.STARTING -> "Запускается…"
        CallAccessUi.NOT_PAIRED -> "Не настроен: нужно один раз связать с отладкой по Wi-Fi"
        CallAccessUi.OFF -> "Выключен: нужно запустить"
    }, onClick = { go("setup") }) { Ico(Icons.Chevron, p.muted, 20.dp) }
    SettingRow("Пробный звонок", "Проверить перевод без настоящего звонка: собеседник — запись или фразы", onClick = { go("sim") }) {
        Ico(Icons.Chevron, p.muted, 20.dp)
    }
}

/** «Я говорю как 👨/👩» (10.12): the speaker's gender for my own Hebrew forms. */
@Composable
private fun SpeakerChoice(state: AppState, actions: AppActions) {
    val p = LocalPalette.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        T("Я говорю как", 16.sp, p.text)
        T("На иврите о себе: «אני יכול» (мужчина) или «אני יכולה» (женщина)", 13.sp, p.muted, line = 18.sp)
        SpeakerButtons(state, actions)
    }
}

@Composable
private fun SpeakerButtons(state: AppState, actions: AppActions) {
    val p = LocalPalette.current
    watch(state)   // 10.12: without it a tap changed nothing on screen until the page was opened again
    val chosen = actions.knob("me_chosen") == "true"
    val me = actions.knob("me")
    Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((key, label) in listOf("m" to "👨 Мужчина", "f" to "👩 Женщина")) {
            val on = chosen && me == key
            Row(Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp)).background(if (on) p.primaryBox else p.bg)
                .border(if (on) 2.dp else 1.dp, if (on) p.primary else p.outline, RoundedCornerShape(12.dp))
                .clickable(role = Role.RadioButton) { actions.setKnob("me", key); actions.setKnob("me_chosen", "true") }
                .semantics { contentDescription = "Я говорю как " + label.substringAfter(' ').lowercase() + if (on) ", выбрано" else "" }
                .padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (on) T("✓", 15.sp, p.onPrimaryBox, FontWeight.Bold)
                T(label, 16.sp, if (on) p.onPrimaryBox else p.text, FontWeight.Medium)
            }
        }
    }
}

/**
 * «Пробный звонок» (0.26.0, Igor 07.12: «функция имитации звонка, чтобы я мог тестировать без реальных звонков»): the
 * other side is a file, everything else works as in a call; what would go into the call plays to me.
 */
@Composable
fun SimScreen(state: AppState, actions: AppActions, back: () -> Unit) {
    val p = LocalPalette.current
    LaunchedEffect(Unit) { actions.refreshSim() }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Header("Пробный звонок", back = back)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            T("Собеседник — запись или фразы, всё остальное как в звонке: «Перевожу», «Рация», меню. То, что ушло бы " +
                "собеседнику, звучит у тебя. Лучше в наушниках: динамик слышит микрофон.", 13.sp, p.muted, line = 18.sp,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            if (state.simNote.isNotEmpty()) T(state.simNote, 14.sp, p.text, line = 20.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            if (state.session != null) T("Сейчас идёт перевод: пробный звонок начнётся после него", 14.sp, p.text, line = 20.sp,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            for (src in state.simSources) SettingRow(src.title, src.hint, onClick = if (state.session == null && state.asrReady) ({ actions.startSim(src.id) }) else null) {
                Ico(Icons.Play, p.muted, 20.dp)
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun TranslationBlock(state: AppState, actions: AppActions) {
    watch(state)
    SectionTitle("На экране")
    SwitchRow("Показывать иврит", "Мелкой строкой под переводом", state.showHebrew) { actions.setPref("show_hebrew", it.toString()) }
    ChoiceRow("Размер текста", "Перевода на экране звонка", state.textSize,
        listOf("normal" to "Обычный", "large" to "Крупный", "huge" to "Очень крупный")) { actions.setPref("text_size", it) }
}

/**
 * The voices in a call (0.22.5, Igor 06.12: «для собеседника я тоже хочу выбирать голос», «надо выбирать голос TTS
 * мною в настройках»): the Hebrew one the other side hears instead of me, the Russian one I hear the other side in.
 * Only the phone's own voices; which is a man's is heard, not written in their names. Each voice has its own ▶, so it is
 * heard before it is chosen (Igor 06.12 14:32: «прослушивание по кнопке play нужно, без переключения в списке»).
 */
@Composable
private fun VoicesBlock(state: AppState, actions: AppActions) {
    val p = LocalPalette.current
    LaunchedEffect(Unit) { actions.voice("start") }
    MyVoiceBlock(state, actions)
    if (state.heVoices.isEmpty() && state.ruVoices.isEmpty()) {
        T(state.voiceLine.ifEmpty { "Загружаю голоса телефона…" }, 14.sp, p.muted, line = 20.sp, modifier = Modifier.padding(16.dp))
        return
    }
    T("Все голоса работают без интернета. «Мой голос» и BlueTTS мужские; у голосов телефона пол по названию не виден. " +
        "Нажми ▶, чтобы послушать, и на строку, чтобы выбрать.", 13.sp, p.muted, line = 18.sp,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
    VoiceList("he", "Тебя слышат на иврите", "Этим голосом собеседник слышит твой перевод", state.heVoices, state.heVoice, actions)
    // 10.12 (Igor: «Добавь ползунок в настройки»): a pick plays the sample at once at the new speed
    ChoiceRow("Скорость твоего голоса", "Как быстро собеседник слышит твой перевод. После выбора сразу звучит пример",
        state.voiceSpeed, com.markin.hebrewlive.Core.VOICE_SPEEDS.map { it to speedLabel(it) }) {
        actions.setPref("voice_speed", it.toString())
        actions.voice("sample_he", "")
    }
    // 0.23.3 (Igor 06.12): a woman's and a man's Russian voice, by the other side's gender as set or heard
    VoiceList("ru", "Ты слышишь собеседницу по-русски", "Женский голос: перевод собеседницы, и пока пол не ясен",
        state.ruVoices, state.ruVoice, actions, prefix = "Женский: ")
    VoiceList("ru", "Ты слышишь собеседника по-русски", "Мужской голос: перевод собеседника-мужчины",
        state.ruVoices, state.ruVoiceMale, actions, prefix = "Мужской: ", choose = "ru_m")
    // 0.25.0: an English call (the choice on the call screen)
    VoiceList("en", "Тебя слышат по-английски", "Этим голосом собеседник слышит тебя, когда в звонке выбран English",
        state.enVoices, state.enVoice, actions)
}

/**
 * «Мой голос» (0.23, Igor 06.12: «я записываю чистый звук в настройках … 15 секунд, заготовленный текст», «нужна
 * возможность выбрать файл с предзаписанным голосом»): the text to read, «Записать» with the seconds and the level while
 * it records, «Выбрать файл», and what came of it. The new voice is chosen for the call by itself.
 */
@Composable
private fun MyVoiceBlock(state: AppState, actions: AppActions) {
    val p = LocalPalette.current
    SectionTitle("Мой голос")
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!state.blueReady) {
            T(state.blueLine.ifEmpty { "Проверяю модели BlueTTS…" }, 13.sp, p.muted, line = 18.sp)
            return@Column
        }
        T("Собеседник услышит перевод твоим голосом. Запиши себя: в тишине, телефон в руке, читай спокойно " +
            "${BlueVoice.RECORD_S} секунд. Или выбери готовую запись своего голоса (WAV, MP3, M4A, голосовое).",
            13.sp, p.muted, line = 18.sp)
        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(p.secondaryBox).padding(12.dp)) {
            T(BlueVoice.SAMPLE_TEXT, 16.sp, p.onSecondaryBox, line = 22.sp)
        }
        val rec = state.blueRec
        if (rec != null) {
            T("Запись: ${rec.toInt()} из ${BlueVoice.RECORD_S} с · громкость ${state.blueLevel.toInt()} дБ" +
                if (state.blueLevel < -45) " · тихо, говори громче" else "", 14.sp, p.text, line = 20.sp)
            LinearProgressIndicator({ (rec / BlueVoice.RECORD_S).coerceIn(0f, 1f) }, Modifier.fillMaxWidth(), color = p.primary,
                trackColor = p.secondaryBox)
            Btn("Остановить", Modifier.fillMaxWidth(), icon = Icons.Close, minHeight = 48.dp) { actions.voice("stop_me") }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Btn(if (state.blueMine) "Перезаписать" else "Записать", Modifier.weight(1f), icon = Icons.Mic, minHeight = 48.dp,
                    size = 15.sp, sidePadding = 6.dp, enabled = !state.blueBusy) { actions.voice("record_me") }
                Btn("Выбрать файл", Modifier.weight(1f), icon = Icons.Doc, minHeight = 48.dp, size = 15.sp, sidePadding = 6.dp,
                    container = p.secondaryBox, content = p.onSecondaryBox, enabled = !state.blueBusy) { actions.pickVoiceFile() }
            }
        }
        if (state.blueResult.isNotEmpty()) T(state.blueResult, 14.sp, p.text, line = 20.sp)
    }
}

/** «1,0 — как в записи», «1,2 — быстрее». */
internal fun speedLabel(v: Float): String = "%.1f".format(java.util.Locale("ru"), v) + when {
    v < 1f -> " — медленнее"
    v == 1f -> " — обычная"
    else -> " — быстрее"
}

/** BlueTTS's «Мой голос» / «BlueTTS · adam», or the phone's «Голос N · code» numbered among the phone's own. */
private fun voiceLabel(name: String, list: List<String>): String =
    if (name.startsWith("blue:")) BlueVoice.label(name) else CallVoice.label(name, list.filterNot { it.startsWith("blue:") })

/** One voice per row: a tap on the row chooses it (✓ and «выбран»), ▶ plays a sample in it without choosing. */
@Composable
private fun VoiceList(lang: String, title: String, hint: String, list: List<String>, value: String, actions: AppActions,
                      prefix: String = "", choose: String = lang) {
    if (list.isEmpty()) return
    val p = LocalPalette.current
    SectionTitle(title)
    T(hint, 13.sp, p.muted, line = 18.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp))
    for (name in list) {
        val label = voiceLabel(name, list)
        val chosen = name == value
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(role = Role.RadioButton) { actions.voice(choose, name) }
            .semantics { contentDescription = prefix + label + if (chosen) ", выбран" else "" }
            .padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) { if (chosen) Ico(Icons.Check, p.primary, 22.dp) }
            T(label + if (chosen) " · выбран" else "", 16.sp, p.text, if (chosen) FontWeight.Medium else FontWeight.Normal,
                modifier = Modifier.weight(1f))
            Box(Modifier.size(48.dp).clip(CircleShape).background(p.secondaryBox)
                .clickable(role = Role.Button) { actions.voice("sample_$lang", name) }
                .semantics { contentDescription = "Послушать $prefix$label" }, contentAlignment = Alignment.Center) {
                Ico(Icons.Play, p.onSecondaryBox, 22.dp)
            }
        }
    }
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun RecordsBlock(state: AppState, actions: AppActions) {
    SwitchRow("Записывать звонки", "Обе стороны, файл Opus, около 1 МБ в 10 минут", state.record) { actions.setPref("record", it.toString()) }
    ChoiceRow("Хранить записи", "Текст перевода остаётся навсегда", state.keepDays,
        listOf(7 to "7 дней", 30 to "30 дней", 90 to "90 дней", 0 to "Всегда")) { actions.setPref("keep_days", it.toString()) }
}

/**
 * Reads the tick inside the caller, so the caller is drawn again each second and after each switch and the values it
 * reads through actions.knob() are fresh. Before 0.19.1.1 the rows were wrapped in key(tick), which built them anew each
 * second and closed an open menu within a second (Igor 30.11).
 */
@Suppress("NOTHING_TO_INLINE")
@Composable
private inline fun watch(state: AppState) { state.tick }

/**
 * The language sets of the translator (0.20.0, Igor 06.12): Bergamot translates through English, so each language is
 * one set (to and from English), downloaded and deleted here. Memory, space and the English/Russian speech are in
 * «Для отладки» since 0.20.2 (Igor 06.12).
 */
@Composable
private fun LanguagesBlock(state: AppState, actions: AppActions) {
    val p = LocalPalette.current
    var deleting by remember { mutableStateOf<LangPack?>(null) }
    watch(state)
    SectionTitle("Наборы языков переводчика")
    T("Переводчик Firefox (Bergamot) переводит через английский: с иврита на русский нужны оба набора. " +
        "Наборы скачиваются с сервера Mozilla", 13.sp, p.muted, line = 18.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
    for (lp in LangPacks.ALL) {
        val ui = state.models[lp.lang] ?: ModelUi("", null, null, false)
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            T(lp.label, 16.sp, p.text, FontWeight.Medium)
            T(ui.line, 13.sp, p.muted, line = 18.sp)
            ui.progress?.let { LinearProgressIndicator({ it }, Modifier.fillMaxWidth(), color = p.primary, trackColor = p.secondaryBox) }
            ui.action?.let { label ->
                if (label == "Удалить") Btn(label, icon = Icons.Trash, minHeight = 44.dp, container = p.secondaryBox, content = p.onSecondaryBox) { deleting = lp }
                else Btn(label, minHeight = 44.dp) { actions.modelAction(lp.lang) }
            }
        }
    }
    HeModelBlock(state, actions)
    deleting?.let { lp ->
        AlertDialog(onDismissRequest = { deleting = null },
            title = { Text("Удалить набор «${lp.label}»?") },
            text = { Text("Файлы удалятся с телефона (${Core.mb(lp.size)}). Без набора перевод с этим языком не работает. Скачать его можно снова.") },
            confirmButton = { TextButton({ deleting = null; actions.deleteModel(lp.lang) }) { Text("Удалить") } },
            dismissButton = { TextButton({ deleting = null }) { Text("Оставить") } })
    }
}

/** «О моделях» (0.25.4): one card per model, as [com.markin.hebrewlive.Core.refreshAbout] reads them. */
@Composable
private fun AboutBlock(state: AppState, actions: AppActions) {
    val p = LocalPalette.current
    watch(state)
    // the phone's voices load here too, so the chosen Google voices show (0.26.4)
    LaunchedEffect(Unit) { actions.voice("start") }
    for (m in state.about) Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        T(m.purpose, 16.sp, p.text, FontWeight.Medium)
        T(m.name, 14.sp, p.text, line = 20.sp)
        T("Версия: ${m.version}", 13.sp, p.muted, line = 18.sp)
        T("Размер: " + (m.size?.let { com.markin.hebrewlive.Core.mb(it) } ?: "не знаю"), 13.sp, p.muted, line = 18.sp)
        T("Источник: ${m.source}", 13.sp, p.muted, line = 18.sp)
        T("Лицензия: ${m.license}", 13.sp, p.muted, line = 18.sp)
        T("Состояние: ${m.status}", 13.sp, p.muted, line = 18.sp)
    }
}

/**
 * Igor 08.12: Hebrew to English by Mozilla's tiny model or by OPUS-MT big, switched here; the choice holds from the
 * next translation call, also during a call, and goes to the journal (`he_model`). The big set downloads in the list
 * above; until it is here only the fast model is offered.
 */
@Composable
private fun HeModelBlock(state: AppState, actions: AppActions) {
    val p = LocalPalette.current
    watch(state)
    SectionTitle("Модель для иврита")
    val big = LangPacks.HE_BIG
    if (big == null || state.models[big.lang]?.ready != true) {
        T(if (big == null) "Сейчас переводит быстрая модель Mozilla. Точная (OPUS-MT big) готовится и появится здесь."
            else "Сейчас переводит быстрая модель Mozilla. Чтобы выбрать точную, скачай набор «${big.label}» выше.",
            13.sp, p.muted, line = 18.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        return
    }
    // Igor 08.12: the translator on several cores; which is best in a call shows the journal (mt_threads)
    ChoiceRow("Ядер для перевода", "Больше ядер: перевод быстрее, но может мешать распознаванию. Меняется со следующей фразы.",
        actions.knob("mt_threads"), listOf("1" to "1", "2" to "2", "4" to "4")) { actions.setKnob("mt_threads", it) }
}

/** «Сохранить журнал»: straight to Downloads/Hebrew Live; «Отправить» adds the share sheet. */
@Composable
private fun LogBlock(state: AppState, actions: AppActions) {
    val p = LocalPalette.current
    var clearing by remember { mutableStateOf(false) }
    if (clearing) AlertDialog(onDismissRequest = { clearing = false },
        title = { Text("Очистить журнал?") },
        text = { Text("Удалятся журналы прошлых запусков и звук сессий для отладки (WAV). Записи звонков, их текст и прошлые замеры останутся.") },
        confirmButton = { TextButton({ clearing = false; actions.clearLog() }) { Text("Очистить") } },
        dismissButton = { TextButton({ clearing = false }) { Text("Оставить") } })
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // three in one row (Igor 06.12)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val b = Modifier.weight(1f)
            Btn(if (state.sharing) "Собираю…" else "Сохранить", b, minHeight = 48.dp, size = 15.sp, sidePadding = 6.dp,
                enabled = !state.sharing) { actions.saveLog() }
            Btn("Отправить", b, minHeight = 48.dp, size = 15.sp, sidePadding = 6.dp, enabled = !state.sharing,
                container = p.secondaryBox, content = p.onSecondaryBox) { actions.share() }
            Btn("Очистить", b, minHeight = 48.dp, size = 15.sp, sidePadding = 6.dp, enabled = !state.sharing,
                container = p.secondaryBox, content = p.onSecondaryBox) { clearing = true }
        }
        T(state.logLine.ifEmpty { "«Сохранить» кладёт файл в «Загрузки/Hebrew Live». Ещё быстрее: «Сохранить журнал» в уведомлении Hebrew Live." },
            13.sp, p.muted, line = 18.sp)
    }
    watch(state)
    val wav = actions.knob("debug_wav") == "true"
    SwitchRow("Звук сессий в журнале", "WAV каждой сессии, хранится неделю", wav) { actions.setKnob("debug_wav", it.toString()) }
}

// ---------------------------------------------------------------- Первый запуск

/** «Звук звонка»: the app's own shell process, paired once with Wireless debugging. */
@Composable
fun CallAccessStep(state: AppState, actions: AppActions) {
    val error = state.callAccessError.takeIf { it.isNotBlank() }?.let { "\nПоследняя ошибка: $it" }.orEmpty()
    when (state.callAccess) {
        CallAccessUi.READY -> Step(StepState.DONE, "Звук звонка", "Работает")
        CallAccessUi.STARTING -> Step(StepState.LOADING, "Звук звонка", "Запускаю…")
        CallAccessUi.NOT_PAIRED -> Step(StepState.WARN, "Звук звонка", "Нужно один раз связать") {
            Notice("Android не даёт приложениям слышать звонок. Hebrew Live получит доступ через отладку по Wi-Fi, " +
                "без компьютера и без других приложений:\n" +
                "1. Нажми «Связать»: откроется «Отладка по Wi-Fi». Включи её.\n" +
                "2. Нажми «Подключить устройство с кодом».\n" +
                "3. Опусти шторку и введи шесть цифр в уведомление Hebrew Live.$error") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill("Связать", true, onWarn = true) { actions.pairCallAccess() }
                }
            }
        }
        CallAccessUi.OFF -> Step(StepState.WARN, "Звук звонка", "Нужно запустить") {
            Notice((if (state.canSwitchWireless) "После перезагрузки Hebrew Live запускает звук звонка сам, когда телефон в Wi-Fi. " +
                "Сейчас не получилось: проверь, что Wi-Fi включён, и нажми «Запустить»."
            else "Включи «Отладку по Wi-Fi» и нажми «Запустить». Потом отладку можно выключить: звук звонка работает до перезагрузки телефона.") + error) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill("Запустить", true, onWarn = true) { actions.startCallAccess() }
                    Pill("Отладка по Wi-Fi", false, onWarn = true) { actions.openWirelessDebugging() }
                    Pill("Связать заново", false, onWarn = true) { actions.pairCallAccess() }
                }
            }
        }
    }
}

@Composable
fun SetupScreen(state: AppState, actions: AppActions, back: () -> Unit) {
    val p = LocalPalette.current
    val left = listOf(state.micAllowed, state.callAccess == CallAccessUi.READY, state.overlayAllowed, state.translatorReady).count { !it }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.padding(start = 4.dp)) { IconBtn(Icons.Back, "Назад", p.text, back) }
        Column(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            T("Настроим перевод звонков", 24.sp, line = 32.sp)
            T(if (left == 0) "Всё готово. Звук никуда не уходит: всё работает на телефоне."
            else "Всё работает на телефоне, звук никуда не уходит. ${steps(left)}.", 15.sp, p.muted, line = 22.sp)
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp)) {
            // 10.12 (Igor gives the app to Olya): my own Hebrew forms («אני יכול» / «אני יכולה») follow who speaks
            watch(state)
            val chosen = actions.knob("me_chosen") == "true"
            val woman = actions.knob("me") == "f"
            Step(if (chosen) StepState.DONE else StepState.TODO, "Ты говоришь как",
                if (chosen) (if (woman) "👩 Женщина" else "👨 Мужчина") + ": так перевод на иврит говорит о тебе"
                else "Перевод на иврит говорит о тебе в мужском или женском роде") {
                SpeakerButtons(state, actions)
            }
            Step(if (state.micAllowed) StepState.DONE else StepState.TODO, "Микрофон", if (state.micAllowed) "Разрешено" else "Нужно для перевода разговора рядом") {
                if (!state.micAllowed) LinkBtn("Разрешить") { actions.requestMic() }
            }
            CallAccessStep(state, actions)
            Step(if (state.callLogAllowed) StepState.DONE else StepState.TODO, "Журнал звонков",
                if (state.callLogAllowed) "Разрешено: в истории видно, кто звонил" else "Чтобы в истории было имя, а не «Звонок». Номера приложение не сохраняет") {
                if (!state.callLogAllowed) LinkBtn("Разрешить") { actions.requestCallLog() }
            }
            Step(if (state.overlayAllowed) StepState.DONE else StepState.TODO, "Поверх других приложений", "Чтобы перевод открывался сам при звонке и был кружок над звонилкой") {
                if (!state.overlayAllowed) LinkBtn("Разрешить") { actions.requestOverlay() }
            }
            Step(if (state.notificationsAllowed) StepState.DONE else StepState.TODO, "Уведомления",
                if (state.notificationsAllowed) "Разрешено" else "Чтобы было видно, что перевод ждёт звонка") {
                if (!state.notificationsAllowed) LinkBtn("Разрешить") { actions.requestNotifications() }
            }
            val m = state.model
            Step(if (m.ready) StepState.DONE else StepState.LOADING, "Распознавание и переводчик", if (m.ready && state.asrReady) "Загружены" else m.line) {
                m.progress?.let { LinearProgressIndicator({ it }, Modifier.fillMaxWidth().padding(top = 8.dp).height(4.dp), color = p.primary, trackColor = p.secondaryBox) }
                m.action?.let { LinkBtn(it) { actions.modelAction() } }
            }
        }
        // 0.20.2 (Igor 06.12): no test call; «Готово» leaves, as back does
        Column(Modifier.navigationBarsPadding().padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 12.dp)) {
            Btn("Готово", Modifier.fillMaxWidth()) { actions.setupDone(); back() }
        }
    }
}

private fun steps(n: Int) = when (n) {
    1 -> "Остался один шаг"
    2, 3, 4 -> "Осталось $n шага"
    else -> "Осталось $n шагов"
}

enum class StepState { DONE, WARN, TODO, LOADING }

@Composable
private fun Step(s: StepState, title: String, hint: String, extra: @Composable () -> Unit = {}) {
    val p = LocalPalette.current
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        val mark = Modifier.size(32.dp).clip(CircleShape)
        when (s) {
            StepState.DONE -> Box(mark.background(p.primary).semantics { contentDescription = "Готово" }, contentAlignment = Alignment.Center) { Ico(Icons.Check, p.onPrimary, 18.dp) }
            StepState.WARN -> Box(mark.background(p.warn).semantics { contentDescription = "Внимание" }, contentAlignment = Alignment.Center) { T("!", 18.sp, p.onWarn, FontWeight.Bold) }
            StepState.LOADING -> Box(mark.background(p.secondaryBox).semantics { contentDescription = "Идёт" }, contentAlignment = Alignment.Center) { Ico(Icons.Download, p.primary, 18.dp) }
            StepState.TODO -> Box(mark.border(2.dp, p.outline, CircleShape).semantics { contentDescription = "Не сделано" })
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            T(title, 16.sp, line = 22.sp)
            T(hint, 14.sp, p.muted, line = 20.sp)
            extra()
        }
    }
}

@Composable
private fun LinkBtn(text: String, onClick: () -> Unit) {
    Box(Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button, onClick = onClick).padding(end = 12.dp),
        contentAlignment = Alignment.CenterStart) {
        T(text, 14.sp, LocalPalette.current.primary, FontWeight.Medium)
    }
}

/** The language pack: its state, a progress bar while it downloads, and its button. */
@Composable
private fun PackBlock(state: AppState, actions: AppActions) {
    val p = LocalPalette.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        T("Распознавание английского и русского", 16.sp, p.text, FontWeight.Medium)
        T(state.speechPack.line, 14.sp, p.muted, line = 20.sp)
        state.speechPack.progress?.let { LinearProgressIndicator({ it }, Modifier.fillMaxWidth(), color = p.primary, trackColor = p.secondaryBox) }
        state.speechPack.action?.let { label ->
            if (label == "Удалить") Btn(label, minHeight = 48.dp, container = p.secondaryBox, content = p.onSecondaryBox) { actions.speechAction(delete = true) }
            else Btn(label, minHeight = 48.dp) { actions.speechAction() }
        }
        if (state.speechPack.ready) T("Если язык карточки определился неверно, нажми на карточку и выбери язык.", 13.sp, p.muted, line = 18.sp)
    }
}

/** The Russian recognizer for my own speech in a call (0.22): its state, progress and button. */
@Composable
private fun RuPackBlock(state: AppState, actions: AppActions) {
    val p = LocalPalette.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        T("Распознавание твоей речи (русский)", 16.sp, p.text, FontWeight.Medium)
        T(state.ruPack.line, 14.sp, p.muted, line = 20.sp)
        state.ruPack.progress?.let { LinearProgressIndicator({ it }, Modifier.fillMaxWidth(), color = p.primary, trackColor = p.secondaryBox) }
        state.ruPack.action?.let { label ->
            if (label == "Удалить") Btn(label, minHeight = 48.dp, container = p.secondaryBox, content = p.onSecondaryBox) { actions.ruPackAction(delete = true) }
            else Btn(label, minHeight = 48.dp) { actions.ruPackAction() }
        }
    }
}

/** The other side's English recognizer (0.25.0): its state, progress and button. */
@Composable
private fun EnPackBlock(state: AppState, actions: AppActions) {
    val p = LocalPalette.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        T("Распознавание собеседника по-английски", 16.sp, p.text, FontWeight.Medium)
        T(state.enPack.line, 14.sp, p.muted, line = 20.sp)
        state.enPack.progress?.let { LinearProgressIndicator({ it }, Modifier.fillMaxWidth(), color = p.primary, trackColor = p.secondaryBox) }
        state.enPack.action?.let { label ->
            if (label == "Удалить") Btn(label, minHeight = 48.dp, container = p.secondaryBox, content = p.onSecondaryBox) { actions.enPackAction(delete = true) }
            else Btn(label, minHeight = 48.dp) { actions.enPackAction() }
        }
    }
}

// ---------------------------------------------------------------- Для отладки

/**
 * «Голос в звонок» (0.21.0 probe, Igor 06.12): the phone's Hebrew and Russian voices, each heard by Igor alone, and
 * the Hebrew test phrase played into a running call two ways, with the microphone muted or not.
 */
@Composable
private fun VoiceProbe(state: AppState, actions: AppActions) {
    val p = LocalPalette.current
    LaunchedEffect(Unit) { actions.voice("start") }
    SectionTitle("Голос в звонок (проба)")
    T(state.voiceLine.ifEmpty { "Загружаю голоса…" } + "\nВо время звонка: «В звонок» говорит собеседнику фразу на иврите. " +
        "Спроси, слышит ли он её и слышит ли тебя, когда микрофон выключен. «Через приложение»: собеседник " +
        "слышит только «В звонок», тебя не слышит, а приложение слышит тебя.", 13.sp, p.muted, line = 18.sp,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
    if (state.heVoices.isNotEmpty()) ChoiceRow("Голос иврита", null, state.heVoice, state.heVoices.map { it to it }) { actions.voice("he", it) }
    if (state.ruVoices.isNotEmpty()) ChoiceRow("Голос русского", null, state.ruVoice, state.ruVoices.map { it to it }) { actions.voice("ru", it) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val b = Modifier.weight(1f)
            Btn("Послушать иврит", b, minHeight = 48.dp, size = 14.sp, sidePadding = 6.dp, container = p.secondaryBox, content = p.onSecondaryBox) { actions.voice("hear_he") }
            Btn("Послушать русский", b, minHeight = 48.dp, size = 14.sp, sidePadding = 6.dp, container = p.secondaryBox, content = p.onSecondaryBox) { actions.voice("hear_ru") }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val b = Modifier.weight(1f)
            Btn("В звонок 1", b, minHeight = 48.dp, size = 14.sp, sidePadding = 6.dp) { actions.voice("call0") }
            Btn("В звонок 2", b, minHeight = 48.dp, size = 14.sp, sidePadding = 6.dp) { actions.voice("call1") }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val b = Modifier.weight(1f)
            Btn("Выкл. мой микрофон", b, minHeight = 48.dp, size = 14.sp, sidePadding = 6.dp, container = p.secondaryBox, content = p.onSecondaryBox) { actions.voice("mute_on") }
            Btn("Вкл. микрофон", b, minHeight = 48.dp, size = 14.sp, sidePadding = 6.dp, container = p.secondaryBox, content = p.onSecondaryBox) { actions.voice("mute_off") }
        }
        // 0.21.1: muting silences the app too (Pixel 06.12, -120 dBFS), so the call goes through the app instead
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val b = Modifier.weight(1f)
            Btn("Через приложение: трубка", b, minHeight = 48.dp, size = 14.sp, sidePadding = 6.dp) { actions.voice("redirect_on") }
            Btn("Через приложение: динамик", b, minHeight = 48.dp, size = 14.sp, sidePadding = 6.dp) { actions.voice("redirect_speaker") }
        }
        Btn("Звонок как обычно", Modifier.fillMaxWidth(), minHeight = 48.dp, size = 14.sp, container = p.secondaryBox, content = p.onSecondaryBox) { actions.voice("redirect_off") }
        Btn("Уровень моего микрофона", Modifier.fillMaxWidth(), minHeight = 48.dp, size = 14.sp, container = p.secondaryBox, content = p.onSecondaryBox) { actions.voice("level") }
        if (state.voiceResult.isNotEmpty()) T(state.voiceResult, 13.sp, p.text, line = 18.sp)
    }
}

@Composable
fun DebugScreen(state: AppState, actions: AppActions, back: () -> Unit) {
    val p = LocalPalette.current
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Header("Для отладки", back = back)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            watch(state)
            SectionTitle("Сейчас")
            if (state.status.isNotEmpty()) T(state.status, 14.sp, p.muted, line = 20.sp, modifier = Modifier.padding(horizontal = 16.dp))
            Text(state.metrics + (if (state.lagLine.isNotEmpty()) "\n" + state.lagLine else "") +
                (if (state.speedLine.isNotEmpty()) "\n" + state.speedLine else ""), Modifier.padding(horizontal = 16.dp),
                color = p.muted, fontSize = 14.sp, lineHeight = 20.sp)
            // 0.20.2 (Igor 06.12): memory and space moved here from «Языки»; «Время» (deadline, pause) is gone, the
            // defaults stay (LiveSettings: 3 s, 0.8 s)
            if (state.memLine.isNotEmpty()) {
                SectionTitle("Память")
                T(state.memLine, 14.sp, p.muted, line = 20.sp, modifier = Modifier.padding(horizontal = 16.dp))
            }
            SectionTitle("Место")
            if (state.modelsLine.isNotEmpty()) T(state.modelsLine, 14.sp, p.muted, line = 20.sp, modifier = Modifier.padding(horizontal = 16.dp))
            if (state.oldBytes > 0) Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                T(state.oldLine, 14.sp, p.muted)
                Btn("Удалить старые модели", icon = Icons.Trash, minHeight = 48.dp, container = p.secondaryBox, content = p.onSecondaryBox) { actions.cleanup() }
            }
            PackBlock(state, actions)
            RuPackBlock(state, actions)
            EnPackBlock(state, actions)
            VoiceProbe(state, actions)
            SectionTitle("Проверки")
            for ((name, title, hint) in listOf(
                Triple("weekdays", "Дни недели", "День, которого нет в иврите, исправляется"),
                Triple("numbers", "Числа", "Число, до которого иврит ещё не дошёл, убирается"),
                Triple("menu", "Меню «нажмите»", "Исправляет «нажмите 2» в голосовых меню"),
                // Igor 08.12: only final translations on screen, drafts behind this switch
                Triple("drafts", "Черновой перевод", "Перевод по ходу фразы, до чистовика"),
                // Igor 10.12: «озвучку на русском пока отключи, но не удаляй, в UI не выводи, только в отладке»
                Triple("say_to_me", "Русская озвучка собеседника", "Чистовик собеседника голосом по-русски, пока включена «Сказать»"),
            )) {
                val on = actions.knob(name) == "true"
                SwitchRow(title, hint, on) { actions.setKnob(name, it.toString()) }
            }
            // 0.19.3 (Igor 01.12: «сохранить/отправить журнал дублируется»): the journal is only in Настройки → Журнал
            T("Версия ${state.version}", 12.sp, p.muted, modifier = Modifier.padding(16.dp))
            Spacer(Modifier.height(16.dp))
        }
    }
}
