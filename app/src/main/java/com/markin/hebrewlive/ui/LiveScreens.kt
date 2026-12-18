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
import androidx.compose.foundation.layout.IntrinsicSize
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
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
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.markin.hebrewlive.CallText
import com.markin.hebrewlive.History
import com.markin.hebrewlive.MacLink
import kotlinx.coroutines.launch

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

/** How a card is drawn: FULL outside a call; on a call the LAST phrase big and the EARLIER ones small (16.12). */
enum class CardLook { FULL, LAST, EARLIER }

@Composable
fun LiveCard(card: CardUi, partial: String?, showHebrew: Boolean, now: Boolean, onLanguage: ((String) -> Unit)? = null, other: String? = null,
             look: CardLook = CardLook.FULL) {
    val p = LocalPalette.current
    val scale = LocalTextScale.current
    val open = card.open
    var choosing by remember(card.id) { mutableStateOf(false) }
    // a call (16.12): an earlier phrase is small, its Hebrew after a tap; the last one is big, with its Hebrew
    var hebrewShown by remember(card.id) { mutableStateOf(false) }
    val small = look == CardLook.EARLIER
    val tapForHebrew = small && card.lang == "he" && card.hebrew.isNotEmpty() && onLanguage == null
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(if (open) p.bg else p.surface)
        .then(if (open) Modifier.dashed(p.outline) else Modifier)
        .then(if (onLanguage != null) Modifier.clickable(onClickLabel = "Выбрать язык карточки") { choosing = !choosing } else Modifier)
        .then(if (tapForHebrew) Modifier.clickable(onClickLabel = if (hebrewShown) "Скрыть иврит" else "Показать иврит") { hebrewShown = !hebrewShown } else Modifier)
        .padding(horizontal = 16.dp, vertical = if (small) 10.dp else 14.dp),
        verticalArrangement = Arrangement.spacedBy(if (small) 4.dp else 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val tag = if (card.lang != "he") " · ${langLabel(card.lang)}" else ""
            Caps("${sideLabel(card.side, other)} · ${if (now) "сейчас" else clock(card.at)}$tag", modifier = Modifier.weight(1f))
            if (card.final && look != CardLook.FULL) {
                // a call names only the draft: one word fewer to read (16.12)
            } else if (card.final) {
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
        // a draft is as big as the other phrases and half as bright (17.12, Igor: «не делай для черновика гигантский шрифт»);
        // the «✎ черновик» word above it says which it is, not the colour alone
        val draft = !card.final && card.lang == "he"
        val (size, line) = when {
            look == CardLook.LAST && !draft -> 28 to 36
            look == CardLook.FULL -> 20 to 28
            else -> 17 to 24
        }
        if (ru.isNotEmpty()) T(ru, (size * scale).sp, if (draft || open) p.text.copy(alpha = .5f) else p.text,
            if (look == CardLook.LAST && !draft) FontWeight.Medium else FontWeight.Normal, line = (line * scale).sp)
        if (card.lang == "en") {
            // the English as heard, under its translation
            T(card.speech.joinToString(" ") { it.text }, (15 * scale).sp, p.muted, line = (22 * scale).sp)
        }
        // the Hebrew while its translation is not there yet, even with «показывать иврит» off (Igor 08.12: «иврит,
        // перевод в конце»)
        val hebrewNow = when (look) { CardLook.FULL -> showHebrew; CardLook.LAST -> true; CardLook.EARLIER -> hebrewShown }
        if (card.lang == "he" && (hebrewNow || waiting) && card.hebrew.isNotEmpty()) {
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
    val other = (s?.title ?: state.lastTitle).takeIf { call && it != "Звонок" && it != "Пробный звонок" }
    // Igor 16.12: the text scrolled by itself and could not be read back during a call. Scrolling up by hand stops
    // following the last phrase; «↓ К последней фразе», or scrolling down to the end, follows it again.
    var follow by remember { mutableStateOf(true) }
    val byHand = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y > 0f) follow = false
                return Offset.Zero
            }
        }
    }
    LaunchedEffect(list) {
        snapshotFlow { list.isScrollInProgress to list.canScrollForward }.collect { (moving, more) -> if (!moving && !more) follow = true }
    }
    val last = cards.size - 1 + if (s != null && MacLink.partial.isNotBlank()) 1 else 0
    val scope = rememberCoroutineScope()
    LaunchedEffect(follow, cards.size, cards.lastOrNull()?.russian, MacLink.partial.isBlank(), MacLink.partialRu.isBlank()) {
        if (follow && last >= 0) list.animateScrollToItem(last)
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
        val live = s?.kind == "call"
        // a call in progress: the Mac, the other side and the menu in one row of signs and words (16.12)
        if (live) CallStatusRow(state, actions) { go("menu") }
        if (call && !live) Row(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp).semantics(mergeDescendants = true) {},
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            T(if (ended) "звонок закончен · расшифровка в истории" else "расшифровка", 12.sp, p.muted)
        }
        if (s != null && s.kind != "call") FlowRow(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
        // 0.37.0: the Mac hears and translates; whether it is there is said first (a word and a sign, not a colour alone)
        if (s != null && !live) MacStatus(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp), compact = true)
        // on a call the Mac's plate is there only when something is wrong: big, a sign and words
        if (live && (MacLink.conn == MacLink.Conn.OFFLINE || MacLink.conn == MacLink.Conn.BUSY))
            MacStatus(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp))
        Box(Modifier.weight(1f).fillMaxWidth()) {
        LazyColumn(Modifier.fillMaxSize().nestedScroll(byHand), state = list, contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.Bottom)) {
            if (cards.isEmpty() && MacLink.partial.isBlank()) item {
                T(when {
                    s == null && !ended -> "В этот раз ничего не прозвучало."
                    s != null && MacLink.conn != MacLink.Conn.ONLINE -> "Перевод появится, когда Мак будет на связи."
                    call -> "Перевод появится, как только собеседник заговорит."
                    else -> "Перевод появится, как только кто-то заговорит."
                }, 16.sp, p.muted, line = 24.sp, modifier = Modifier.padding(vertical = 24.dp))
            }
            val drafting = s != null && MacLink.partial.isNotBlank()
            itemsIndexed(cards, key = { _, e -> "c${e.id}" }) { i, e ->
                val look = when {
                    !call -> CardLook.FULL
                    i == cards.lastIndex && !drafting -> CardLook.LAST
                    else -> CardLook.EARLIER
                }
                LiveCard(e, null, state.showHebrew, now = false, other = other, look = look)
            }
            // the Hebrew the Mac hears now, before its phrase is translated
            if (s != null && MacLink.partial.isNotBlank()) item(key = "partial") {
                if (call) CallDraft() else MacPartial(Modifier.fillMaxWidth().padding(horizontal = 4.dp), big = true)
            }
        }
        // an arrow and words, not a colour alone
        if (!follow && last >= 0) Btn("К последней фразе", Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp).shadow(6.dp, RoundedCornerShape(24.dp)),
            icon = Icons.Down, shape = RoundedCornerShape(24.dp), minHeight = 48.dp, size = 15.sp) {
            follow = true; scope.launch { list.animateScrollToItem(last) }
        }
        }
        // the «Перевёл на русский» line under a call is gone (10.12); a microphone session keeps its notes
        if (!call) state.note?.let { note ->
            Row(Modifier.fillMaxWidth().background(p.warn).padding(horizontal = 16.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Ico(Icons.Warning, p.onWarn, 18.dp)
                T(note, 14.sp, p.onWarn, line = 20.sp)
            }
        }
        when {
            ended -> AfterCall(state, actions, back)
            s?.kind == "call" -> CallControls(state, actions)
            else -> {
                val big = bigFont()
                FlowRow(Modifier.fillMaxWidth().background(p.bar).navigationBarsPadding().heightIn(min = 80.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                    itemVerticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp), maxItemsInEachRow = if (big) 1 else 3) {
                    if (s == null) Btn("Готово", Modifier.weight(1f), minHeight = 56.dp) { back() }
                    else {
                        // the Russian voice into headphones (17.12); the sign and the word say which
                        Btn(if (state.speakRu) "🔊 Озвучка" else "🔈 Без озвучки", Modifier.weight(1f), container = p.secondaryBox,
                            content = p.onSecondaryBox, shape = RoundedCornerShape(24.dp), minHeight = 48.dp, size = 14.sp) {
                            actions.setPref("speak_ru", (!state.speakRu).toString())
                        }
                        Btn(if (s.paused) "Продолжить" else "Пауза", Modifier.weight(1f), icon = if (s.paused) Icons.Play else Icons.Pause,
                            container = p.secondaryBox, content = p.onSecondaryBox, shape = RoundedCornerShape(24.dp), minHeight = 48.dp, size = 14.sp) { actions.togglePause() }
                        Btn("Закончить", Modifier.weight(1.4f), icon = Icons.Stop, container = p.primaryBox, content = p.onPrimaryBox, size = 15.sp) { actions.stopSession() }
                    }
                }
            }
        }
    }
}

