package io.github.plaza.designsys.component

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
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
import kotlin.math.roundToInt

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
 * Renders ANSI-coloured terminal output on [TerminalGround] with calibrated wide-glyph columns and
 * seamless background chips.
 *
 * Drawing ANSI background fills as one pixel-snapped rect per coalesced background run behind
 * [Text] avoids the 1px vertical seams Android's `BackgroundColorSpan` otherwise produces whenever
 * a `letterSpacing` or foreground span splits a coloured chip at a fractional pixel boundary during
 * zoom.
 */
@Composable
fun TerminalText(
    text: String,
    spans: List<AnsiSpan>,
    style: TextStyle,
    modifier: Modifier = Modifier,
    color: Color = TerminalInk,
    softWrap: Boolean = false,
    onTextLayout: ((TextLayoutResult) -> Unit)? = null,
) {
    val annotated = rememberTerminalText(text, spans, style = style, includeBackgrounds = false)
    val backgrounds = remember(spans) { coalesceBackgroundRuns(spans) }
    var layoutResult by remember(text) { mutableStateOf<TextLayoutResult?>(null) }

    Text(
        text = annotated,
        style = style,
        color = color,
        softWrap = softWrap,
        onTextLayout = { result ->
            layoutResult = result
            onTextLayout?.invoke(result)
        },
        modifier =
        modifier.drawBehind {
            val layout = layoutResult ?: return@drawBehind
            if (backgrounds.isEmpty() || layout.layoutInput.text.length != text.length) return@drawBehind
            drawTerminalBackgrounds(layout, text, backgrounds)
        },
    )
}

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
    includeBackgrounds: Boolean = true,
): AnnotatedString {
    val adjustments = rememberTerminalCellAdjustments(style)
    return remember(text, spans, adjustments, includeBackgrounds) {
        buildTerminalAnnotatedString(text, spans, adjustments, includeBackgrounds)
    }
}

internal data class TerminalBackgroundRun(
    val start: Int,
    val end: Int,
    val color: Color,
)

internal fun coalesceBackgroundRuns(spans: List<AnsiSpan>): List<TerminalBackgroundRun> {
    if (spans.isEmpty()) return emptyList()
    val runs = mutableListOf<TerminalBackgroundRun>()
    for (span in spans) {
        val fill = BACKGROUND.getOrElse(span.bg ?: -1) { Color.Unspecified }
        if (!fill.isSpecified || span.start >= span.end) continue
        val prev = runs.lastOrNull()
        if (prev != null && prev.end == span.start && prev.color == fill) {
            runs[runs.lastIndex] = prev.copy(end = span.end)
        } else {
            runs += TerminalBackgroundRun(start = span.start, end = span.end, color = fill)
        }
    }
    return runs
}

private fun DrawScope.drawTerminalBackgrounds(
    layout: TextLayoutResult,
    text: String,
    runs: List<TerminalBackgroundRun>,
) {
    val textLength = text.length
    if (textLength == 0) return
    for (run in runs) {
        val start = run.start.coerceIn(0, textLength - 1)
        val end = run.end.coerceIn(start, textLength)
        if (start >= end) continue
        val startLine = layout.getLineForOffset(start)
        val endLine = layout.getLineForOffset((end - 1).coerceAtLeast(start))
        for (line in startLine..endLine) {
            val lineStart = layout.getLineStart(line)
            val lineEnd = layout.getLineEnd(line, visibleEnd = false)
            val segStart = maxOf(start, lineStart)
            var segEnd = minOf(end, lineEnd)
            if (segEnd > segStart && text[segEnd - 1] == '\n') segEnd--
            if (segStart >= segEnd) continue

            val rawLeft = layout.getHorizontalPosition(segStart, usePrimaryDirection = true)
            val rawRight =
                if (segEnd >= lineEnd || (segEnd < textLength && text[segEnd] == '\n')) {
                    layout.getLineRight(line)
                } else {
                    layout.getHorizontalPosition(segEnd, usePrimaryDirection = true)
                }
            val left = rawLeft.roundToInt().toFloat()
            val right = rawRight.roundToInt().toFloat()
            val top = layout.getLineTop(line).roundToInt().toFloat()
            val bottom = layout.getLineBottom(line).roundToInt().toFloat()
            if (right > left && bottom > top) {
                drawRect(
                    color = run.color,
                    topLeft = Offset(left, top),
                    size = Size(right - left, bottom - top),
                )
            }
        }
    }
}

