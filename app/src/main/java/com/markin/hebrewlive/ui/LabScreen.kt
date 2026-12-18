package com.markin.hebrewlive.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.markin.hebrewlive.SoundLab
import com.markin.hebrewlive.SoundLab.Src
import kotlin.math.roundToInt

private val GOOD = Color(0xFF2E7D32)
private val BAD = Color(0xFFB3261E)
private val WARN = Color(0xFF8A5A00)

/**
 * «Звуковая лаборатория» (T-737, 18.12): a microphone session through the Mac with every switch of the sound at hand,
 * live meters, the zipformer draft next to the final, presets and A/B probes. Each state is a word and a sign, never a
 * colour alone.
 */
@Composable
fun LabScreen(state: AppState, actions: AppActions, back: () -> Unit) {
    val p = LocalPalette.current
    val context = LocalContext.current
    val c = SoundLab.config
    val s = state.session
    val mine = s != null && s.kind != "call" && SoundLab.active
    fun set(n: SoundLab.Config) = SoundLab.update(n)
    var presetVer by remember { mutableIntStateOf(0) }
    var name by remember { mutableStateOf("") }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Header("Звуковая лаборатория", back = { if (mine) { actions.stopSession(); SoundLab.end() }; back() })
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            MacStatus(compact = true)
            when {
                mine -> Btn("■ Стоп", Modifier.fillMaxWidth(), minHeight = 52.dp, container = p.secondaryBox, content = p.onSecondaryBox) {
                    actions.stopSession(); SoundLab.end()
                }
                s == null -> Btn("▶ Слушать (микрофон → Мак)", Modifier.fillMaxWidth(), minHeight = 52.dp) {
                    SoundLab.begin(context); actions.startMic()
                }
                else -> Notice("Идёт другая сессия (${if (s.kind == "call") "звонок" else "микрофон"}): сначала остановите её.")
            }
            if (SoundLab.got.isNotBlank()) T(SoundLab.got, 14.sp, if (SoundLab.got.startsWith("✕")) BAD else p.muted, line = 20.sp)

            // ---- live ----
            SectionTitle("Сейчас")
            Meters(mine)
            Latency()
            DraftVsFinal()

            // ---- source ----
            SectionTitle("Источник звука")
            ChoiceRow("Микрофон", c.src.hint, c.src, Src.entries.map { it to it.title }) { set(c.copy(src = it)) }
            if (c.src == Src.CAMCORDER) {
                SwitchRow("Направленный", "в сторону задней камеры, если телефон даёт", c.direction) { set(c.copy(direction = it)) }
                SwitchRow("Зум", "узкое поле, как зум в видео", c.zoom) { set(c.copy(zoom = it)) }
            }
            if (c.src == Src.ARRAY_ALIGNED && SoundLab.lags.isNotBlank()) T("Задержки к микрофону 1: ${SoundLab.lags}", 14.sp, p.muted)

            // ---- phone ----
            SectionTitle("Обработка на телефоне")
            SwitchRow("Шумодав Android", "NoiseSuppressor", c.ns) { set(c.copy(ns = it)) }
            SwitchRow("Автогромкость Android", "AutomaticGainControl", c.agc) { set(c.copy(agc = it)) }
            SwitchRow("Усиление", "с ограничителем, громкое не искажается", c.gain) { set(c.copy(gain = it)) }
            if (c.gain) LabSlider("Усиление", "+${c.gainDb} дБ", c.gainDb.toFloat(), 0f..30f, 29) { set(c.copy(gainDb = it.roundToInt())) }

            // ---- Mac ----
            SectionTitle("Обработка на Маке (сразу, на лету)")
            SwitchRow("RNNoise", "шумодав, +30 мс", c.rnnoise) { set(c.copy(rnnoise = it)) }
            SwitchRow("DeepFilterNet3", "сильный шумодав, +60 мс; первые секунды грузится", c.dfn) { set(c.copy(dfn = it)) }
            SwitchRow("Подавление эха", "убирает озвучку перевода, если она попадает в микрофон", c.aec) { set(c.copy(aec = it)) }
            val mac = SoundLab.mac
            LabSlider("Пауза конца фразы", c.pause?.let { "%.1f с".format(it) } ?: ("как на Маке" + (mac?.optDouble("pause")?.takeIf { !it.isNaN() }?.let { " (%.1f с)".format(it) } ?: "")),
                (c.pause ?: mac?.optDouble("pause")?.takeIf { !it.isNaN() } ?: 0.8).toFloat(), 0.2f..3.0f, 27) {
                set(c.copy(pause = (it * 10).roundToInt() / 10.0))
            }
            LabSlider("Склейка фраз через паузу", c.join?.let { "до %.2f с".format(it) } ?: ("как на Маке" + (mac?.optDouble("join")?.takeIf { !it.isNaN() }?.let { " (%.2f с)".format(it) } ?: "")),
                (c.join ?: mac?.optDouble("join")?.takeIf { !it.isNaN() } ?: 2.0).toFloat(), 0f..4f, 15) {
                set(c.copy(join = (it * 4).roundToInt() / 4.0))
            }
            if (c.pause != null || c.join != null) T("Пауза и склейка меняются только для этой сессии; новая сессия начнёт с настроек Мака.", 13.sp, p.muted, line = 18.sp)

            // ---- presets and probes ----
            SectionTitle("Пресеты и пробы")
            OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { T("Название (пусто — по настройкам)", 12.sp, p.muted) })
            T("Сейчас: ${c.tag()}", 12.sp, p.muted)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Btn("★ Запомнить пресет", Modifier.weight(1f), minHeight = 48.dp, container = p.primaryBox, content = p.onPrimaryBox) {
                    SoundLab.savePreset(context, name); presetVer++
                }
                Btn(SoundLab.recording?.let { "● Пишу…" } ?: "● Проба 10 с", Modifier.weight(1f), minHeight = 48.dp,
                    enabled = mine && SoundLab.recording == null) {
                    SoundLab.startProbe(name.trim().ifEmpty { "" }.let { if (it.isEmpty()) c.tag() else "$it--${c.tag()}" })
                }
            }
            if (SoundLab.recording != null) T("● Запись пробы: ${SoundLab.recording} (телефон и Мак)", 14.sp, BAD, FontWeight.Medium)
            else if (SoundLab.lastProbe.isNotBlank()) T("✓ Сохранено: ${SoundLab.lastProbe} и такая же «-mac» на Маке", 13.sp, GOOD)
            val list = remember(presetVer) { SoundLab.presets(context) }
            for ((n, cfg) in list) Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(p.surface).padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) {
                    T((if (cfg == c) "✓ " else "") + n, 15.sp, weight = FontWeight.Medium)
                    T(cfg.tag(), 12.sp, p.muted)
                }
                Btn("Взять", minHeight = 40.dp, sidePadding = 12.dp, size = 14.sp) { set(cfg); name = n }
                Btn("Удалить", minHeight = 40.dp, sidePadding = 12.dp, size = 14.sp, container = p.surfaceHigh, content = p.text) {
                    SoundLab.deletePreset(context, n); presetVer++
                }
            }
            Box(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun LabSlider(title: String, value: String, v: Float, range: ClosedFloatingPointRange<Float>, steps: Int, onChange: (Float) -> Unit) {
    val p = LocalPalette.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Row { T(title, 16.sp, modifier = Modifier.weight(1f)); T(value, 16.sp, weight = FontWeight.Medium) }
        Slider(v.coerceIn(range), onChange, Modifier.semantics { contentDescription = "$title: $value" }, valueRange = range, steps = steps,
            colors = SliderDefaults.colors(thumbColor = p.primary, activeTrackColor = p.primary, inactiveTrackColor = p.surfaceHigh))
    }
}

