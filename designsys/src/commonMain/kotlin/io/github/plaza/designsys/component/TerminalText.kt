package io.github.plaza.designsys.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextGeometricTransform
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import io.github.plaza.core.TerminalColumns
import io.github.plaza.core.ansi.AnsiSpan
import kotlin.math.abs

/**
 * The ground a terminal block is drawn on, in both themes.
 *
 * One Dark's background, which is where [rememberTerminalText]'s palette came from too. ANSI has no
 * way to say "and my background is light", so a script that writes white on green assumes a dark
 * ground; put the same escape on a light surface and the white disappears.
 */
val TerminalGround = Color(0xFF282C34)

/**
 * The default ink on [TerminalGround] — One Dark's foreground, the same colour [FOREGROUND]'s
 * unstyled runs fall back to.
 *
 * A block drawn on the ground has to state it: `MaterialTheme.colorScheme.onSurface` is near-black
 * in a light theme, which on this ground is unreadable.
 */
val TerminalInk = Color(0xFFD7DAE0)

/**
 * Paints the colour runs an ANSI decoder recovered back onto the text and calibrates wide CJK /
 * symbol advances so columns stay aligned inside an ordinary `Text`.
 *
 * A card that reads a report's colours for their *meaning* — a red 高风险 becoming the theme's error
 * colour — is a different job, and belongs to the app that knows what the report says. This is the
 * other one: the output as posted, drawn with the palette a terminal would have used, on
 * [TerminalGround].
 *
 * Android's `FontFamily.Monospace` advances ASCII at ~0.60em while fallback CJK (`Noto Sans CJK`)
 * advances at ~1.00em — 1.67 cells instead of the 2 cells terminal tables pad for — and Braille /
 * box-drawing fallbacks are wider than 1 cell. Measuring `"0"`, `"中"`, Braille, and box-drawing
 * once per [FontFamily] and attaching scale-invariant `em` letter-spacing / `scaleX` spans keeps
 * columns aligned across pinch zoom without re-measuring per frame and preserves native `Text`
 * selection.
 */
@Composable
fun rememberTerminalText(
    text: String,
    spans: List<AnsiSpan>,
    style: TextStyle = TextStyle(fontFamily = FontFamily.Monospace),
): AnnotatedString {
    val adjustments = rememberTerminalCellAdjustments(style)
    return remember(text, spans, adjustments) {
        buildTerminalAnnotatedString(text, spans, adjustments)
    }
}

internal data class TerminalCellAdjustments(
    val wideStyle: SpanStyle?,
    val brailleStyle: SpanStyle?,
    val boxDrawingStyle: SpanStyle?,
) {
    val isNoOp: Boolean
        get() = wideStyle == null && brailleStyle == null && boxDrawingStyle == null
}

@Composable
private fun rememberTerminalCellAdjustments(style: TextStyle): TerminalCellAdjustments {
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val fontFamily = style.fontFamily ?: FontFamily.Monospace
    val measureSize = if (style.fontSize.isSp) style.fontSize else DEFAULT_MEASURE_SIZE_SP.sp
    return remember(fontFamily, measureSize, textMeasurer, density) {
        val refStyle =
            TextStyle(
                fontFamily = fontFamily,
                fontSize = measureSize,
                letterSpacing = 0.sp,
            )
        val emPx = with(density) { measureSize.toPx() }.coerceAtLeast(1f)
        val cellEm = measureAdvanceEm(textMeasurer, ZERO_SAMPLE, refStyle, emPx)
        if (cellEm <= 0f) {
            TerminalCellAdjustments(wideStyle = null, brailleStyle = null, boxDrawingStyle = null)
        } else {
            val wideEm = measureAdvanceEm(textMeasurer, WIDE_SAMPLE, refStyle, emPx)
            val brailleEm = measureAdvanceEm(textMeasurer, BRAILLE_SAMPLE, refStyle, emPx)
            val boxEm = measureAdvanceEm(textMeasurer, BOX_DRAWING_SAMPLE, refStyle, emPx)
            TerminalCellAdjustments(
                wideStyle = cellStyleFor(actualEm = wideEm, targetEm = cellEm * 2f),
                brailleStyle = cellStyleFor(actualEm = brailleEm, targetEm = cellEm),
                boxDrawingStyle = cellStyleFor(actualEm = boxEm, targetEm = cellEm),
            )
        }
    }
}

private fun measureAdvanceEm(
    textMeasurer: TextMeasurer,
    sample: String,
    style: TextStyle,
    emPx: Float,
): Float {
    val result = textMeasurer.measure(sample, style, softWrap = false, maxLines = 1)
    val widthPx = (result.getLineRight(0) - result.getLineLeft(0)).coerceAtLeast(0f)
    return widthPx / sample.length / emPx
}

/**
 * Returns a scale-invariant [SpanStyle] that brings a character whose natural advance is [actualEm]
 * to [targetEm]: positive `letterSpacing` in `em` when narrower than its cell budget, or horizontal
 * `scaleX` when wider so adjacent glyphs do not overlap.
 */