/**
 * The call's buttons: my microphone 🎙️ (on, framed with ✓; off: 🔇; a long press says what it does), «🔢 Клавиши» (the
 * app's own keypad: the tones go straight into the call, no jump to the dialer, 17.12) and «📞 Завершить» (ends the call
 * here, 17.12). Each is a sign and a word, never a colour alone.
 */
@Composable
fun CallControls(state: AppState, actions: AppActions) {
    val p = LocalPalette.current
    state.tick   // drawn again after a tap
    var tip by remember { mutableStateOf<String?>(null) }
    var keypad by remember { mutableStateOf(false) }
    LaunchedEffect(tip) { if (tip != null) { kotlinx.coroutines.delay(1800); tip = null } }
    Column(Modifier.fillMaxWidth().background(p.bar).navigationBarsPadding().padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        tip?.let { t ->
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                T(t, 14.sp, p.bg, FontWeight.Medium, modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(p.text)
                    .padding(horizontal = 12.dp, vertical = 6.dp))
            }
        }
        state.note?.let { T(it, 14.sp, p.text, line = 20.sp) }
        if (keypad) Keypad { actions.press(it, fromApp = true) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val off = state.micOff
            Box(Modifier.width(76.dp).height(64.dp).clip(RoundedCornerShape(22.dp)).border(1.5.dp, p.outline, RoundedCornerShape(22.dp))) {
                Cell(if (off) "🔇" else "🎙️", !off, if (off) "Включить микрофон" else "Выключить микрофон", { tip = it }, role = Role.Switch,
                    said = if (off) "Микрофон выключен" else "Микрофон включён") { actions.micToggle() }
            }
            Row(Modifier.weight(1f).height(64.dp).clip(RoundedCornerShape(22.dp)).background(if (keypad) p.primaryBox else p.secondaryBox)
                .then(if (keypad) Modifier.border(2.dp, p.primary, RoundedCornerShape(22.dp)) else Modifier)
                .clickable(role = Role.Switch, onClickLabel = if (keypad) "Скрыть клавиши" else "Показать клавиши") { keypad = !keypad },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)) {
                T(if (keypad) "✕" else "🔢", 20.sp, if (keypad) p.onPrimaryBox else p.onSecondaryBox)
                T(if (keypad) "Скрыть" else "Клавиши", 16.sp, if (keypad) p.onPrimaryBox else p.onSecondaryBox, FontWeight.SemiBold, maxLines = 1)
            }
            Row(Modifier.weight(1f).height(64.dp).clip(RoundedCornerShape(22.dp)).background(END_CALL)
                .clickable(role = Role.Button, onClickLabel = "Завершить звонок") { actions.hangUp() },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)) {
                T("📞", 20.sp)
                T("Завершить", 16.sp, Color.White, FontWeight.SemiBold, maxLines = 1)
            }
        }
    }
}

