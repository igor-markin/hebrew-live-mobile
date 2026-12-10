package com.markin.hebrewlive.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.ui.draw.alpha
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

/** «Я», «Рядом», or the other side: its name or number when the phone knows it (10.12), else «Собеседник». */
private fun sideLabel(side: String, other: String? = null) = when (side) {
    "me" -> "Я"
    "mic" -> "Рядом"
    else -> other ?: "Собеседник"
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
fun LiveCard(card: CardUi, partial: String?, showHebrew: Boolean, now: Boolean, onLanguage: ((String) -> Unit)? = null, other: String? = null) {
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
            Caps("${sideLabel(card.side, other)} · ${if (now) "сейчас" else clock(card.at)}$tag", modifier = Modifier.weight(1f))
            if (card.final) {
                Ico(Icons.Check, p.primary, 14.dp)
                Spacer(Modifier.width(4.dp))
                T("чистовик", 12.sp, p.primary, FontWeight.Medium, spacing = .4.sp)
            } else {
                // «перевожу» is «черновик» (Igor 10.12): the draft comes at once, the final pass replaces it
                Ico(Icons.Pencil, p.muted, 14.dp)
                Spacer(Modifier.width(4.dp))
                T("черновик", 12.sp, p.muted, FontWeight.Medium, spacing = .4.sp)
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
    // a call that just ended keeps its screen: its name, its cards and «💾 📤 ✅» (10.12)
    val ended = s == null && state.lastCall != null
    val call = s?.kind == "call" || ended
    val mine = if (call) state.mineLines.toList() else emptyList()
    val speaking = call && (state.say == "speaking" || state.say == "starting")
    val other = (s?.title ?: state.lastTitle).takeIf { call && it != "Звонок" && it != "Пробный звонок" }
    LaunchedEffect(cards.size, cards.lastOrNull()?.russian, state.partial, mine.size, state.minePartial) {
        val n = cards.size + mine.size + (if (speaking) 1 else 0)
        if (n > 0) list.animateScrollToItem(n - 1)
    }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        val title = s?.title ?: if (ended) state.lastTitle else "Перевод"
        val subtitle = when {
            ended -> null
            s == null -> "Перевод закончился. Он сохранён в истории"
            call -> null
            else -> "Слушаю микрофон · ${duration(state.elapsed)}"
        }
        Header(if (call) "$title · ${duration(state.elapsed)}" else title, subtitle, back = back, maxLines = if (call) 1 else 2) {
            IconBtn(Icons.Gear, "Настройки") { go("settings") }
        }
        // recording and transcription always go in a call (10.12): a dot and words, not a colour alone
        if (call) Row(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp).semantics(mergeDescendants = true) {},
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (!ended && s?.recording == true) Box(Modifier.size(9.dp).clip(CircleShape).background(p.text))
            T(when {
                ended -> "звонок закончен · запись и расшифровка в истории"
                s?.recording == true -> "запись и расшифровка"
                else -> "расшифровка"
            }, 12.sp, p.muted)
        }
        if (s != null && s.kind != "call") FlowRow(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (s.recording) Row(Modifier.heightIn(min = 32.dp).clip(RoundedCornerShape(8.dp)).background(p.warn).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(p.onWarn))
                T("Запись идёт", 14.sp, p.onWarn, FontWeight.Medium)
            }
            Row(Modifier.heightIn(min = 32.dp).clip(RoundedCornerShape(8.dp)).border(1.dp, p.outlineSoft, RoundedCornerShape(8.dp))
                .padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Ico(Icons.Mic, p.muted, 18.dp)
                T(when {
                    s.paused -> "Перевод на паузе"
                    s.input == null -> "Открываю микрофон…"
                    else -> "Слушаю микрофон"
                }, 14.sp, p.muted, FontWeight.Medium)
            }
        }
        // the other side's cards and my phrases, in time order (10.12: my phrases in the feed, not in a panel)
        val feed: List<Any> = (cards.map { it.at to it as Any } + mine.map { it.at to it as Any }).sortedBy { it.first }.map { it.second }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.Bottom)) {
            if (feed.isEmpty() && !speaking) item {
                T(if (s == null && !ended) "В этот раз ничего не прозвучало." else if (call) "Перевод появится, как только собеседник заговорит."
                else "Перевод появится, как только кто-то заговорит.", 16.sp, p.muted, line = 24.sp,
                    modifier = Modifier.padding(vertical = 24.dp))
            }
            items(feed, key = { if (it is CardUi) "c${it.id}" else "m${(it as MineUi).id}" }) { e ->
                if (e is CardUi) LiveCard(e, if (e === cards.lastOrNull()) state.partial else null, state.showHebrew, now = e.open,
                    onLanguage = if (s != null) { lang -> actions.setLanguage(e.id, lang) } else null, other = other)
                else MineCard(e as MineUi, english = actions.knob("lang") == "en")
            }
            if (speaking) item(key = "speaking") { SpeakingCard(state.minePartial) }
        }
        if (call) SayStrip(state)
        // the «Перевёл на русский» line under a call is gone (10.12); a microphone session keeps its notes
        if (!call) state.note?.let { note ->
            Row(Modifier.fillMaxWidth().background(p.warn).padding(horizontal = 16.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Ico(Icons.Warning, p.onWarn, 18.dp)
                T(note, 14.sp, p.onWarn, line = 20.sp)
            }
        }
        if (state.menu.isNotEmpty() && s?.kind == "call") MenuStrip(state) { go("menu") }
        when {
            ended -> AfterCall(state, actions, back)
            s?.kind == "call" -> CallControls(state, actions)
            else -> {
                val big = bigFont()
                FlowRow(Modifier.fillMaxWidth().background(p.bar).navigationBarsPadding().heightIn(min = 80.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                    itemVerticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp), maxItemsInEachRow = if (big) 1 else 2) {
                    if (s == null) Btn("Готово", Modifier.weight(1f), minHeight = 56.dp) { back() }
                    else {
                        Btn(if (s.paused) "Продолжить" else "Пауза", Modifier.weight(1f), icon = if (s.paused) Icons.Play else Icons.Pause,
                            container = p.secondaryBox, content = p.onSecondaryBox, shape = RoundedCornerShape(24.dp), minHeight = 48.dp, size = 14.sp) { actions.togglePause() }
                        Btn("Закончить", Modifier.weight(1.4f), icon = Icons.Stop, container = p.primaryBox, content = p.onPrimaryBox, size = 15.sp) { actions.stopSession() }
                    }
                }
            }
        }
    }
}