internal data class TerminalCellAdjustments(
    val wideStyle: SpanStyle?,
    val brailleStyle: SpanStyle?,
    val boxDrawingStyle: SpanStyle?,
    val wideLineStartStyle: SpanStyle? = null,
) {
    val isNoOp: Boolean
        get() =
            wideStyle == null &&
                brailleStyle == null &&
                boxDrawingStyle == null &&
                wideLineStartStyle == null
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
        val cellPx = measureAdvancePx(textMeasurer, ZERO_SAMPLE, refStyle)
        if (cellPx <= 0f) {
            TerminalCellAdjustments(wideStyle = null, brailleStyle = null, boxDrawingStyle = null)
        } else {
            val widePx = measureAdvancePx(textMeasurer, WIDE_SAMPLE, refStyle)
            val braillePx = measureAdvancePx(textMeasurer, BRAILLE_SAMPLE, refStyle)
            val boxPx = measureAdvancePx(textMeasurer, BOX_DRAWING_SAMPLE, refStyle)
            val spacingPxPerEm = measureLetterSpacingPxPerEm(textMeasurer, refStyle, emPx)
            val wideStyle =
                cellStyleFor(actualEm = widePx / spacingPxPerEm, targetEm = cellPx * 2f / spacingPxPerEm)
            val brailleStyle =
                cellStyleFor(actualEm = braillePx / spacingPxPerEm, targetEm = cellPx / spacingPxPerEm)
            val boxStyle =
                cellStyleFor(actualEm = boxPx / spacingPxPerEm, targetEm = cellPx / spacingPxPerEm)
            val wideLineStartStyle =
                wideStyle?.let { measureLineStartStyle(textMeasurer, refStyle, it, cellPx, widePx) }
            TerminalCellAdjustments(
                wideStyle = wideStyle,
                brailleStyle = brailleStyle,
                boxDrawingStyle = boxStyle,
                wideLineStartStyle = wideLineStartStyle,
            )
        }
    }
}

private fun measureAdvancePx(
    textMeasurer: TextMeasurer,
    sample: String,
    style: TextStyle,
): Float = measureLineWidthPx(textMeasurer, AnnotatedString(sample), style) / sample.length

private fun measureLineWidthPx(
    textMeasurer: TextMeasurer,
    text: AnnotatedString,
    style: TextStyle,
): Float {
    val result = textMeasurer.measure(text, style, softWrap = false, maxLines = 1)
    return (result.getLineRight(0) - result.getLineLeft(0)).coerceAtLeast(0f)
}

/**
 * Measures how many pixels `1.0.em` of `letterSpacing` actually adds to a middle-of-line wide run.
 *
 * With integer glyph hinting (e.g. fractional `sp` sizes on Android), the engine's effective em
 * basis for `LetterSpacingSpanEm` can differ slightly from `fontSize.toPx()`; calibrating against
 * a real probe prevents per-glyph rounding drift across wide tables.
 */
private fun measureLetterSpacingPxPerEm(
    textMeasurer: TextMeasurer,
    style: TextStyle,
    fallbackEmPx: Float,
): Float {
    val plain = measureLineWidthPx(textMeasurer, AnnotatedString("0${WIDE_SAMPLE}0"), style)
    val spaced =
        measureLineWidthPx(
            textMeasurer,
            buildAnnotatedString {
                append("0")
                pushStyle(SpanStyle(letterSpacing = SPACING_PROBE_EM.em))
                append(WIDE_SAMPLE)
                pop()
                append("0")
            },
            style,
        )
    val pxPerEm = (spaced - plain) / WIDE_SAMPLE.length / SPACING_PROBE_EM
    return if (pxPerEm > 0f) pxPerEm else fallbackEmPx
}

/**
 * Compensates for the leading advance lost when a line begins with a `letterSpacing`-padded wide
 * glyph.
 *
 * Android's Minikin splits `letterSpacing` symmetrically (`+L/2` left and `+L/2` right) and drops
 * the leading `+L/2` at column 0, shifting CJK-leading rows left relative to ASCII-leading rows
 * (e.g. `代理：` vs `Tor：`). Expanding only the column-0 glyph by the measured loss (~8%) keeps it
 * flush left, preserves identical spacing to column 1, and avoids `ParagraphStyle` breaks.
 */
