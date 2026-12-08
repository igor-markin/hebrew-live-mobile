package com.markin.hebrewlive.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.markin.hebrewlive.CallText
import com.markin.hebrewlive.History

// ---------------------------------------------------------------- one card

private fun clock(seconds: Double): String {
    val s = seconds.toLong().coerceAtLeast(0)
    return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
}

private fun sideLabel(side: String) = when (side) {
    "me" -> "Я"
    "mic" -> "Рядом"
    else -> "Собеседник"
}

/** A dashed outline: the card that is still being heard. */
private fun Modifier.dashed(color: Color) = drawBehind {
    drawRoundRect(color, style = Stroke(1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))),
        cornerRadius = CornerRadius(16.dp.toPx()))
}

/** «по-русски», «по-английски»: the language of a card that is not Hebrew. */
fun langLabel(lang: String) = when (lang) {
    "ru" -> "по-русски"
    "en" -> "по-английски"
    else -> "на иврите"
}

@Composable
fun LiveCard(card: CardUi, partial: String?, showHebrew: Boolean, now: Boolean, onLanguage: ((String) -> Unit)? = null) {
    val p = LocalPalette.current
    val scale = LocalTextScale.current
    val open = card.open
    var choosing by remember(card.id) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(if (open) p.bg else p.surface)
        .then(if (open) Modifier.dashed(p.outline) else Modifier)
        .then(if (onLanguage != null) Modifier.clickable(onClickLabel = "Выбрать язык карточки") { choosing = !choosing } else Modifier)
        .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val tag = if (card.lang != "he") " · ${langLabel(card.lang)}" else ""
            Caps("${sideLabel(card.side)} · ${if (now) "сейчас" else clock(card.at)}$tag", modifier = Modifier.weight(1f))
            if (card.final) {
                Ico(Icons.Check, p.primary, 14.dp)
                Spacer(Modifier.width(4.dp))
                T("чистовик", 12.sp, p.primary, FontWeight.Medium, spacing = .4.sp)
            } else {
                // no drafts (Igor 08.12): a Hebrew card without Russian is waiting for its final translation
                val waiting = card.lang == "he" && card.russian.isBlank()
                Ico(Icons.Pencil, p.muted, 14.dp)
                Spacer(Modifier.width(4.dp))
                T(if (waiting) "перевожу" else "черновик", 12.sp, p.muted, FontWeight.Medium, spacing = .4.sp)
            }
        }
        val waiting = !card.final && card.lang == "he" && card.russian.isBlank()
        val ru = card.russian.ifBlank { if (open || waiting) "…" else "" }
        if (ru.isNotEmpty()) T(ru, (20 * scale).sp, if (open && card.lang == "he") p.muted else p.text, line = (28 * scale).sp)
        if (card.lang == "en") {
            // the English as heard, under its translation
            T(card.speech.joinToString(" ") { it.text }, (15 * scale).sp, p.muted, line = (22 * scale).sp)
        }
        // the Hebrew while its translation is not there yet, even with «показывать иврит» off (Igor 08.12: «иврит,
        // перевод в конце»)
        if (card.lang == "he" && (showHebrew || waiting) && card.hebrew.isNotEmpty()) {
            val text = buildAnnotatedString {
                card.hebrew.forEachIndexed { i, w ->
                    if (i > 0) append(' ')
                    if (i < card.covered || !open || waiting) append(w)
                    else withStyle(SpanStyle(color = p.unheard, textDecoration = TextDecoration.Underline)) { append(w) }
                }
                if (open && partial != null) {
                    append(' ')
                    // the word still being written: italic, in a colour that keeps 4.5:1 (the outline grey has 4.3)
                    withStyle(SpanStyle(color = p.unheard, fontStyle = androidx.compose.ui.text.font.FontStyle.Italic)) { append(partial) }
                }
            }
            Text(text, Modifier.fillMaxWidth(), color = p.muted, fontSize = (15 * scale).sp, lineHeight = (22 * scale).sp, style = HebrewStyle)
        }
        if (card.lang == "he") for (line in card.speech) {
            // a Russian or English phrase inside a Hebrew card (a menu in several languages)
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(p.secondaryBox).padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Caps(langLabel(line.lang), p.onSecondaryBox)
                if (line.lang == "en") {
                    T(line.ru ?: "…", (17 * scale).sp, p.onSecondaryBox, line = (24 * scale).sp)
                    T(line.text, (14 * scale).sp, p.onSecondaryBox, line = (20 * scale).sp)
                } else T(line.text, (17 * scale).sp, p.onSecondaryBox, line = (24 * scale).sp)
            }
        }
        if (choosing && onLanguage != null) {
            T("Это сказано:", 13.sp, p.muted)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((lang, label) in listOf("he" to "на иврите", "ru" to "по-русски", "en" to "по-английски")) {
                    val current = card.lang == lang
                    Row(Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(10.dp))
                        .background(if (current) p.primaryBox else p.bg).border(1.dp, p.outlineSoft, RoundedCornerShape(10.dp))
                        .clickable(role = Role.Button) { choosing = false; if (!current) onLanguage(lang) }
                        .padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (current) Ico(Icons.Check, p.onPrimaryBox, 16.dp)
                        T(label, 15.sp, if (current) p.onPrimaryBox else p.text, FontWeight.Medium)
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- live translation

@Composable
fun LiveScreen(state: AppState, actions: AppActions, go: (String) -> Unit, back: () -> Unit) {
    val p = LocalPalette.current
    val s = state.session
    val list = rememberLazyListState()
    val cards = state.cards
    LaunchedEffect(cards.size, cards.lastOrNull()?.russian, state.partial) {
        if (cards.isNotEmpty()) list.animateScrollToItem(cards.size - 1)
    }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        val title = s?.title ?: "Перевод"
        // a call has one line on top: who and how long (0.24.1, Igor 06.12: the screen is overloaded)
        val call = s?.kind == "call"
        val subtitle = when {
            s == null -> "Перевод закончился. Он сохранён в истории"
            call -> null
            else -> "Слушаю микрофон · ${duration(state.elapsed)}"
        }
        Header(if (call) "$title · ${duration(state.elapsed)}" else title, subtitle, back = back, maxLines = if (call) 1 else 2) {
            if (s?.kind == "call") IconBtn(Icons.Layers, "Панель поверх звонилки") { actions.toDialer() }
            IconBtn(Icons.Gear, "Настройки") { go("settings") }
        }
        // a call keeps only the recording dot here; the microphone and the gender are big buttons at the bottom (0.24.6)
        if (s != null && s.kind == "call" && s.recording) Row(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            // a dot and a word, not a colour alone (Igor does not tell colours apart)
            if (s.recording) Row(Modifier.semantics(mergeDescendants = true) { contentDescription = "Запись идёт" },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(p.text))
                T("запись", 12.sp, p.muted)
            }
        }
        if (s != null && s.kind == "call" && state.mineMode != "off")
            BalanceRow(state, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 4.dp)) { actions.balance(it) }
        if (s != null && s.kind != "call") FlowRow(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (s.recording) Row(Modifier.heightIn(min = 32.dp).clip(RoundedCornerShape(8.dp)).background(p.warn).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(p.onWarn))
                T("Запись идёт", 14.sp, p.onWarn, FontWeight.Medium)
            }
            Row(Modifier.heightIn(min = 32.dp).clip(RoundedCornerShape(8.dp)).border(1.dp, p.outlineSoft, RoundedCornerShape(8.dp))
                .padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Ico(if (s.kind == "call") Icons.Ears else Icons.Mic, p.muted, 18.dp)
                T(when {
                    s.paused -> "Перевод на паузе"
                    s.input == null -> if (s.kind == "call") "Жду звук звонка…" else "Открываю микрофон…"
                    s.kind == "mic" -> "Слушаю микрофон"
                    s.bothSides -> "Слушаю обе стороны"
                    else -> "Слушаю собеседника"
                }, 14.sp, p.muted, FontWeight.Medium)
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.Bottom)) {
            if (cards.isEmpty()) item {
                T(if (s == null) "В этот раз ничего не прозвучало." else if (s.kind == "call") "Перевод появится, как только собеседник заговорит."
                else "Перевод появится, как только кто-то заговорит.", 16.sp, p.muted, line = 24.sp,
                    modifier = Modifier.padding(vertical = 24.dp))
            }
            items(cards, key = { it.id }) { c ->
                LiveCard(c, if (c === cards.lastOrNull()) state.partial else null, state.showHebrew, now = c.open,
                    onLanguage = if (s != null) { lang -> actions.setLanguage(c.id, lang) } else null)
            }
        }
        state.note?.let { note ->
            Row(Modifier.fillMaxWidth().background(p.warn).padding(horizontal = 16.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Ico(Icons.Warning, p.onWarn, 18.dp)
                T(note, 14.sp, p.onWarn, line = 20.sp)
            }
        }
        if (state.menu.isNotEmpty() && s?.kind == "call") MenuStrip(state) { go("menu") }
        if (s?.kind == "call") MineBar(state, actions)
        val big = bigFont()
        FlowRow(Modifier.fillMaxWidth().background(p.bar).navigationBarsPadding().heightIn(min = 80.dp).padding(horizontal = 16.dp, vertical = 8.dp),
            itemVerticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp), maxItemsInEachRow = if (big) 1 else 2) {
            when {
                s == null -> Btn("Готово", Modifier.weight(1f), minHeight = 56.dp) { back() }
                s.kind == "call" && s.sim -> {
                    Btn("Закончить", Modifier.weight(1f), icon = if (big) null else Icons.Stop, container = p.secondaryBox, content = p.onSecondaryBox,
                        shape = RoundedCornerShape(24.dp), minHeight = 48.dp, size = 14.sp) { actions.stopSession() }
                    Btn(if (s.paused) "Продолжить перевод" else "Пауза перевода", Modifier.weight(1.4f), icon = if (big) null else if (s.paused) Icons.Play else Icons.Pause,
                        container = p.primaryBox, content = p.onPrimaryBox, size = 15.sp) { actions.togglePause() }
                }
                s.kind == "call" -> {
                    Btn("Звонилка", Modifier.weight(1f), icon = if (big) null else Icons.Dialpad, container = p.secondaryBox, content = p.onSecondaryBox,
                        shape = RoundedCornerShape(24.dp), minHeight = 48.dp, size = 14.sp) { actions.toDialer() }
                    Btn(if (s.paused) "Продолжить перевод" else "Пауза перевода", Modifier.weight(1.4f), icon = if (big) null else if (s.paused) Icons.Play else Icons.Pause,
                        container = p.primaryBox, content = p.onPrimaryBox, size = 15.sp) { actions.togglePause() }
                }
                else -> {
                    Btn(if (s.paused) "Продолжить" else "Пауза", Modifier.weight(1f), icon = if (s.paused) Icons.Play else Icons.Pause,
                        container = p.secondaryBox, content = p.onSecondaryBox, shape = RoundedCornerShape(24.dp), minHeight = 48.dp, size = 14.sp) { actions.togglePause() }
                    Btn("Закончить", Modifier.weight(1.4f), icon = Icons.Stop, container = p.primaryBox, content = p.onPrimaryBox, size = 15.sp) { actions.stopSession() }
                }
            }
        }
    }
}