/** «Сказать» on: orange as the button (10.12); «Отправляю»: green. Each with its own word and icon too. */
private val SPEAKING = Color(0xFFFFB870)
private val ON_SPEAKING = Color(0xFF2B1700)
private val SENDING = Color(0xFF8FD9A0)
private val ON_SENDING = Color(0xFF00210B)

/** One phrase of mine that went or goes into the call: the Russian I said and the Hebrew (or English) the other side hears. */
@Composable
private fun MineCard(m: MineUi, english: Boolean) {
    val p = LocalPalette.current
    val scale = LocalTextScale.current
    val mark = when (m.status) {
        "сказано" -> if (english) "✓ ушло по-английски" else "✓ ушло на иврите"
        "говорю…" -> "⏳ озвучиваю"
        "перевожу…" -> "⏳ перевожу"
        else -> "⚠ не ушло: ${m.status.removePrefix("не сказано: ")}"
    }
    Column(Modifier.fillMaxWidth().padding(start = 36.dp).clip(RoundedCornerShape(16.dp)).background(p.secondaryBox)
        .padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Caps("Я · ${clock(m.at)}", p.onSecondaryBox, Modifier.weight(1f))
            T(mark, 12.sp, p.onSecondaryBox, FontWeight.Medium, maxLines = 1)
        }
        T(m.ru, (19 * scale).sp, p.onSecondaryBox, line = (26 * scale).sp)
        m.he?.let { he ->
            if (english) T(he, (15 * scale).sp, p.onSecondaryBox, line = (21 * scale).sp)
            else Text(he, Modifier.fillMaxWidth(), color = p.onSecondaryBox, fontSize = (15 * scale).sp, lineHeight = (21 * scale).sp, style = HebrewStyle)
        }
    }
}