internal fun cellStyleFor(
    actualEm: Float,
    targetEm: Float,
): SpanStyle? {
    if (actualEm <= 0f || targetEm <= 0f) return null
    val deltaEm = targetEm - actualEm
    return when {
        abs(deltaEm) <= CELL_ADJUST_EPSILON_EM -> null
        deltaEm > 0f -> SpanStyle(letterSpacing = deltaEm.em)
        else -> SpanStyle(textGeometricTransform = TextGeometricTransform(scaleX = targetEm / actualEm))
    }
}

internal fun buildTerminalAnnotatedString(
    text: String,
    spans: List<AnsiSpan>,
    adjustments: TerminalCellAdjustments,
): AnnotatedString {
    if (spans.isEmpty() && adjustments.isNoOp) return AnnotatedString(text)
    val runs = spans.joinBackgroundPadding(text)
    return buildAnnotatedString {
        append(text)
        runs.forEach { span ->
            val fill = BACKGROUND.getOrElse(span.bg ?: -1) { Color.Unspecified }
            addStyle(
                SpanStyle(
                    color = inkFor(span.fg, fill),
                    background = fill,
                    fontWeight = if (span.bold) FontWeight.Bold else null,
                    textDecoration = if (span.underline) TextDecoration.Underline else null,
                ),
                start = span.start,
                end = span.end,
            )
        }
        if (!adjustments.isNoOp) {
            appendCellAdjustmentSpans(text, runs, adjustments)
        }
    }
}

// Reports can reset SGR after the last glyph and reapply just the background for padding.
// Keep the spaces in the same Text run to avoid a seam, but never extend an underline.
private fun List<AnsiSpan>.joinBackgroundPadding(text: String): List<AnsiSpan> {
    if (size < 2) return this
    return buildList<AnsiSpan>(size) {
        for (span in this@joinBackgroundPadding) {
            val previous = lastOrNull()
            if (
                previous != null && previous.end == span.start &&
                span.bg != null && span.bg == previous.bg &&
                !previous.underline && !span.underline &&
                (span.start until span.end).all { text[it] == ' ' }
            ) {
                this[lastIndex] = previous.copy(end = span.end)
            } else {
                add(span)
            }
        }
    }
}

// Android paints a separate background rectangle at each letter-spacing change. Give a
// single-line ANSI fill one spacing value so Text paints it in one pass. Share the wide
// glyphs' extra advance with spaces, Latin text and box drawing in the same fill.
private fun AnsiSpan.backgroundSpacing(
    text: String,
    wideStyle: SpanStyle?,
): SpanStyle? {
    if (bg == null || wideStyle == null || !wideStyle.letterSpacing.isEm) return null
    var wide = 0
    var count = 0
    var index = start
    while (index < end) {
        val cp = TerminalColumns.codePointAt(text, index)
        when {
            TerminalColumns.cellsOf(cp) == 2 -> wide++
            cp in 0x20..0x7E || cp in 0xA0..0xFF || cp in BOX_DRAWING_START..BOX_DRAWING_END -> Unit
            else -> return null
        }
        count++
        index += TerminalColumns.charCount(cp)
    }
    if (wide == 0 || wide == count) return null
    val correction = wideStyle.letterSpacing.value * wide
    return wideStyle.copy(letterSpacing = (correction / count).em)
}

private fun AnnotatedString.Builder.appendCellAdjustmentSpans(
    text: String,
    spans: List<AnsiSpan>,
    adjustments: TerminalCellAdjustments,
) {
    var runStart = 0
    var runStyle: SpanStyle? = null
    var index = 0
    var nextSpan = 0

    while (index < text.length) {
        val span = spans.getOrNull(nextSpan)
        if (span != null && span.start == index) {
            nextSpan++
            val spacing = span.backgroundSpacing(text, adjustments.wideStyle)
            if (spacing != null) {
                runStyle?.let { addStyle(it, runStart, index) }
                runStyle = null
                addStyle(spacing, index, span.end)
                index = span.end
                continue
            }
        }
        val codePoint = TerminalColumns.codePointAt(text, index)
        val step = TerminalColumns.charCount(codePoint)
        val style =
            when {
                TerminalColumns.cellsOf(codePoint) == 2 -> adjustments.wideStyle
                codePoint in BRAILLE_START..BRAILLE_END -> adjustments.brailleStyle
                codePoint in BOX_DRAWING_START..BLOCK_ELEMENTS_END -> adjustments.boxDrawingStyle
                else -> null
            }
        if (style != runStyle) {
            runStyle?.let { addStyle(it, runStart, index) }
            runStyle = style
            runStart = index
        }
        index += step
    }
    runStyle?.let { addStyle(it, runStart, index) }
}