/**
 * My microphone in the call (0.24.5, Igor 06.12 «вкл/выкл микрофон»): the state in words and a crossed sign, not
 * only a colour (Igor does not tell colours apart).
 */
@Composable
fun MicChip(state: AppState, modifier: Modifier = Modifier, big: Boolean = false, toggle: () -> Unit) {
    val p = LocalPalette.current
    val off = state.micOff
    Row(modifier.heightIn(min = if (big) 56.dp else 36.dp).clip(RoundedCornerShape(if (big) 12.dp else 8.dp))
        .background(if (off) p.warn else p.bg).border(1.dp, if (off) p.onWarn else if (big) p.outline else p.outlineSoft, RoundedCornerShape(if (big) 12.dp else 8.dp))
        .clickable(role = Role.Switch, onClickLabel = if (off) "Включить микрофон" else "Выключить микрофон", onClick = toggle)
        .semantics { contentDescription = if (off) "Микрофон выключен" else "Микрофон включён" }
        .padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp, if (big) Alignment.CenterHorizontally else Alignment.Start)) {
        Ico(Icons.Mic, if (off) p.onWarn else p.text, if (big) 22.dp else 18.dp)
        T(if (off) "✕ Микрофон выкл" else "Микрофон вкл", if (big) 18.sp else 14.sp, if (off) p.onWarn else p.text,
            if (big) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1)
    }
}