/** What I say while «Сказать» is on, as the recognizer hears it. */
@Composable
private fun SpeakingCard(partial: String?) {
    val p = LocalPalette.current
    val scale = LocalTextScale.current
    Column(Modifier.fillMaxWidth().padding(start = 36.dp).clip(RoundedCornerShape(16.dp)).dashed(SPEAKING)
        .padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Caps("Я · говорю", p.muted, Modifier.weight(1f))
            T("● слушаю тебя", 12.sp, p.text, FontWeight.Medium)
        }
        T(partial?.let { "$it…" } ?: "…", (19 * scale).sp, p.text, line = (26 * scale).sp)
    }
}

/** The yellow line over the buttons while «Сказать» is on or its phrase goes out, and why a phrase did not go. */
@Composable
private fun SayStrip(state: AppState) {
    val p = LocalPalette.current
    val text = when (state.say) {
        "starting" -> "⏳ Включаю: звонок переходит в приложение, подожди секунду"
        "speaking" -> "🔉 Собеседник тихо · нажми «Сказать» ещё раз, когда договоришь"
        "sending" -> "🔉 ⏳ " + (if (state.minePartial == null && state.mineLines.lastOrNull()?.status == "говорю…") "Фраза звучит в звонке" else "Дослушиваю и перевожу") +
            " · громкость собеседника вернётся сама"
        "ending" -> "⏳ Возвращаю звук собеседника"
        else -> state.mineLine.ifEmpty { null }
    } ?: return
    Row(Modifier.fillMaxWidth().background(p.warn).padding(horizontal = 14.dp, vertical = 9.dp)) {
        T(text, 14.sp, p.onWarn, FontWeight.Medium, line = 20.sp)
    }
}

/**
 * The call's buttons (10.12, Igor's mockup «дизайн ок»): a grid of five columns. The first row is emoji only, a long
 * press shows what each does: the other side's language 🇮🇱|🇬🇧 and gender 👩|👨, each pair one group, and my microphone
 * 🎙️ (on, framed with ✓; off: 🔇). The chosen one has a frame and a ✓, the other is dimmed: not a colour alone. The second
 * row: «🗣️ Сказать» over three columns, «🔢 Звонилка» over two.
 */
@Composable
fun CallControls(state: AppState, actions: AppActions) {
    val p = LocalPalette.current
    state.tick   // drawn again after a tap
    var tip by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(tip) { if (tip != null) { kotlinx.coroutines.delay(1800); tip = null } }
    val lang = actions.knob("lang").ifEmpty { "he" }
    val man = actions.knob("other") == "m"
    Column(Modifier.fillMaxWidth().background(p.bar).navigationBarsPadding().padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        tip?.let { t ->
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                T(t, 14.sp, p.bg, FontWeight.Medium, modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(p.text)
                    .padding(horizontal = 12.dp, vertical = 6.dp))
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Group(Modifier.weight(2f)) {
                Cell("🇮🇱", lang == "he", "Собеседник говорит на иврите", { tip = it }) { actions.setKnob("lang", "he") }
                Cell("🇬🇧", lang == "en", "Собеседник говорит по-английски", { tip = it }) { actions.setKnob("lang", "en") }
            }
            Group(Modifier.weight(2f)) {
                Cell("👩", !man, "Собеседник — женщина", { tip = it }) { actions.setKnob("other", "f") }
                Cell("👨", man, "Собеседник — мужчина", { tip = it }) { actions.setKnob("other", "m") }
            }
            val off = state.micOff
            Box(Modifier.weight(1f).height(60.dp).clip(RoundedCornerShape(20.dp)).border(1.5.dp, p.outline, RoundedCornerShape(20.dp))) {
                Cell(if (off) "🔇" else "🎙️", !off, if (off) "Включить микрофон" else "Выключить микрофон", { tip = it }, role = Role.Switch,
                    said = if (off) "Микрофон выключен" else "Микрофон включён") { actions.micToggle() }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SayButton(state, actions, Modifier.weight(3f))
            // a sim call has no dialer and no other side to hang up: it ends here (10.12, Igor: «невозможно остановить
            // пробный звонок» — the new screen had lost the sim's «Закончить»)
            val sim = state.session?.sim == true
            Row(Modifier.weight(2f).height(68.dp).clip(RoundedCornerShape(22.dp)).background(p.secondaryBox)
                .clickable(role = Role.Button, onClickLabel = if (sim) "Закончить пробный звонок" else "Открыть звонилку") {
                    if (sim) actions.stopSession() else actions.toDialer()
                },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                T(if (sim) "⏹️" else "🔢", 22.sp)
                T(if (sim) "Закончить" else "Звонилка", 17.sp, p.onSecondaryBox, FontWeight.SemiBold, maxLines = 1)
            }
        }
    }
}

/** Two cells side by side in one frame: one choice of two. */
@Composable
private fun Group(modifier: Modifier, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    val p = LocalPalette.current
    Row(modifier.height(60.dp).clip(RoundedCornerShape(20.dp)).background(p.surfaceHigh).border(1.5.dp, p.outline, RoundedCornerShape(20.dp))
        .padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), content = content)
}

