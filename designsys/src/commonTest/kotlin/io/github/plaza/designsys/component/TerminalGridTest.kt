package io.github.plaza.designsys.component

import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.style.TextGeometricTransform
import androidx.compose.ui.unit.em
import io.github.plaza.core.ansi.AnsiDecoder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class TerminalGridTest {
    @Test
    fun `cellStyleFor pads narrower wide glyphs with em letterSpacing and scales wider symbols down`() {
        // Monospace 0 = 0.60em -> 2 cells = 1.20em; CJK = 1.00em -> +0.20em letterSpacing.
        val wide = cellStyleFor(actualEm = 1.0f, targetEm = 1.2f)
        assertNotNull(wide)
        assertEquals(0.2f.em.value, wide.letterSpacing.value, 0.001f)
        assertNull(wide.textGeometricTransform)

        // Braille = 0.75em vs 1 cell = 0.60em -> scaleX = 0.80 so bars do not overflow.
        val braille = cellStyleFor(actualEm = 0.75f, targetEm = 0.6f)
        assertNotNull(braille)
        assertEquals(0.8f, braille.textGeometricTransform!!.scaleX, 0.001f)

        // Already aligned within epsilon -> no span needed.
        assertNull(cellStyleFor(actualEm = 1.204f, targetEm = 1.2f))
    }

    @Test
    fun `buildTerminalAnnotatedString coalesces wide and symbol runs while leaving pure ascii untouched`() {
        val wideStyle = SpanStyle(letterSpacing = 0.2f.em)
        val brailleStyle = SpanStyle(textGeometricTransform = TextGeometricTransform(scaleX = 0.8f))
        val boxStyle = SpanStyle(textGeometricTransform = TextGeometricTransform(scaleX = 0.75f))
        val adjustments =
            TerminalCellAdjustments(
                wideStyle = wideStyle,
                brailleStyle = brailleStyle,
                boxDrawingStyle = boxStyle,
            )

        // Pure ASCII gets zero adjustment spans.
        val ascii = buildTerminalAnnotatedString("AS53340  100ms", emptyList(), adjustments)
        assertEquals(0, ascii.spanStyles.size)

        // Mixed CJK, ASCII, Braille, and box drawing produce one span per contiguous class run.
        val text = "自治：  ⣿⡿──OK"
        val mixed = buildTerminalAnnotatedString(text, emptyList(), adjustments)
        val byRange = mixed.spanStyles.associate { (it.start until it.end) to it.item }
        assertEquals(3, byRange.size)
        assertEquals(wideStyle, byRange[0 until 3]) // "自治："
        assertEquals(brailleStyle, byRange[5 until 7]) // "⣿⡿"
        assertEquals(boxStyle, byRange[7 until 9]) // "──"
    }

    @Test
    fun `each ANSI background shares only its own wide glyph spacing across mixed runs`() {
        val decoded =
            AnsiDecoder.decode(
                " \u001B[42m极低         低 \u001B[43m 中等 \u001B[0m CPU: \u001B[47mXeon 步进6 (6代) × 8颗\u001B[0m\n" +
                    "\u001B[47m╚═ 8核心, 8线程\u001B[0m.",
            )
        val wideStyle = SpanStyle(letterSpacing = 0.2f.em)
        val boxStyle = SpanStyle(textGeometricTransform = TextGeometricTransform(scaleX = 0.75f))
        val adjustments = TerminalCellAdjustments(wideStyle, null, boxStyle)
        val result = buildTerminalAnnotatedString(decoded.text, decoded.spans, adjustments)
        val backgrounds = result.spanStyles.filterNot { it.item.letterSpacing.isEm }
        assertEquals(decoded.spans.map { it.start to it.end }, backgrounds.map { it.start to it.end })
        val spacing = result.spanStyles.filter { it.item.letterSpacing.isEm }
        assertEquals(4, spacing.size)
        val wideCounts = listOf(3, 2, 4, 4)
        for ((index, span) in decoded.spans.withIndex()) {
            val range = spacing[index]
            assertEquals(span.start, range.start)
            assertEquals(span.end, range.end)
            assertEquals(
                wideCounts[index] * wideStyle.letterSpacing.value,
                (range.end - range.start) * range.item.letterSpacing.value,
                0.001f,
            )
        }
    }

    @Test
    fun `resetting SGR before same background padding does not split the fill or absorb the next value`() {
        val decoded = AnsiDecoder.decode("\u001B[1;47;30m利用率5%\u001B[0m\u001B[47m   \u001B[31m42\u001B[0m")
        val adjustments = TerminalCellAdjustments(SpanStyle(letterSpacing = 0.2f.em), null, null)
        val result = buildTerminalAnnotatedString(decoded.text, decoded.spans, adjustments)
        val ranges = result.spanStyles
        assertEquals(decoded.text, result.text)
        assertEquals(listOf(0 until 8, 8 until 10), ranges.filterNot { it.item.letterSpacing.isEm }.map { it.start until it.end })
        val spacing = ranges.single { it.item.letterSpacing.isEm }
        assertEquals(0 until 8, spacing.start until spacing.end)
    }
}