/**
 * The other side against the Russian said to me (0.24.5, Igor 06.12 «регулировка громкости собеседника относительно
 * голоса переводчика»): the slider and both loudnesses in words.
 */
@Composable
fun BalanceRow(state: AppState, modifier: Modifier = Modifier, set: (Int) -> Unit) {
    val p = LocalPalette.current
    var v by remember(state.balance) { mutableStateOf(state.balance.toFloat()) }
    val (other, translator) = com.markin.hebrewlive.Core.balanceGains(v.toInt())
    Column(modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            T("Собеседник ${(other * 100).toInt()} %", 13.sp, p.muted, modifier = Modifier.weight(1f), maxLines = 1)
            T("Переводчик ${(translator * 100).toInt()} %", 13.sp, p.muted, maxLines = 1)
        }
        androidx.compose.material3.Slider(value = v, onValueChange = { v = it }, onValueChangeFinished = { set(v.toInt()) },
            valueRange = 0f..100f, modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp)
                .semantics { contentDescription = "Громкость: собеседник ${(other * 100).toInt()} %, переводчик ${(translator * 100).toInt()} %" })
    }
}

/**
 * The other side's gender for «я пришла», «ты» (0.24.6, Igor 06.12: «по-умолчанию собеседник женщина, но я могу
 * переключать сразу»): a woman from the call's start, one tap switches Ж ↔ М.
 */
@Composable
fun GenderButton(state: AppState, actions: AppActions, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    state.tick   // drawn again after a tap
    val man = actions.knob("other") == "m"
    Row(modifier.heightIn(min = 56.dp).clip(RoundedCornerShape(12.dp)).background(p.bg).border(1.dp, p.outline, RoundedCornerShape(12.dp))
        .clickable(role = Role.Button, onClickLabel = if (man) "Собеседник — женщина" else "Собеседник — мужчина") {
            actions.setKnob("other", if (man) "f" else "m")
        }
        .semantics { contentDescription = if (man) "Собеседник: мужчина" else "Собеседник: женщина" }
        .padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        T(if (man) "♂ Мужчина" else "♀ Женщина", 18.sp, p.text, FontWeight.SemiBold, maxLines = 1)
    }
}

/**
 * My voice in the call (0.22, Igor 06.12): «Говорю сам» (the other side hears me), «Перевожу» (every phrase after a
 * pause goes into the call in Hebrew), «Рация» (only what I say while holding the button). The chosen mode has a ✓,
 * not only a colour (Igor does not tell colours apart).
 */
