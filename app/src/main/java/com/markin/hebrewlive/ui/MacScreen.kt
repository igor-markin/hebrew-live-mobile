package com.markin.hebrewlive.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.markin.hebrewlive.MacLink

/**
 * The Mac's state in words, a sign and a colour (never a colour alone): on the call's screen and on «Перевод на
 * Маке». «Мак недоступен» is big: the translation stops while it shows.
 */
@Composable
fun MacStatus(modifier: Modifier = Modifier, compact: Boolean = false) {
    val p = LocalPalette.current
    val (sign, word, color) = when (MacLink.conn) {
        MacLink.Conn.ONLINE -> Triple("✓", "Мак на связи" + (MacLink.rttMs?.let { " · $it мс" } ?: ""), Color(0xFF2E7D32))
        MacLink.Conn.CONNECTING -> Triple("…", "Подключаюсь к Маку", p.muted)
        MacLink.Conn.BUSY -> Triple("⛔", "Мак занят", Color(0xFFB3261E))
        MacLink.Conn.OFFLINE -> Triple("✕", "Мак недоступен", Color(0xFFB3261E))
        MacLink.Conn.OFF -> Triple("○", "Выключено", p.muted)
    }
    val bad = MacLink.conn == MacLink.Conn.OFFLINE || MacLink.conn == MacLink.Conn.BUSY
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(color.copy(alpha = 0.15f))
        .padding(horizontal = 14.dp, vertical = if (compact && !bad) 8.dp else 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        T(sign, if (compact && !bad) 20.sp else 28.sp, color, FontWeight.Bold)
        Column(Modifier.weight(1f)) {
            T(word, if (MacLink.conn == MacLink.Conn.OFFLINE) 26.sp else if (compact) 15.sp else 18.sp, color, FontWeight.Bold)
            if (MacLink.detail.isNotBlank()) T(MacLink.detail, 13.sp, p.muted)
            if (MacLink.running && (!compact || bad || MacLink.input == null || MacLink.droppedS >= 1)) T(
                "Звук: " + (MacLink.input ?: "не открыт") +
                    (if (MacLink.droppedS >= 1) " · выброшено ${MacLink.droppedS.toInt()} с" else ""), 13.sp, p.muted)
        }
    }
}

/**
 * The other side's gender for the Mac (0.39.0; the 👩/👨 of 0.24.6–0.35.0 with «авто» added): one choice of three in one
 * frame, each a sign and a word; the chosen one is filled, framed and ticked ✓, the others dimmed — not a colour alone.
 * A tap goes to the Mac at once and stays for the call (its history keeps it); the next call starts on auto again.
 */
@Composable
fun OtherGenderPicker(actions: AppActions, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val now = MacLink.otherGender
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        T("Собеседник", 12.sp, p.muted, FontWeight.Medium)
        Row(Modifier.fillMaxWidth().height(52.dp).clip(RoundedCornerShape(18.dp)).background(p.surfaceHigh)
            .border(1.5.dp, p.outline, RoundedCornerShape(18.dp)).padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for ((value, sign, word) in listOf(Triple("f", "👩", "Женщина"), Triple("m", "👨", "Мужчина"), Triple("", "❔", "Авто"))) {
                val on = now == value
                Row(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(14.dp)).background(if (on) p.primaryBox else Color.Transparent)
                    .then(if (on) Modifier.border(2.5.dp, p.primary, RoundedCornerShape(14.dp)) else Modifier)
                    .clickable(role = Role.RadioButton, onClickLabel = "Собеседник: $word") { actions.setOtherGender(value) }
                    .semantics(mergeDescendants = true) {
                        selected = on
                        contentDescription = "Собеседник: " + (if (value.isEmpty()) "определять по речи" else word.lowercase()) +
                            if (on) ", выбрано" else ""
                    },
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally)) {
                    if (on) T("✓", 13.sp, p.onPrimaryBox, FontWeight.ExtraBold)
                    T(sign, 18.sp, modifier = Modifier.alpha(if (on) 1f else .5f))
                    T(word, 14.sp, if (on) p.onPrimaryBox else p.muted, if (on) FontWeight.Bold else FontWeight.Medium, maxLines = 1)
                }
            }
        }
    }
}