/** Dark red, white words: «Завершить» says itself; the colour only repeats it. */
private val END_CALL = Color(0xFFB3261E)

/** The app's own keypad, as a phone's: 1–9, *, 0, #, each with its letters. */
@Composable
private fun Keypad(press: (Char) -> Unit) {
    val p = LocalPalette.current
    val rows = listOf(listOf('1' to "", '2' to "ABC", '3' to "DEF"), listOf('4' to "GHI", '5' to "JKL", '6' to "MNO"),
        listOf('7' to "PQRS", '8' to "TUV", '9' to "WXYZ"), listOf('*' to "", '0' to "+", '#' to ""))
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (row in rows) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((d, letters) in row) Column(Modifier.weight(1f).height(56.dp).clip(RoundedCornerShape(16.dp)).background(p.surface)
                .border(1.dp, p.outlineSoft, RoundedCornerShape(16.dp))
                .clickable(role = Role.Button, onClickLabel = "Нажать $d") { press(d) }
                .semantics(mergeDescendants = true) { contentDescription = "Клавиша $d" },
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                T(d.toString(), 24.sp, p.text, FontWeight.Medium, line = 26.sp)
                if (letters.isNotEmpty()) T(letters, 10.sp, p.muted, line = 12.sp)
            }
        }
    }
}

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