/** One emoji button: chosen (frame, ✓) or dimmed; a long press shows `hint`. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun androidx.compose.foundation.layout.RowScope.Cell(emoji: String, on: Boolean, hint: String, showTip: (String) -> Unit,
                                                            role: Role = Role.RadioButton, said: String? = null, onClick: () -> Unit) =
    CellBox(Modifier.weight(1f), emoji, on, hint, showTip, role, said, onClick)

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun androidx.compose.foundation.layout.BoxScope.Cell(emoji: String, on: Boolean, hint: String, showTip: (String) -> Unit,
                                                            role: Role = Role.RadioButton, said: String? = null, onClick: () -> Unit) =
    CellBox(Modifier.fillMaxSize(), emoji, on, hint, showTip, role, said, onClick)

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun CellBox(modifier: Modifier, emoji: String, on: Boolean, hint: String, showTip: (String) -> Unit, role: Role, said: String?,
                    onClick: () -> Unit) {
    val p = LocalPalette.current
    Box(modifier.fillMaxHeight().clip(RoundedCornerShape(16.dp)).background(if (on) p.primaryBox else Color.Transparent)
        .then(if (on) Modifier.border(2.5.dp, p.primary, RoundedCornerShape(16.dp)) else Modifier)
        .combinedClickable(role = role, onClickLabel = hint, onLongClick = { showTip(hint) }, onClick = onClick)
        .semantics { contentDescription = (said ?: hint) + if (on && said == null) ", выбрано" else "" },
        contentAlignment = Alignment.Center) {
        T(emoji, 26.sp, modifier = Modifier.alpha(if (on) 1f else .45f))
        if (on) T("✓", 12.sp, p.onPrimaryBox, FontWeight.ExtraBold, modifier = Modifier.align(Alignment.TopEnd).padding(top = 2.dp, end = 6.dp))
    }
}

/**
 * «Сказать» (10.12, Igor): a tap turns it on until the next tap, a hold until the release ([HOLD_TAP_MS]). Blue
 * «🗣️ Сказать», orange «🔴 Говорю» while on, green «⏳ Отправляю» while the last word and its speech go out; a press
 * then does nothing.
 */
@Composable
fun SayButton(state: AppState, actions: AppActions, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val current by androidx.compose.runtime.rememberUpdatedState(actions)
    // The gesture reads state.say itself, not a copy made at the last drawing: on 10.12 12:12 a 65 ms tap released
    // before the copy saw «starting», so the press was taken for a hold and ended at once.
    val now by androidx.compose.runtime.rememberUpdatedState(state)
    var latched by remember { mutableStateOf(false) }
    if (state.say == "idle" || state.say == "sending" || state.say == "ending") latched = false
    // leaving the screen while it is on ends the phrase, as a release would
    DisposableEffect(Unit) { onDispose { if (now.say == "speaking" || now.say == "starting") current.say(false) } }
    val (bg, fg, icon, label) = when (state.say) {
        "starting" -> listOf(SPEAKING, ON_SPEAKING, "⏳", "Включаю")
        "speaking" -> listOf(SPEAKING, ON_SPEAKING, "🔴", "Говорю")
        "sending", "ending" -> listOf(SENDING, ON_SENDING, "⏳", "Отправляю")
        else -> listOf(p.primaryBox, p.onPrimaryBox, "🗣️", "Сказать")
    }
    val on = state.say != "idle"
    Row(modifier.height(68.dp).clip(RoundedCornerShape(22.dp)).background(bg as Color)
        .border(if (on) 3.dp else 2.dp, if (on) Color.White else p.primary, RoundedCornerShape(22.dp))
        .semantics { contentDescription = when (state.say) {
            "idle" -> "Сказать: нажми или держи и говори"
            "speaking", "starting" -> "Говорю: нажми ещё раз или отпусти, когда договоришь"
            else -> "Отправляю фразу"
        } }
        .pointerInput(Unit) {
            detectTapGestures(onPress = {
                if (latched) {
                    // the second tap: the phrase ends on its release
                    tryAwaitRelease()
                    latched = false
                    current.say(false)
                    return@detectTapGestures
                }
                if (now.say != "idle") return@detectTapGestures
                val start = android.os.SystemClock.uptimeMillis()
                current.say(true)
                var released = false
                try { released = tryAwaitRelease() } finally {
                    if (released && android.os.SystemClock.uptimeMillis() - start < HOLD_TAP_MS && (now.say == "starting" || now.say == "speaking")) latched = true
                    else current.say(false)
                }
            })
        }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally)) {
        T(icon as String, 24.sp)
        T(label as String, 18.sp, fg as Color, FontWeight.SemiBold, maxLines = 1)
    }
}

