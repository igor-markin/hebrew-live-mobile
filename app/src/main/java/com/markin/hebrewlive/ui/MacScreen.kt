package com.markin.hebrewlive.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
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
 * «Перевод на Маке» (T-737, stage 1): the Mac's address and state. «Звонок» and «Микрофон» start the app's session
 * (the same as autostart does on a call); its translation is on the call's screen.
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
                T("На звонке перевод включается сам, если включён автозапуск.", 13.sp, p.muted, line = 18.sp)
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Btn("Открыть перевод", Modifier.weight(1f), minHeight = 52.dp) { go("live") }
                    Btn("Стоп (" + (if (s.kind == "call") "звонок" else "микрофон") + ")", Modifier.weight(1f), minHeight = 52.dp,
                        container = p.secondaryBox, content = p.onSecondaryBox) { actions.stopSession() }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        LazyColumn(Modifier.weight(1f).padding(horizontal = 16.dp), state = list, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(MacLink.lines) { l ->
                Column {
                    T(l.he, 14.sp, p.muted)
                    T(l.ru, 24.sp, p.text, FontWeight.Medium, 30.sp)
                }
            }
            if (MacLink.partial.isNotBlank()) item { T(MacLink.partial + " …", 14.sp, p.muted) }
        }
        Box(Modifier.height(12.dp))
    }
}