/** After a call with nothing heard: one «✅ Готово»; a call with words opens its transcript by itself (17.12). */
@Composable
private fun AfterCall(state: AppState, actions: AppActions, back: () -> Unit) {
    val p = LocalPalette.current
    state.lastCall ?: return
    Column(Modifier.fillMaxWidth().background(p.bar).navigationBarsPadding().padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        state.note?.let { T(it, 13.sp, p.muted, line = 18.sp) }
        Wide("✅", "Готово", Modifier.fillMaxWidth(), p.primaryBox, p.onPrimaryBox, framed = true) { state.lastCall = null; back() }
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

/**
 * The call's state in one row (16.12, Igor: the screen was «когнитивный ад»): the Mac «✓ Мак 14 мс», the other
 * side «👩 Женщина ▾» (a tap chooses) and «🔢 Меню 5» (a tap opens it). Each is a sign and a word, never a colour alone.
 */
@Composable
private fun CallStatusRow(state: AppState, actions: AppActions, openMenu: () -> Unit) {
    val p = LocalPalette.current
    val s = state.session
    // one row, whatever the count (Igor 16.12: «все пять кнопок должны быть в один ряд»): equal cells, the sign above its word
    // the phone's largest font would break the words of five cells: the row grows to 1.15 at most
    val d = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(d.density, d.fontScale.coerceAtMost(1.15f))) {
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        val cell = Modifier.weight(1f).fillMaxHeight()
        val (sign, word) = when (MacLink.conn) {
            MacLink.Conn.ONLINE -> "✓" to ("Мак" + (MacLink.rttMs?.let { " $it мс" } ?: ""))
            MacLink.Conn.CONNECTING -> "…" to "Мак: подключаюсь"
            MacLink.Conn.BUSY -> "⛔" to "Мак занят"
            MacLink.Conn.OFFLINE -> "✕" to "Мак недоступен"
            MacLink.Conn.OFF -> "○" to "Мак выкл."
        }
        Chip(sign, word, modifier = cell)
        var choosing by remember { mutableStateOf(false) }
        val genders = listOf(Triple("", "❔", "Авто"), Triple("f", "👩", "Женщина"), Triple("m", "👨", "Мужчина"))
        val now = genders.firstOrNull { it.first == MacLink.otherGender } ?: genders[0]
        // on auto (the default since 16.12) the sign shows whom the Mac hears, and the word says it is a guess
        val heard = MacLink.heardGender.takeIf { MacLink.otherGender.isEmpty() }
        val gSign = when (heard) { "f" -> "👩"; "m" -> "👨"; else -> now.second }
        val gWord = when (heard) { "f" -> "Авто: жен."; "m" -> "Авто: муж."; else -> now.third }
        val said = when (heard) { "f" -> "авто, слышу женщину"; "m" -> "авто, слышу мужчину"; else -> now.third.lowercase() }
        Box(cell) {
            Chip(gSign + "▾", gWord, said = "Собеседник: $said. Изменить", modifier = Modifier.fillMaxSize()) { choosing = true }
            DropdownMenu(choosing, { choosing = false }) {
                for ((value, sign2, word2) in genders) {
                    val on = value == MacLink.otherGender
                    DropdownMenuItem(text = { T((if (on) "✓ " else "    ") + sign2 + " " + word2, 17.sp, p.text, if (on) FontWeight.Bold else FontWeight.Normal) },
                        modifier = Modifier.semantics {
                            contentDescription = "Собеседник: " + (if (value.isEmpty()) "определять по речи" else word2.lowercase()) + if (on) ", выбрано" else ""
                        },
                        onClick = { choosing = false; actions.setOtherGender(value) })
                }
            }
        }
        // the Russian voice: a tap turns it on or off (16.12); the sign and the word say which
        Chip(if (state.speakRu) "🔊" else "🔈", if (state.speakRu) "Озвучка" else "Без озвучки",
            said = if (state.speakRu) "Озвучка перевода включена. Выключить" else "Озвучка перевода выключена. Включить", modifier = cell) {
            actions.setPref("speak_ru", (!state.speakRu).toString())
        }
        if (state.menu.isNotEmpty()) Chip("🔢", "Меню ${state.menu.size}", said = "Меню: ${points(state.menu.size)}. Открыть", modifier = cell, onClick = openMenu)
    }
    }
}

