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
 * «Перевод на Маке» (T-737, stage 1): the call's or the microphone's audio goes to the Mac, the text comes back.
 * The status is always a word and a sign as well as a colour.
 */
@Composable
fun MacScreen(back: () -> Unit) {
    val p = LocalPalette.current
    val context = LocalContext.current
    var url by remember { mutableStateOf(MacLink.url(context)) }
    val list = rememberLazyListState()
    LaunchedEffect(MacLink.lines.size) { if (MacLink.lines.isNotEmpty()) list.animateScrollToItem(MacLink.lines.size - 1) }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Header("Перевод на Маке", back = back)
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val (sign, word, color) = when (MacLink.conn) {
                MacLink.Conn.ONLINE -> Triple("✓", "Мак на связи" + (MacLink.rttMs?.let { " · $it мс" } ?: ""), Color(0xFF2E7D32))
                MacLink.Conn.CONNECTING -> Triple("…", "Подключаюсь к Маку", p.muted)
                MacLink.Conn.BUSY -> Triple("⛔", "Мак занят", Color(0xFFB3261E))
                MacLink.Conn.OFFLINE -> Triple("✕", "Мак недоступен", Color(0xFFB3261E))
                MacLink.Conn.OFF -> Triple("○", "Выключено", p.muted)
            }
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(color.copy(alpha = 0.15f)).padding(14.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                T(sign, 28.sp, color, FontWeight.Bold)
                Column(Modifier.weight(1f)) {
                    T(word, if (MacLink.conn == MacLink.Conn.OFFLINE) 26.sp else 18.sp, color, FontWeight.Bold)
                    if (MacLink.detail.isNotBlank()) T(MacLink.detail, 13.sp, p.muted)
                    if (MacLink.running) T(
                        "Звук: " + (MacLink.input ?: "не открыт") +
                            (if (MacLink.droppedS >= 1) " · выброшено ${MacLink.droppedS.toInt()} с" else ""), 13.sp, p.muted)
                }
            }
            if (!MacLink.running) {
                OutlinedTextField(url, { url = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { T("Адрес Мака (wss://…/ws)", 12.sp, p.muted) })
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Btn("Звонок", Modifier.weight(1f), minHeight = 52.dp) {
                        MacLink.setUrl(context, url); MacLink.start(context, MacLink.Source.CALL)
                    }
                    Btn("Микрофон", Modifier.weight(1f), minHeight = 52.dp) {
                        MacLink.setUrl(context, url); MacLink.start(context, MacLink.Source.MIC)
                    }
                }
            } else {
                Btn("Стоп (" + (if (MacLink.source == MacLink.Source.CALL) "звонок" else "микрофон") + ")",
                    Modifier.fillMaxWidth(), minHeight = 52.dp) { MacLink.stop() }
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