@Composable
private fun MineBar(state: AppState, actions: AppActions) {
    val p = LocalPalette.current
    Column(Modifier.fillMaxWidth().background(p.bg).padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // only my last phrase, on one line (0.24.1, Igor 06.12: the screen is overloaded); the partial one while I speak
        // 0.24.6 (Igor 06.12: «мой текст быстро улетает за границы. Я не вижу что вводится»): all of it, wrapped, large,
        // scrolled to its end as it grows
        val partial = state.minePartial
        val last = state.mineLines.lastOrNull()
        if (partial != null) {
            val scroll = rememberScrollState()
            LaunchedEffect(partial) { scroll.scrollTo(scroll.maxValue) }
            Box(Modifier.fillMaxWidth().heightIn(max = 132.dp).verticalScroll(scroll)) {
                T("Я: $partial…", 20.sp, p.text, line = 28.sp)
            }
        } else if (last != null) T("Я: ${last.ru} · ${last.status}", 16.sp, p.text, line = 22.sp, maxLines = 3)
        LangRow(state, actions)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((mode, label) in listOf("off" to "Говорю сам", "auto" to "Перевожу", "hold" to "Рация")) {
                val on = state.mineMode == mode
                Row(Modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(10.dp)).background(if (on) p.primaryBox else p.bg)
                    .border(1.dp, if (on) p.primary else p.outlineSoft, RoundedCornerShape(10.dp))
                    .clickable(role = Role.Button) { actions.mine(mode) }.padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    T(if (on) "✓ $label" else label, 14.sp, if (on) p.onPrimaryBox else p.text, FontWeight.Medium)
                }
            }
        }
        if (state.mineLine.isNotEmpty()) T(state.mineLine, 13.sp, p.muted, line = 18.sp)
        if (state.mineMode == "hold") HoldButton(actions)
        // 0.24.6 (Igor 06.12): «кнопки нужно сделать заметно крупнее, в одну линию, внизу (микрофон и пол)»
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MicChip(state, Modifier.weight(1f), big = true) { actions.micToggle() }
            GenderButton(state, actions, Modifier.weight(1f))
        }
    }
}

/**
 * The other side's language (0.25.0, Igor 06.12: «сделай en->ru ru->en. выбор на экране звонка»): Hebrew or English,
 * switched during the call; the chosen one has a ✓.
 */
@Composable
fun LangRow(state: AppState, actions: AppActions) {
    val p = LocalPalette.current
    state.tick   // drawn again after a tap
    val lang = actions.knob("lang").ifEmpty { "he" }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        T("Собеседник говорит:", 14.sp, p.muted)
        for ((code, label) in listOf("he" to "Иврит", "en" to "English")) {
            val on = lang == code
            Row(Modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(10.dp)).background(if (on) p.primaryBox else p.bg)
                .border(1.dp, if (on) p.primary else p.outlineSoft, RoundedCornerShape(10.dp))
                .clickable(role = Role.RadioButton) { actions.setKnob("lang", code) }
                .semantics { contentDescription = "Собеседник говорит: $label" + if (on) ", выбрано" else "" }
                .padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                T(if (on) "✓ $label" else label, 15.sp, if (on) p.onPrimaryBox else p.text, FontWeight.Medium)
            }
        }
    }
}

/**
 * «Рация» (0.24.6, Igor 06.12: «если я держу долго и отпускаю, то само отправляется. Если нажал один раз, то держать
 * не надо. Но чтобы отправить надо отпустить»): held longer than [HOLD_TAP_MS] and released, the phrase goes; a short
 * tap keeps the microphone open without holding, and the next tap sends.
 */
@Composable
fun HoldButton(actions: AppActions) {
    val p = LocalPalette.current
    var down by remember { mutableStateOf(false) }
    var latched by remember { mutableStateOf(false) }
    val current by androidx.compose.runtime.rememberUpdatedState(actions)
    // leaving «Рация» or the screen while it is open sends what was said, as a release would
    DisposableEffect(Unit) { onDispose { if (down || latched) current.mineHold(false) } }
    val on = down || latched
    val label = when {
        latched -> "● Говорю… нажми, чтобы отправить"
        down -> "● Говорю… отпусти, чтобы отправить"
        else -> "Держи и говори · или нажми один раз"
    }
    Box(Modifier.fillMaxWidth().heightIn(min = 72.dp).clip(RoundedCornerShape(36.dp)).background(if (on) p.warn else p.primaryBox)
        .semantics { contentDescription = label }
        .pointerInput(Unit) {
            detectTapGestures(onPress = {
                if (latched) {
                    // the second tap: send on its release
                    tryAwaitRelease()
                    latched = false
                    current.mineHold(false)
                    return@detectTapGestures
                }
                val start = android.os.SystemClock.uptimeMillis()
                down = true
                current.mineHold(true)
                var released = false
                try { released = tryAwaitRelease() } finally {
                    down = false
                    if (released && android.os.SystemClock.uptimeMillis() - start < HOLD_TAP_MS) latched = true
                    else current.mineHold(false)
                }
            })
        }, contentAlignment = Alignment.Center) {
        T(label, 17.sp, if (on) p.onWarn else p.onPrimaryBox, FontWeight.SemiBold)
    }
}

/** Shorter than this, a press of «Рация» is a tap: the microphone stays open until the next tap. */
const val HOLD_TAP_MS = 400L