/** Shorter than this, a press of «Сказать» is a tap: it stays on until the next tap. */
const val HOLD_TAP_MS = 400L

/** After the call (10.12): «💾 Сохранить» keeps its recording past «Хранить записи», «📤 Отправить» the share sheet, «✅ Готово». */
@Composable
private fun AfterCall(state: AppState, actions: AppActions, back: () -> Unit) {
    val p = LocalPalette.current
    val id = state.lastCall ?: return
    val kept = state.history.firstOrNull { it.id == id }?.kept == true
    Column(Modifier.fillMaxWidth().background(p.bar).navigationBarsPadding().padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        state.note?.let { T(it, 13.sp, p.muted, line = 18.sp) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Wide(if (kept) "✓" else "💾", if (kept) "Сохранено" else "Сохранить", Modifier.weight(1f), p.secondaryBox, p.onSecondaryBox) { actions.keepCall(id) }
            Wide("📤", "Отправить", Modifier.weight(1f), p.secondaryBox, p.onSecondaryBox) { actions.shareCall(id) }
            Wide("✅", "Готово", Modifier.weight(1f), p.primaryBox, p.onPrimaryBox, framed = true) { state.lastCall = null; back() }
        }
    }
}

@Composable
private fun Wide(icon: String, label: String, modifier: Modifier, bg: Color, fg: Color, framed: Boolean = false, onClick: () -> Unit) {
    val p = LocalPalette.current
    Row(modifier.height(60.dp).clip(RoundedCornerShape(30.dp)).background(bg)
        .then(if (framed) Modifier.border(2.dp, p.primary, RoundedCornerShape(30.dp)) else Modifier)
        .clickable(role = Role.Button, onClickLabel = label, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally)) {
        T(icon, 18.sp)
        T(label, 14.5.sp, fg, FontWeight.SemiBold, maxLines = 1)
    }
}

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

// ---------------------------------------------------------------- back from the dialer

/**
 * The round button over the dialer during a call (10.12, Igor: no floating panel, «из звонилки назад — маленький
 * кружок поверх»): one tap opens the call's translation again; it can be dragged up and down. «🔴» while «Сказать» is on.
 */
@Composable
fun ReturnBubble(state: AppState, onOpenApp: () -> Unit, onDrag: (Int) -> Unit) {
    HebrewLiveTheme(state.textSize) {
        val p = LocalPalette.current
        Box(Modifier.padding(8.dp).size(60.dp).shadow(6.dp, CircleShape).clip(CircleShape).background(p.primary)
            .border(2.dp, p.onPrimary, CircleShape)
            .pointerInput(Unit) { detectVerticalDragGestures { _, dy -> onDrag(dy.toInt()) } }
            .clickable(role = Role.Button, onClickLabel = "Вернуться к переводу", onClick = onOpenApp)
            .semantics { contentDescription = "Hebrew Live: вернуться к переводу звонка" }, contentAlignment = Alignment.Center) {
            Ico(Icons.Ears, p.onPrimary, 26.dp)
        }
    }
}

/** Set by the service: a chip on the panel presses its digit (the dialer is in front, so the key goes there). */
var pressFromOverlay: ((Char) -> Unit)? = null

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