/** One sign above its word in a frame; with [onClick] a button. */
@Composable
private fun Chip(sign: String, word: String, said: String? = null, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(10.dp)
    val fg = if (onClick != null) p.onSecondaryBox else p.text
    Column(modifier.heightIn(min = 48.dp).clip(shape)
        .background(if (onClick != null) p.secondaryBox else Color.Transparent).border(1.dp, p.outlineSoft, shape)
        .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
        .semantics(mergeDescendants = true) { if (said != null) contentDescription = said }
        .padding(horizontal = 2.dp, vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(1.dp, Alignment.CenterVertically)) {
        T(sign, 15.sp, fg, FontWeight.Bold, maxLines = 1)
        T(word, 12.sp, fg, FontWeight.Medium, line = 14.sp, align = androidx.compose.ui.text.style.TextAlign.Center, maxLines = 2)
    }
}

/** The phrase being said on a call: its draft Russian at the phrases' size, half as bright (17.12), «✎ черновик» in words,
 *  the Hebrew small under it. */
@Composable
private fun CallDraft() {
    val p = LocalPalette.current
    val scale = LocalTextScale.current
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(p.bg).dashed(p.outline).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Ico(Icons.Pencil, p.muted, 14.dp); Spacer(Modifier.width(4.dp))
            T("черновик", 12.sp, p.muted, FontWeight.Medium, spacing = .4.sp)
        }
        T(MacLink.partialRu.ifBlank { "…" }, (17 * scale).sp, p.text.copy(alpha = .5f), line = (24 * scale).sp)
        Text(MacLink.partial + " …", Modifier.fillMaxWidth(), color = p.muted, fontSize = (15 * scale).sp, lineHeight = (22 * scale).sp, style = HebrewStyle)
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
 * кружок поверх»): one tap opens the call's translation again; it can be dragged up and down.
 */
@Composable
fun ReturnBubble(state: AppState, onOpenApp: () -> Unit, onDrag: (Int) -> Unit) {
    HebrewLiveTheme(state.textSize) {
        val p = LocalPalette.current
        Box(Modifier.padding(8.dp).size(60.dp).shadow(6.dp, CircleShape).clip(CircleShape).background(p.primary)
            .border(2.dp, p.onPrimary, CircleShape)
            .pointerInput(Unit) { detectVerticalDragGestures { _, dy -> onDrag(dy.toInt()) } }
            .clickable(role = Role.Button, onClickLabel = "Вернуться к переводу", onClick = onOpenApp)
            .semantics { contentDescription = "Tirgum: вернуться к переводу звонка" }, contentAlignment = Alignment.Center) {
            Ico(Icons.Ears, p.onPrimary, 26.dp)
        }
    }
}