private const val DEFAULT_MEASURE_SIZE_SP = 12f
private const val CELL_ADJUST_EPSILON_EM = 0.01f
private const val ZERO_SAMPLE = "0000000000"
private const val WIDE_SAMPLE = "\u4E2D\u4E2D\u4E2D\u4E2D\u4E2D\u4E2D\u4E2D\u4E2D\u4E2D\u4E2D"
private const val BRAILLE_SAMPLE = "\u28FF\u28FF\u28FF\u28FF\u28FF\u28FF\u28FF\u28FF\u28FF\u28FF"
private const val BOX_DRAWING_SAMPLE = "\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500"
private const val BRAILLE_START = 0x2800
private const val BRAILLE_END = 0x28FF
private const val BOX_DRAWING_START = 0x2500
private const val BOX_DRAWING_END = 0x257F
private const val BLOCK_ELEMENTS_END = 0x259F

/**
 * The colour a run is drawn in, decided against the fill it sits on rather than looked up on its own.
 *
 * [FOREGROUND] and [BACKGROUND] each solve for the case they were written for, and the two answers
 * contradict each other where the scripts put them together. `hardware.sh` heads its CPU, memory and
 * disk lines with `ESC[47m ESC[30m` — black on white, the inverse-video bar a terminal draws as the
 * loudest thing on the screen, and what the site shows as 白底黑字. Looked up separately that became
 * `#5C6370` on `#6C7380`: black lifted off a ground it was never going to sit on, white darkened for
 * an ink that was never going to be light. 1.27:1, which is not a bar, it is a smudge.
 *
 * So a light fill decides its own ink. It is only ever set to carry something dark — that is the
 * whole reason a script asks for one — and on it black means black again rather than the grey
 * [FOREGROUND] lifts it to. Dark fills keep their ink exactly as it was: they are read against the
 * ground, and that is the case [FOREGROUND] already answers.
 */
private fun inkFor(fg: Int?, fill: Color): Color {
    val onGround = FOREGROUND.getOrElse(fg ?: -1) { Color.Unspecified }
    if (!fill.isSpecified || fill.luminance() <= LIGHT_FILL) return onGround
    // Unset means the terminal's default ink, which is light, and would vanish here.
    if (fg == null || fg == BLACK || fg == BRIGHT_BLACK) return ChipInk
    return if (contrastOf(onGround, fill) >= MIN_INK_CONTRAST) onGround else ChipInk
}

/** WCAG's ratio, which is the only part of the standard that is a number rather than a judgement. */
private fun contrastOf(a: Color, b: Color): Float {
    val (hi, lo) = maxOf(a.luminance(), b.luminance()) to minOf(a.luminance(), b.luminance())
    return (hi + CONTRAST_OFFSET) / (lo + CONTRAST_OFFSET)
}

/** Ink for a light fill: the ground's own near-black, so a chip reads as ink on paper. */
private val ChipInk = Color(0xFF1B1F27)

private const val BLACK = 0
private const val BRIGHT_BLACK = 8
private const val LIGHT_FILL = 0.5f
private const val MIN_INK_CONTRAST = 4.5f
private const val CONTRAST_OFFSET = 0.05f

/**
 * The sixteen colours, as text on [TerminalGround].
 *
 * One Dark's palette, which is where the ground itself came from. Index 0 is grey rather than black:
 * a terminal's own black is its background, so `ESC[30m` drawn literally would be invisible, and the
 * scripts do use it — as the ink inside a coloured badge, where it survives here as a legible dark
 * grey.
 */
private val FOREGROUND = listOf(
    Color(0xFF5C6370),
    Color(0xFFE06C75),
    Color(0xFF98C379),
    Color(0xFFE5C07B),
    Color(0xFF61AFEF),
    Color(0xFFC678DD),
    Color(0xFF56B6C2),
    Color(0xFFABB2BF),
    Color(0xFF6B7280),
    Color(0xFFFF8A94),
    Color(0xFFB5DF9A),
    Color(0xFFF0D08C),
    Color(0xFF83CBFF),
    Color(0xFFDA9BF0),
    Color(0xFF6FD3DF),
    Color(0xFFD7DAE0),
)

/**
 * The same sixteen as a fill, darkened — except the two whites, which are not.
 *
 * A terminal palette is one set of colours used for both roles, which works on a CRT and not here:
 * the scripts write their verdict chips as white on colour, and Compose antialiases 12sp CJK against
 * whatever is behind it. `#E06C75` under `#ABB2BF` is two mid tones with nothing between them. These
 * are the same hues taken far enough down that the report's own foregrounds stay readable on them.
 *
 * White is the exception because it is the one fill a script never asks for in order to put light ink
 * on it. `ESC[47m` is how a report shouts — the bar across a CPU line, the header of a table — and
 * darkening it turns the shout into the same grey as everything else. It stays paper, and [inkFor]
 * gives it ink to match.
 */
private val BACKGROUND = listOf(
    Color(0xFF21252B),
    Color(0xFF8C2F38),
    Color(0xFF3E6B33),
    Color(0xFF7A5C15),
    Color(0xFF2A5C8A),
    Color(0xFF6B3080),
    Color(0xFF2A6570),
    Color(0xFFD7DAE0),
    Color(0xFF3A3F4B),
    Color(0xFFA33B45),
    Color(0xFF4C7F3E),
    Color(0xFF8F6D1A),
    Color(0xFF336FA3),
    Color(0xFF7E3A96),
    Color(0xFF337885),
    Color(0xFFF1F3F6),
)
