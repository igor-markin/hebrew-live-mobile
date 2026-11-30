package com.markin.hebrewlive.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/**
 * The mockups' colours (28.11), light and dark. Igor tells colours apart badly: meaning is blue and yellow only,
 * yellow only as a background under dark text, and every colour has a word or an icon beside it. Every pair here
 * was measured: text 4.5:1 or more, icons and switches 3:1 or more (SI 5568 = WCAG 2.0 AA, 2.1 for non-text).
 */
@Immutable
data class Palette(
    val bg: Color,
    val surface: Color,
    val bar: Color,
    val surfaceHigh: Color,
    val text: Color,
    val muted: Color,
    val outline: Color,
    val outlineSoft: Color,
    val primary: Color,
    val onPrimary: Color,
    val primaryBox: Color,
    val onPrimaryBox: Color,
    val secondaryBox: Color,
    val onSecondaryBox: Color,
    val warn: Color = Color(0xFFFFE08A),
    val onWarn: Color = Color(0xFF241A00),
    /** Hebrew words the translation has not reached yet (with a dotted underline, not only a colour). */
    val unheard: Color,
    val scrim: Color,
    val dark: Boolean,
)

val LightPalette = Palette(
    bg = Color(0xFFF9F9FF), surface = Color(0xFFF3F3FA), bar = Color(0xFFEDEDF4), surfaceHigh = Color(0xFFE2E2E9),
    text = Color(0xFF1A1B20), muted = Color(0xFF44474F), outline = Color(0xFF74777F), outlineSoft = Color(0xFFC4C6D0),
    primary = Color(0xFF2F5DA8), onPrimary = Color(0xFFFFFFFF), primaryBox = Color(0xFFD8E2FF), onPrimaryBox = Color(0xFF001A41),
    secondaryBox = Color(0xFFDAE2F9), onSecondaryBox = Color(0xFF131C2B), unheard = Color(0xFF5D5F67),
    scrim = Color(0xFF4A4B50), dark = false,
)

val DarkPalette = Palette(
    bg = Color(0xFF111318), surface = Color(0xFF1D2024), bar = Color(0xFF1D2024), surfaceHigh = Color(0xFF33353A),
    text = Color(0xFFE2E2E9), muted = Color(0xFFC4C6D0), outline = Color(0xFF8E9099), outlineSoft = Color(0xFF44474F),
    primary = Color(0xFFADC6FF), onPrimary = Color(0xFF002E69), primaryBox = Color(0xFF284777), onPrimaryBox = Color(0xFFD8E2FF),
    secondaryBox = Color(0xFF3E4759), onSecondaryBox = Color(0xFFDAE2F9), unheard = Color(0xFFA9ABB4),
    scrim = Color(0xFF08090B), dark = true,
)

val LocalPalette = staticCompositionLocalOf { LightPalette }
/** Tests draw the dark theme with this; null: the phone's setting. */
val LocalForceDark = staticCompositionLocalOf<Boolean?> { null }
/** The live text's size: «Обычный» 0.9, «Крупный» 1 (the mockups), «Очень крупный» 1.2; the phone's font size comes on top. */
val LocalTextScale = staticCompositionLocalOf { 1f }

fun textScale(size: String) = when (size) {
    "normal" -> .9f
    "huge" -> 1.2f
    else -> 1f
}

@Composable
fun HebrewLiveTheme(textSize: String = "large", dark: Boolean = LocalForceDark.current ?: isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val p = if (dark) DarkPalette else LightPalette
    val scheme = if (dark) darkColorScheme(
        primary = p.primary, onPrimary = p.onPrimary, primaryContainer = p.primaryBox, onPrimaryContainer = p.onPrimaryBox,
        secondaryContainer = p.secondaryBox, onSecondaryContainer = p.onSecondaryBox, background = p.bg, onBackground = p.text,
        surface = p.bg, onSurface = p.text, surfaceVariant = p.surface, onSurfaceVariant = p.muted, outline = p.outline,
        outlineVariant = p.outlineSoft, surfaceContainer = p.surface, surfaceContainerHigh = p.surfaceHigh,
        surfaceContainerHighest = p.surfaceHigh,
    ) else lightColorScheme(
        primary = p.primary, onPrimary = p.onPrimary, primaryContainer = p.primaryBox, onPrimaryContainer = p.onPrimaryBox,
        secondaryContainer = p.secondaryBox, onSecondaryContainer = p.onSecondaryBox, background = p.bg, onBackground = p.text,
        surface = p.bg, onSurface = p.text, surfaceVariant = p.surface, onSurfaceVariant = p.muted, outline = p.outline,
        outlineVariant = p.outlineSoft, surfaceContainer = p.surface, surfaceContainerHigh = p.surfaceHigh,
        surfaceContainerHighest = p.surfaceHigh,
    )
    CompositionLocalProvider(LocalPalette provides p, LocalTextScale provides textScale(textSize)) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}

/** Line icons drawn from the mockups' SVG paths (24 × 24, stroke 2); `filled` for the solid ones. */
object Icons {
    private fun icon(name: String, vararg paths: String, filled: Boolean = false, width: Float = 2f): ImageVector {
        val b = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        for (d in paths) {
            val nodes = PathParser().parsePathString(d).toNodes()
            if (filled) b.addPath(nodes, fill = SolidColor(Color.Black))
            else b.addPath(nodes, stroke = SolidColor(Color.Black), strokeLineWidth = width, strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round)
        }
        return b.build()
    }