private fun measureLineStartStyle(
    textMeasurer: TextMeasurer,
    style: TextStyle,
    wideStyle: SpanStyle,
    cellPx: Float,
    widePx: Float,
): SpanStyle? {
    if (!wideStyle.letterSpacing.isEm || wideStyle.letterSpacing.value <= 0f || widePx <= 0f) return null
    val midPx =
        measureLineWidthPx(
            textMeasurer,
            buildAnnotatedString {
                append("0")
                pushStyle(wideStyle)
                append(WIDE_CHAR)
                pop()
                append("0")
            },
            style,
        ) - cellPx * 2f
    val startPx =
        measureLineWidthPx(
            textMeasurer,
            buildAnnotatedString {
                pushStyle(wideStyle)
                append(WIDE_CHAR)
                pop()
                append("0")
            },
            style,
        ) - cellPx
    val lossPx = midPx - startPx
    if (lossPx <= cellPx * CELL_ADJUST_EPSILON_EM) return null
    val initialScaleX = (widePx + lossPx) / widePx
    val probeStyle = wideStyle.copy(textGeometricTransform = TextGeometricTransform(scaleX = initialScaleX))
    val probedStartPx =
        measureLineWidthPx(
            textMeasurer,
            buildAnnotatedString {
                pushStyle(probeStyle)
                append(WIDE_CHAR)
                pop()
                append("0")
            },
            style,
        ) - cellPx
    val gainPx = probedStartPx - startPx
    if (gainPx <= 0f) return null
    val refinedScaleX = 1f + (initialScaleX - 1f) * (lossPx / gainPx)
    return wideStyle.copy(textGeometricTransform = TextGeometricTransform(scaleX = refinedScaleX))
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
    includeBackgrounds: Boolean = true,
): AnnotatedString {
    if (spans.isEmpty() && adjustments.isNoOp) return AnnotatedString(text)
    return buildAnnotatedString {
        append(text)
        spans.forEach { span ->
            val fill = BACKGROUND.getOrElse(span.bg ?: -1) { Color.Unspecified }
            addStyle(
                SpanStyle(
                    color = inkFor(span.fg, fill),
                    background = if (includeBackgrounds) fill else Color.Unspecified,
                    fontWeight = if (span.bold) FontWeight.Bold else null,
                    textDecoration = if (span.underline) TextDecoration.Underline else null,
                ),
                start = span.start,
                end = span.end,
            )
        }
        if (!adjustments.isNoOp) {
            appendCellAdjustmentSpans(text, adjustments)
        }
    }
}

private fun AnnotatedString.Builder.appendCellAdjustmentSpans(
    text: String,
    adjustments: TerminalCellAdjustments,
) {
    var runStart = -1
    var runStyle: SpanStyle? = null
    var index = 0

    while (index < text.length) {
        val codePoint = TerminalColumns.codePointAt(text, index)
        val step = TerminalColumns.charCount(codePoint)
        val atLineStart = index == 0 || text[index - 1] == '\n'
        val style =
            when {
                TerminalColumns.cellsOf(codePoint) == 2 ->
                    if (atLineStart && adjustments.wideLineStartStyle != null) {
                        adjustments.wideLineStartStyle
                    } else {
                        adjustments.wideStyle
                    }

                codePoint in BRAILLE_START..BRAILLE_END -> adjustments.brailleStyle

                codePoint in BOX_DRAWING_START..BLOCK_ELEMENTS_END -> adjustments.boxDrawingStyle

                else -> null
            }
        if (style != runStyle) {
            if (runStyle != null && runStart >= 0) {
                addStyle(runStyle, start = runStart, end = index)
            }
            runStyle = style
            runStart = if (style != null) index else -1
        }
        index += step
    }
    if (runStyle != null && runStart >= 0) {
        addStyle(runStyle, start = runStart, end = text.length)
    }
}

private const val DEFAULT_MEASURE_SIZE_SP = 12f
private const val CELL_ADJUST_EPSILON_EM = 0.01f
private const val SPACING_PROBE_EM = 0.2f
private const val ZERO_SAMPLE = "0000000000"
private const val WIDE_CHAR = "\u4E2D"
private const val WIDE_SAMPLE = "\u4E2D\u4E2D\u4E2D\u4E2D\u4E2D\u4E2D\u4E2D\u4E2D\u4E2D\u4E2D"
private const val BRAILLE_SAMPLE = "\u28FF\u28FF\u28FF\u28FF\u28FF\u28FF\u28FF\u28FF\u28FF\u28FF"
private const val BOX_DRAWING_SAMPLE = "\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500"
private const val BRAILLE_START = 0x2800
private const val BRAILLE_END = 0x28FF
private const val BOX_DRAWING_START = 0x2500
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