/**
 * The wide floating button over the dialer (0.53.0): «Ответить с Тиргум» while a call rings, «Перевести» during a call
 * without a translation. A tap does it; it can be dragged up and down.
 */
@Composable
fun OfferButton(state: AppState, offer: Offer, onPress: () -> Unit, onDrag: (Int) -> Unit) {
    HebrewLiveTheme(state.textSize) {
        val p = LocalPalette.current
        val text = if (offer == Offer.ANSWER) "Ответить с Тиргум" else "Перевести"
        Row(Modifier.padding(8.dp).shadow(8.dp, RoundedCornerShape(32.dp)).clip(RoundedCornerShape(32.dp)).background(p.primary)
            .border(2.dp, p.onPrimary, RoundedCornerShape(32.dp))
            .pointerInput(Unit) { detectVerticalDragGestures { _, dy -> onDrag(dy.toInt()) } }
            .clickable(role = Role.Button, onClickLabel = text, onClick = onPress)
            .semantics { contentDescription = if (offer == Offer.ANSWER) "Ответить на звонок с переводом Тиргум" else "Переводить этот звонок" }
            .padding(horizontal = 22.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Ico(Icons.Ears, p.onPrimary, 26.dp)
            T(text, 20.sp, p.onPrimary, FontWeight.Medium, 26.sp)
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
                    DropdownMenuItem(text = { Text("Удалить звонок", fontSize = 16.sp) }, onClick = { menuOpen = false; confirm = true })
                }
            }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            TranscriptPanel(s)
            state.note?.let { T(it, 14.sp, p.muted, line = 20.sp, modifier = Modifier.padding(horizontal = 16.dp)) }
            s.speed?.takeIf { !it.isEmpty }?.let { sp ->
                T("Скорость перевода: ${sp.line()}",
                    12.sp, p.muted, line = 17.sp, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            }
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val events = (s.lines.map { it.at to it as Any } + s.presses.map { it.at to it as Any }).sortedBy { it.first }
                if (events.isEmpty()) T("В этом звонке ничего не перевелось.", 16.sp, p.muted)
                for ((_, e) in events) when (e) {
                    is History.Line -> HistoryCard(e, CallText.translation(s, e), null, state.showHebrew)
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
        text = { Text("Удалится перевод этого звонка на телефоне. Вернуть его будет нельзя.") },
        confirmButton = { TextButton({ confirm = false; actions.deleteCall(id); back() }) { Text("Удалить") } },
        dismissButton = { TextButton({ confirm = false }) { Text("Оставить") } })
}

/** What the call's text is: its language, transcript and translation. */
@Composable
private fun TranscriptPanel(s: History.Session) {
    val p = LocalPalette.current
    val (lang, transcript, translation) = CallText.labels(s)
    Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(p.surface).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (label in listOf(lang, transcript, translation)) T(label, 15.sp, p.text, line = 20.sp)
    }
}

@Composable
private fun HistoryCard(l: History.Line, translation: String, draft: String?, showHebrew: Boolean) {
    val p = LocalPalette.current
    val scale = LocalTextScale.current
    val me = l.side == "me"
    BoxCard(color = if (me) p.secondaryBox else p.surface) {
        Caps("${sideLabel(l.side)} · ${clock(l.at)}", if (me) p.onSecondaryBox else p.muted)
        if (l.lang != "he") Caps(langLabel(l.lang), if (me) p.onSecondaryBox else p.muted)
        val main = if (me) p.onSecondaryBox else p.text
        val second = if (me) p.onSecondaryBox else p.muted
        val original = l.original
        if (translation.isNotBlank()) {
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