    val Back = icon("back", "M20 12H5", "M11 6l-6 6 6 6")
    val Check = icon("check", "M5 12l5 5L20 7", width = 2.5f)
    val Mic = icon("mic", "M12 3a3 3 0 0 1 3 3v6a3 3 0 0 1-6 0V6a3 3 0 0 1 3-3z", "M19 11a7 7 0 0 1-14 0M12 18v3")
    val Home = icon("home", "M3 11l9-7 9 7v9a1 1 0 0 1-1 1h-5v-6h-6v6H4a1 1 0 0 1-1-1z")
    val Clock = icon("clock", "M21 12a9 9 0 1 1-18 0a9 9 0 1 1 18 0z", "M12 7v5l3 2")
    val Gear = icon("gear", "M15 12a3 3 0 1 1-6 0a3 3 0 1 1 6 0z",
        "M12 2v3M12 19v3M4.9 4.9l2.1 2.1M17 17l2.1 2.1M2 12h3M19 12h3M4.9 19.1L7 17M17 7l2.1-2.1")
    val Close = icon("close", "M6 6l12 12M18 6L6 18")
    val Expand = icon("expand", "M15 3h6v6M9 21H3v-6M21 3l-7 7M3 21l7-7")
    val Minimize = icon("minimize", "M5 12h14")
    val Warning = icon("warning", "M12 9v4M12 17h.01", "M10.3 3.9L1.8 18a2 2 0 0 0 1.7 3h17a2 2 0 0 0 1.7-3L13.7 3.9a2 2 0 0 0-3.4 0z")
    val Download = icon("download", "M12 4v12M7 11l5 5 5-5M5 20h14", width = 2.5f)
    val Lock = icon("lock", "M7 11h10a2 2 0 0 1 2 2v6a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2v-6a2 2 0 0 1 2-2z", "M8 11V7a4 4 0 0 1 8 0v4")
    val Play = icon("play", "M8 5v14l11-7z", filled = true)
    val Pause = icon("pause", "M7 5h4v14H7zM13 5h4v14h-4z", filled = true)
    val Share = icon("share", "M4 12v7a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-7", "M16 6l-4-4-4 4", "M12 2v13")
    val More = icon("more", "M12 4a1.75 1.75 0 1 1 0 3.5a1.75 1.75 0 1 1 0-3.5z" +
        "M12 10.25a1.75 1.75 0 1 1 0 3.5a1.75 1.75 0 1 1 0-3.5zM12 16.5a1.75 1.75 0 1 1 0 3.5a1.75 1.75 0 1 1 0-3.5z", filled = true)
    val Dialpad = icon("dialpad", "M6 3.5a1.5 1.5 0 1 1 0 3a1.5 1.5 0 1 1 0-3zM12 3.5a1.5 1.5 0 1 1 0 3a1.5 1.5 0 1 1 0-3z" +
        "M18 3.5a1.5 1.5 0 1 1 0 3a1.5 1.5 0 1 1 0-3zM6 9.5a1.5 1.5 0 1 1 0 3a1.5 1.5 0 1 1 0-3zM12 9.5a1.5 1.5 0 1 1 0 3a1.5 1.5 0 1 1 0-3z" +
        "M18 9.5a1.5 1.5 0 1 1 0 3a1.5 1.5 0 1 1 0-3zM6 15.5a1.5 1.5 0 1 1 0 3a1.5 1.5 0 1 1 0-3zM12 15.5a1.5 1.5 0 1 1 0 3a1.5 1.5 0 1 1 0-3z" +
        "M18 15.5a1.5 1.5 0 1 1 0 3a1.5 1.5 0 1 1 0-3zM12 20.5a1.5 1.5 0 1 1 0 3a1.5 1.5 0 1 1 0-3z", filled = true)
    val Layers = icon("layers", "M12 3l9 5-9 5-9-5z", "M3 13l9 5 9-5")
    val Search = icon("search", "M11 4a7 7 0 1 1 0 14a7 7 0 1 1 0-14z", "M20 20l-4-4")
    val Ears = icon("ears", "M3 14v-2a9 9 0 0 1 18 0v2", "M3 14h3v6H3z", "M18 14h3v6h-3z")
    /** Sound bars: the recording made text. */
    val Transcribe = icon("transcribe", "M2 10v4M6 6v12M10 3v18M14 8v8M18 5v14M22 10v4")
    /** Two languages: a translation. */
    val Translate = icon("translate", "M5 8l6 6", "M4 14l6-6 2-3", "M2 5h12", "M7 2h1", "M22 22l-5-10-5 10", "M14 18h6")
    val Redo = icon("redo", "M20 11a8 8 0 1 0-2.3 5.7", "M20 4v7h-7")
    val Chevron = icon("chevron", "M9 6l6 6-6 6")
    val Trash = icon("trash", "M4 7h16M10 11v6M14 11v6", "M6 7l1 13h10l1-13", "M9 7V4h6v3")
    val Wave = icon("wave", "M4 12h2M9 12h2M14 12h2M19 12h1")
    val Stop = icon("stop", "M6 6h12v12H6z", filled = true)
    val Speaker = icon("speaker", "M11 5L6 9H3v6h3l5 4z", "M15.5 8.5a5 5 0 0 1 0 7")
    val CaretDown = icon("caret", "M6 9l6 6 6-6")
    val Phone = icon("phone", "M5 4h4l2 5-2.5 1.5a11 11 0 0 0 5 5L15 13l5 2v4a2 2 0 0 1-2 2A16 16 0 0 1 3 6a2 2 0 0 1 2-2")
    val Gauge = icon("gauge", "M3.5 18a10 10 0 1 1 17 0", "M12 14l4-5")
    val Doc = icon("doc", "M14 3H6a1 1 0 0 0-1 1v16a1 1 0 0 0 1 1h12a1 1 0 0 0 1-1V8z", "M14 3v5h5", "M9 13h6M9 17h6")
    val Pencil = icon("pencil", "M4 20h4L19 9l-4-4L4 16z", "M13.5 6.5l4 4")
}