/** The phone's raw input and the Mac's audio after processing: level, peak, overload — a bar, a number and a word. */
@Composable
private fun Meters(on: Boolean) {
    val p = LocalPalette.current
    if (!on) { T("Нажмите «Слушать»: появятся уровень, перегруз, черновик и финал.", 14.sp, p.muted); return }
    Bar("Телефон, до усиления", SoundLab.levelDb, SoundLab.peakDb, SoundLab.clipPct)
    val m = SoundLab.mac
    if (m != null) {
        Bar("Мак, после обработки", m.optDouble("level_db"), m.optDouble("peak_db"), m.optDouble("clip_pct"))
        val dfn = m.optString("dfn").takeIf { it.isNotBlank() && it != "null" }
        T("Обработка на Маке: ${m.optDouble("proc_ms")} мс на 100 мс звука" + (if (m.optDouble("proc_ms") > 80) " ⚠ не успевает" else "") +
            (dfn?.let { " · DFN: ${if (it == "loading") "загружается" else it}" } ?: ""), 13.sp, if (m.optDouble("proc_ms") > 80) BAD else p.muted)
    } else T("Мак ещё не прислал уровень.", 13.sp, p.muted)
}

@Composable
private fun Bar(title: String, level: Double, peak: Double, clip: Double) {
    val p = LocalPalette.current
    val (word, color) = when {
        clip > 0.05 || peak > -0.1 -> "⛔ перегруз" to BAD     // the gain's limiter stops at 0.97 (-0.26 dB): that is not overload
        level < -50 -> "▿ тихо" to WARN
        level > -12 -> "▵ громко" to WARN
        else -> "✓ норма" to GOOD
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row { T(title, 13.sp, p.muted, modifier = Modifier.weight(1f)); T(word, 13.sp, color, FontWeight.Bold) }
        val frac = ((level + 70) / 70).coerceIn(0.0, 1.0).toFloat()
        Box(Modifier.fillMaxWidth().height(12.dp).clip(RoundedCornerShape(6.dp)).background(p.surfaceHigh)) {
            Box(Modifier.fillMaxWidth(frac).height(12.dp).background(color))
        }
        T("уровень ${level.roundToInt()} дБ · пик ${peak.roundToInt()} дБ · перегруз ${"%.2f".format(clip)} %", 13.sp, p.muted)
    }
}