/** A line from the Mac: a draft (closed, its final pass to come) says «черновик» and is grey; the final replaces it. */
@Composable
private fun MacLine(l: MacLink.Line) {
    val p = LocalPalette.current
    Column {
        if (!l.final) T("✎ черновик", 12.sp, p.muted, FontWeight.Medium)
        T(l.he, 14.sp, p.muted)
        T(l.ru.ifBlank { "…" }, 24.sp, if (l.final) p.text else p.muted, FontWeight.Medium, 30.sp)
    }
}

/** What the Mac hears now: the Hebrew, and under it the draft Russian when the Mac sends one (0.39.0). */
@Composable
fun MacPartial(modifier: Modifier = Modifier, big: Boolean = false) {
    val p = LocalPalette.current
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        T(MacLink.partial + " …", if (big) 15.sp else 14.sp, p.muted, line = if (big) 22.sp else 20.sp)
        if (MacLink.partialRu.isNotBlank()) T("✎ " + MacLink.partialRu, 20.sp, p.muted, line = 28.sp)
    }
}

/**
 * «Перевод на Маке» (T-737, stage 1): the Mac's address and state. «Звонок» and «Микрофон» start the app's session
 * (the same as «Перевести» over the dialer does on a call); its translation is on the call's screen.
 */
@Composable
fun MacScreen(state: AppState, actions: AppActions, go: (String) -> Unit, back: () -> Unit) {
    val p = LocalPalette.current
    val context = LocalContext.current
    var url by remember { mutableStateOf(MacLink.url(context)) }
    val list = rememberLazyListState()
    LaunchedEffect(MacLink.lines.size) { if (MacLink.lines.isNotEmpty()) list.animateScrollToItem(MacLink.lines.size - 1) }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Header("Перевод на Маке", back = back)
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            MacStatus()
            val s = state.session
            if (s == null) {
                OutlinedTextField(url, { url = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { T("Адрес Мака (wss://…/ws)", 12.sp, p.muted) })
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Btn("Звонок", Modifier.weight(1f), minHeight = 52.dp) {
                        MacLink.setUrl(context, url); actions.startCall()
                    }
                    Btn("Микрофон", Modifier.weight(1f), minHeight = 52.dp) {
                        MacLink.setUrl(context, url); actions.startMic()
                    }
                }
                T("На звонке перевод включают кнопки «Ответить с Тиргум» и «Перевести» поверх звонилки.", 13.sp, p.muted, line = 18.sp)
                Btn("🎚 Звуковая лаборатория", Modifier.fillMaxWidth(), minHeight = 48.dp, container = p.secondaryBox,
                    content = p.onSecondaryBox) { MacLink.setUrl(context, url); go("lab") }
                OtherGenderPicker(actions)
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Btn("Открыть перевод", Modifier.weight(1f), minHeight = 52.dp) { go("live") }
                    Btn("Стоп (" + (if (s.kind == "call") "звонок" else "микрофон") + ")", Modifier.weight(1f), minHeight = 52.dp,
                        container = p.secondaryBox, content = p.onSecondaryBox) { actions.stopSession() }
                }
                if (s.kind == "call") OtherGenderPicker(actions)
            }
        }
        Spacer(Modifier.height(8.dp))
        LazyColumn(Modifier.weight(1f).padding(horizontal = 16.dp), state = list, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(MacLink.lines) { l -> MacLine(l) }
            if (MacLink.partial.isNotBlank()) item(key = "partial") { MacPartial() }
        }
        Box(Modifier.height(12.dp))
    }
}