private fun points(n: Int) = when {
    n % 10 == 1 && n % 100 != 11 -> "$n пункт"
    n % 10 in 2..4 && n % 100 !in 12..14 -> "$n пункта"
    else -> "$n пунктов"
}

/** The answering machine's menu in one row (0.24.1, Igor 06.12): «Меню: N пунктов › Открыть»; the items are on the menu screen. */
@Composable
private fun MenuStrip(state: AppState, open: () -> Unit) {
    val p = LocalPalette.current
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).background(p.secondaryBox).clickable(role = Role.Button, onClick = open)
        .padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        T("Меню: ${points(state.menu.size)}", 15.sp, p.onSecondaryBox, FontWeight.Medium, modifier = Modifier.weight(1f), maxLines = 1)
        T("› Открыть", 15.sp, p.primary, FontWeight.Medium)
    }
}

// ---------------------------------------------------------------- the menu, as a list

@Composable
fun MenuScreen(state: AppState, actions: AppActions, back: () -> Unit) {
    val p = LocalPalette.current
    Column(Modifier.fillMaxSize().background(p.scrim)) {
        Box(Modifier.weight(1f).fillMaxWidth().clickable(onClickLabel = "Закрыть", onClick = back))
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)).background(p.surface)
            .navigationBarsPadding().padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(32.dp, 4.dp).clip(RoundedCornerShape(2.dp)).background(p.outline).align(Alignment.CenterHorizontally))
            Row(verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    T("Меню автоответчика", 22.sp, line = 28.sp)
                    T("Только то, что прозвучало в этом звонке", 14.sp, p.muted, line = 20.sp)
                }
                IconBtn(Icons.Close, "Закрыть", p.muted, back)
            }
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.menu.isEmpty()) T("Пока в этом звонке меню не звучало.", 16.sp, p.muted, line = 24.sp)
                for (m in state.menu) {
                    val big = bigFont()
                    FlowRow(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(if (m.now) p.primaryBox else p.bg)
                        .then(if (m.now) Modifier.border(2.dp, p.primary, RoundedCornerShape(16.dp)) else Modifier)
                        .padding(horizontal = 12.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically,
                        maxItemsInEachRow = if (big) 2 else 3) {
                        DigitBadge(m.digit, 48.dp, 22f, p.primary, p.onPrimary)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            T(m.label.ifEmpty { "Пункт ${m.digit}" }, 17.sp, if (m.now) p.onPrimaryBox else p.text, line = 22.sp)
                            if (m.now) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Ico(Icons.Wave, p.onPrimaryBox, 14.dp)
                                T("звучит сейчас", 12.sp, p.onPrimaryBox, FontWeight.Medium)
                            } else if (m.hebrew.isNotEmpty() && state.showHebrew) {
                                Text(m.hebrew, Modifier.fillMaxWidth(), color = p.muted, fontSize = 13.sp, style = HebrewStyle)
                            }
                        }
                        Btn("Нажать", if (big) Modifier.fillMaxWidth() else Modifier, minHeight = 44.dp, shape = RoundedCornerShape(22.dp), size = 14.sp) { actions.press(m.digit, fromApp = true); back() }
                    }
                }
            }
            Notice("«Нажать» отправит цифру в звонок. Если меню не ответило, нажми цифру на звонилке.")
        }
    }
}

// ---------------------------------------------------------------- the panel over the dialer