/** Seconds from the last word reaching the Mac to its text: the zipformer draft and the final. */
@Composable
private fun Latency() {
    val p = LocalPalette.current
    val rows = SoundLab.rows
    fun med(xs: List<Double>) = xs.sorted().let { if (it.isEmpty()) null else it[it.size / 2] }
    val d = med(rows.takeLast(10).mapNotNull { it.draftLag }); val f = med(rows.takeLast(10).mapNotNull { it.finalLag })
    if (d == null && f == null) return
    T("Задержка до текста (медиана 10 фраз): черновик ${d?.let { "%.2f с".format(it) } ?: "—"} · финал ${f?.let { "%.2f с".format(it) } ?: "—"}",
        14.sp, p.text, FontWeight.Medium)
}

/** The last phrases: the zipformer draft and the final next to each other; a changed final says so. */
@Composable
private fun DraftVsFinal() {
    val p = LocalPalette.current
    for (r in SoundLab.rows.takeLast(6).asReversed()) Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(p.surface).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f)) {
                T("✎ zipformer" + (r.draftLag?.let { " · %.2f с".format(it) } ?: ""), 12.sp, p.muted, FontWeight.Medium)
                T(r.draft.ifBlank { "—" }, 15.sp, p.muted)
            }
            Column(Modifier.weight(1f)) {
                val same = r.final.isNotBlank() && r.final == r.draft
                T((if (r.whisper) "✓ Whisper" else "✓ финал") + (r.finalLag?.let { " · %.2f с".format(it) } ?: "") +
                    (if (r.final.isNotBlank() && r.draft.isNotBlank()) if (same) " · = черновик" else " · ≠ исправлен" else ""),
                    12.sp, p.muted, FontWeight.Medium)
                T(r.final.ifBlank { "…" }, 15.sp)
            }
        }
        if (r.ru.isNotBlank()) T(r.ru, 17.sp, weight = FontWeight.Medium)
    }
}