@Composable
fun OverlayPanel(state: AppState, collapsed: Boolean, onCollapse: () -> Unit, onExpand: () -> Unit, onOpenApp: () -> Unit, onDrag: (Int) -> Unit,
                 actions: AppActions? = null) {
    HebrewLiveTheme(state.textSize) {
        val p = LocalPalette.current
        val scale = LocalTextScale.current
        if (collapsed) {
            Box(Modifier.padding(8.dp).size(60.dp).shadow(6.dp, CircleShape).clip(CircleShape).background(p.primary)
                .pointerInput(Unit) { detectVerticalDragGestures { _, dy -> onDrag(dy.toInt()) } }
                .clickable(role = Role.Button, onClickLabel = "Развернуть панель", onClick = onExpand)
                .semantics { contentDescription = "Hebrew Live: развернуть панель" }, contentAlignment = Alignment.Center) {
                Ico(Icons.Ears, p.onPrimary, 26.dp)
            }
            return@HebrewLiveTheme
        }
        Column(Modifier.statusBarsPadding().padding(start = 12.dp, end = 12.dp, top = 12.dp).fillMaxWidth()
            .shadow(8.dp, RoundedCornerShape(24.dp)).clip(RoundedCornerShape(24.dp)).background(p.bg.copy(alpha = .97f))
            .padding(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val s = state.session
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (s?.recording == true) Row(Modifier.heightIn(min = 26.dp).clip(RoundedCornerShape(13.dp)).background(p.warn).padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.size(7.dp).clip(CircleShape).background(p.onWarn))
                    T("Запись", 12.sp, p.onWarn, FontWeight.Medium)
                }
                T("Hebrew Live · перевод", 13.sp, p.muted, modifier = Modifier.weight(1f), maxLines = 1)
                IconBtn(Icons.Expand, "Развернуть", p.muted, onOpenApp)
                IconBtn(Icons.Minimize, "Свернуть в кружок", p.muted, onCollapse)
            }
            val done = state.cards.filter { it.russian.isNotBlank() }
            val last = done.lastOrNull()
            val before = done.dropLast(1).lastOrNull()
            when {
                s?.input == null -> T(if (state.callAccess == CallAccessUi.READY) "Жду звук звонка…" else "Звук звонка не запущен. Открой Hebrew Live.",
                    16.sp, p.muted, line = 22.sp)
                last == null -> T("Перевод появится, как только собеседник заговорит.", 16.sp, p.muted, line = 22.sp)
                else -> {
                    if (before != null && !bigFont()) T(before.russian, (15 * scale).sp, p.muted, line = (21 * scale).sp, maxLines = 2)
                    T(last.russian, (19 * scale).sp, if (last.open) p.muted else p.text, FontWeight.Medium, (26 * scale).sp, maxLines = 4)
                }
            }
            if (state.menu.isNotEmpty()) {
                Caps("Меню · нажми цифру на звонилке")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (m in state.menu) {
                        Row(Modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(10.dp)).background(if (m.now) p.primary else p.secondaryBox)
                            .clickable(role = Role.Button, onClickLabel = "Нажать ${m.digit}") { state.note = null; pressFromOverlay?.invoke(m.digit) }
                            .padding(start = 6.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            DigitBadge(m.digit, 24.dp, 13f, if (m.now) p.onPrimary else p.primary, if (m.now) p.primary else p.onPrimary)
                            T(shortLabel(m.label, m.digit) + if (m.now) " · сейчас" else "", 13.sp, if (m.now) p.onPrimary else p.onSecondaryBox,
                                if (m.now) FontWeight.Medium else FontWeight.Normal, maxLines = 1)
                        }
                    }
                }
            }
            state.note?.let { T(it, 13.sp, p.muted, line = 18.sp) }
            // 0.24.5 (Igor 06.12, «в звонилке»): my microphone, and the balance while a translation mode is on
            if (actions != null && s?.kind == "call") {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MicChip(state) { actions.micToggle() }
                }
                if (state.mineMode != "off") BalanceRow(state) { actions.balance(it) }
            }
        }
    }
}

/** Set by the service: a chip on the panel presses its digit (the dialer is in front, so the key goes there). */
var pressFromOverlay: ((Char) -> Unit)? = null

private fun shortLabel(label: String, digit: Char): String {
    if (label.isEmpty()) return "Пункт $digit"
    if (label.length <= 22) return label
    var out = ""
    for (w in label.split(' ')) {
        if ((out + " " + w).trim().length > 22) break
        out = (out + " " + w).trim()
    }
    return out.ifEmpty { label.take(21) } + "…"
}

// ---------------------------------------------------------------- one call from the history

@Composable
fun CallScreen(state: AppState, actions: AppActions, id: String, back: () -> Unit) {
    val p = LocalPalette.current
    @Suppress("UNUSED_VARIABLE") val version = state.historyVersion   // the lines of this call changed: show them
    val s = state.history.firstOrNull { it.id == id }
    DisposableEffect(id) { onDispose { actions.leaveCall() } }
    if (s == null) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            Header("Звонок удалён", back = back)
        }
        return
    }
    val name = actions.nameOf(s) ?: if (s.kind == "call") "Звонок" else "Микрофон"
    var menuOpen by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Header(name, "${day(s.startMs)}, ${time(s.startMs)} · ${s.seconds / 60} мин ${s.seconds % 60} с", back = back) {
            IconBtn(Icons.Share, "Поделиться текстом") { actions.shareCall(id) }
            Box {
                IconBtn(Icons.More, "Ещё") { menuOpen = true }
                DropdownMenu(menuOpen, { menuOpen = false }) {
                    DropdownMenuItem(text = { Text("Сохранить текст (.txt)", fontSize = 16.sp) }, onClick = { menuOpen = false; actions.exportCall(id, "txt") })
                    DropdownMenuItem(text = { Text("Сохранить субтитры (.srt)", fontSize = 16.sp) }, onClick = { menuOpen = false; actions.exportCall(id, "srt") })
                    // 0.19.3 (Igor 01.12: «скачивание wav записи»): the recording as WAV, and the sound the recognizer heard
                    val wavs = remember(id, menuOpen) { actions.wavKinds(id) }
                    if ("call" in wavs) DropdownMenuItem(text = { Text("Сохранить запись (.wav)", fontSize = 16.sp) },
                        enabled = state.savingWav == null, onClick = { menuOpen = false; actions.saveWav(id, "call") })
                    if ("asr" in wavs) DropdownMenuItem(text = { Text("Сохранить звук распознавания (.wav)", fontSize = 16.sp) },
                        enabled = state.savingWav == null, onClick = { menuOpen = false; actions.saveWav(id, "asr") })
                    DropdownMenuItem(text = { Text("Удалить звонок", fontSize = 16.sp) }, onClick = { menuOpen = false; confirm = true })
                }
            }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            if (s.recording != null) Player(state, actions, s) else
                T(if (s.kind == "mic") "Без записи, только текст" else "Записи нет: её не было или срок хранения кончился. Текст остался.",
                    14.sp, p.muted, line = 20.sp, modifier = Modifier.padding(16.dp))
            TranscriptPanel(state, actions, s)
            if (s.sides == "both" && !s.meDone) T("Твой голос переведётся, когда процессор освободится.", 13.sp, p.muted, line = 18.sp,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            state.note?.let { T(it, 14.sp, p.muted, line = 20.sp, modifier = Modifier.padding(horizontal = 16.dp)) }
            s.speed?.takeIf { !it.isEmpty }?.let { sp ->
                T("Скорость перевода: ${sp.line()}",
                    12.sp, p.muted, line = 17.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            }
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val events = (s.lines.map { it.at to it as Any } + s.presses.map { it.at to it as Any }).sortedBy { it.first }
                if (events.isEmpty()) T("В этом звонке ничего не перевелось.", 16.sp, p.muted)
                for ((_, e) in events) when (e) {
                    is History.Line -> HistoryCard(e, CallText.translation(s, e), null, state.showHebrew, s.recording != null) { actions.play(id, e.at) }
                    is History.Press -> Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(p.secondaryBox).padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        DigitBadge(e.digit, 28.dp, 14f, p.primary, p.onPrimary)
                        T("Ты нажал ${e.digit}${if (e.label.isNotEmpty()) ": ${e.label.replaceFirstChar { it.lowercase() }}" else ""} · ${clock(e.at)}",
                            14.sp, p.onSecondaryBox, line = 20.sp)
                    }
                }
            }
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text("Удалить звонок?") },
        text = { Text("Удалятся перевод и запись этого звонка. Вернуть их будет нельзя.") },
        confirmButton = { TextButton({ confirm = false; actions.deleteCall(id); back() }) { Text("Удалить") } },
        dismissButton = { TextButton({ confirm = false }) { Text("Оставить") } })
}

/** What the call's text is: its language, transcript and translation, and the buttons to do each again. */
@Composable
private fun TranscriptPanel(state: AppState, actions: AppActions, s: History.Session) {
    val p = LocalPalette.current
    val (lang, transcript, translation) = CallText.labels(s)
    val has = s.lines.any { it.original.isNotBlank() }
    val busy = state.redoing == s.id
    val free = state.redoing == null
    var open by remember(s.id) { mutableStateOf<String?>(null) }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(p.surface).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (label in listOf(lang, transcript, translation)) T(label, 15.sp, p.text, line = 20.sp)
        if (busy) T("⏳ ${state.redoWhat}", 15.sp, p.primary, FontWeight.Medium, line = 20.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn("Расшифровать", Modifier.weight(1f), icon = Icons.Transcribe, container = p.secondaryBox, content = p.onSecondaryBox,
                minHeight = 48.dp, size = 14.sp, enabled = free && s.recording != null, sidePadding = 8.dp) {
                open = if (open == "transcribe") null else "transcribe"
            }
            Btn("Перевести", Modifier.weight(1f), icon = Icons.Translate, container = p.secondaryBox, content = p.onSecondaryBox,
                minHeight = 48.dp, size = 14.sp, enabled = free && has, sidePadding = 8.dp) {
                open = if (open == "translate") null else "translate"
            }
        }
        if (open == "transcribe") Choices("На каком языке говорили?", listOf("auto" to "Определить само", "he" to "Иврит", "ru" to "Русский", "en" to "Английский"),
            if (s.transcript == "recording") s.lang else "") { open = null; actions.transcribeCall(s.id, it) }
        if (open == "translate") Choices("На какой язык?", listOf("ru" to "На русский"), s.target) {
            open = null; actions.translateCall(s.id, it)
        }
        // the other side's gender: «ты пришла», «вы» → «ты» (Igor 06.12); a pick translates the call again
        if (s.kind == "call" && has) Choices("Собеседник", listOf("m" to "Мужчина", "f" to "Женщина", "" to "Не знаю"), s.otherGender) {
            if (free) actions.setCallGender(s.id, it)
        }
    }
}

@Composable
private fun Choices(title: String, options: List<Pair<String, String>>, current: String, pick: (String) -> Unit) {
    val p = LocalPalette.current
    T(title, 13.sp, p.muted)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((key, label) in options) {
            val on = key == current
            Row(Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(10.dp))
                .background(if (on) p.primaryBox else p.bg).border(1.dp, p.outlineSoft, RoundedCornerShape(10.dp))
                .clickable(role = Role.Button) { pick(key) }
                .padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (on) Ico(Icons.Check, p.onPrimaryBox, 16.dp)
                T(label, 15.sp, if (on) p.onPrimaryBox else p.text, FontWeight.Medium)
            }
        }
    }
}

@Composable
private fun HistoryCard(l: History.Line, translation: String, draft: String?, showHebrew: Boolean, canPlay: Boolean, play: () -> Unit) {
    val p = LocalPalette.current
    val scale = LocalTextScale.current
    val me = l.side == "me"
    BoxCard(color = if (me) p.secondaryBox else p.surface) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Caps("${sideLabel(l.side)} · ${clock(l.at)}", if (me) p.onSecondaryBox else p.muted, Modifier.weight(1f))
            if (canPlay) Row(Modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button, onClick = play)
                .padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Ico(Icons.Speaker, p.primary, 16.dp)
                T("слушать", 12.sp, p.primary, FontWeight.Medium)
            }
        }
        if (l.lang != "he") Caps(langLabel(l.lang), if (me) p.onSecondaryBox else p.muted)
        val main = if (me) p.onSecondaryBox else p.text
        val second = if (me) p.onSecondaryBox else p.muted
        val original = l.original
        if (me && l.lang == "ru" && translation.isNotBlank()) {
            // my phrase through the app (0.24.4): what I said, and the Hebrew that went into the call
            T(original, (18 * scale).sp, main, line = (26 * scale).sp)
            Text(translation, Modifier.fillMaxWidth(), color = second, fontSize = (15 * scale).sp, lineHeight = (22 * scale).sp, style = HebrewStyle)
        } else if (translation.isNotBlank()) {
            T(translation, (18 * scale).sp, main, line = (26 * scale).sp)
            draft?.let { T("1B: $it", (14 * scale).sp, second, line = (20 * scale).sp) }
            if (original.isNotBlank() && (l.lang != "he" || showHebrew)) {
                if (l.lang == "he") Text(original, Modifier.fillMaxWidth(), color = second, fontSize = (15 * scale).sp, lineHeight = (22 * scale).sp, style = HebrewStyle)
                else T(original, (15 * scale).sp, second, line = (22 * scale).sp)
            }
        } else if (original.isNotBlank()) {
            if (l.lang == "he") Text(original, Modifier.fillMaxWidth(), color = main, fontSize = (18 * scale).sp, lineHeight = (26 * scale).sp, style = HebrewStyle)
            else T(original, (18 * scale).sp, main, line = (26 * scale).sp)
        }
    }
}

@Composable
private fun Player(state: AppState, actions: AppActions, s: History.Session) {
    val p = LocalPalette.current
    val total = s.seconds.toDouble().coerceAtLeast(1.0)
    val pos = if (state.playing == s.id || state.playPosition > 0) state.playPosition else 0.0
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(p.surface).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Lane("Собеседник", s.peaksOther, pos / total) { actions.play(s.id, it * total) }
        if (s.sides == "both") Lane("Я", s.peaksMe, pos / total) { actions.play(s.id, it * total) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            T(clock(pos), 13.sp, p.muted, modifier = Modifier.width(48.dp))
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(48.dp).clip(CircleShape).clickable(onClickLabel = "Назад на 10 секунд") { actions.seek(s.id, -10.0) }, contentAlignment = Alignment.Center) {
                    T("−10", 14.sp, p.text, FontWeight.Medium)
                }
                Spacer(Modifier.width(12.dp))
                Box(Modifier.size(56.dp).clip(CircleShape).background(p.primary).clickable { actions.play(s.id, null) }
                    .semantics { contentDescription = if (state.playing == s.id) "Пауза" else "Играть" }, contentAlignment = Alignment.Center) {
                    Ico(if (state.playing == s.id) Icons.Pause else Icons.Play, p.onPrimary, 26.dp)
                }
                Spacer(Modifier.width(12.dp))
                Box(Modifier.size(48.dp).clip(CircleShape).clickable(onClickLabel = "Вперёд на 10 секунд") { actions.seek(s.id, 10.0) }, contentAlignment = Alignment.Center) {
                    T("+10", 14.sp, p.text, FontWeight.Medium)
                }
            }
            T(clock(total), 13.sp, p.muted, modifier = Modifier.width(48.dp), align = androidx.compose.ui.text.style.TextAlign.Right)
        }
    }
}

/** One side's loudness as bars; the played part in the main colour, a line marks where playing is. Tap to listen from there. */
@Composable
private fun Lane(label: String, peaks: ByteArray, played: Double, seek: (Double) -> Unit) {
    val p = LocalPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Caps(label)
        Canvas(Modifier.fillMaxWidth().height(36.dp).pointerInput(peaks.size) {
            detectTapGestures { o -> seek((o.x / size.width).toDouble().coerceIn(0.0, 1.0)) }
        }.semantics { contentDescription = "$label: дорожка записи, нажми, чтобы слушать с этого места" }) {
            val bars = 60
            val w = size.width / bars
            for (i in 0 until bars) {
                val from = i * peaks.size / bars
                val to = maxOf(from + 1, (i + 1) * peaks.size / bars)
                val v = if (peaks.isEmpty()) 4 else (from until minOf(to, peaks.size)).maxOfOrNull { peaks[it].toInt() } ?: 0
                val h = maxOf(3f, size.height * v / 100f)
                val color = if (i.toDouble() / bars < played) p.primary else p.outline
                drawRoundRect(color, Offset(i * w + w * .2f, (size.height - h) / 2), Size(w * .6f, h), CornerRadius(w * .3f))
            }
            val x = (played * size.width).toFloat()
            drawLine(p.text, Offset(x, 0f), Offset(x, size.height), 2.dp.toPx())
        }
    }
}
