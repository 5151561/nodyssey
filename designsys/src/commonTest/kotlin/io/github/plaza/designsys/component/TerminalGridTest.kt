package io.github.plaza.designsys.component

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.style.TextGeometricTransform
import androidx.compose.ui.unit.em
import io.github.plaza.core.ansi.AnsiDecoder
import io.github.plaza.core.ansi.AnsiSpan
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
    fun `ansi colour spans coexist with wide character alignment spans`() {
        val decoded = AnsiDecoder.decode("\u001B[41m 机房 \u001B[0m.")
        val wideStyle = SpanStyle(letterSpacing = 0.2f.em)
        val adjustments =
            TerminalCellAdjustments(
                wideStyle = wideStyle,
                brailleStyle = null,
                boxDrawingStyle = null,
            )

        val result = buildTerminalAnnotatedString(decoded.text, decoded.spans, adjustments)
        assertEquals(2, result.spanStyles.size)
        // ANSI span covers the full " 机房 " badge; wide adjustment covers only "机房".
        assertEquals(0, result.spanStyles[0].start)
        assertEquals(4, result.spanStyles[0].end)
        assertEquals(1, result.spanStyles[1].start)
        assertEquals(3, result.spanStyles[1].end)
        assertEquals(wideStyle, result.spanStyles[1].item)
    }

    @Test
    fun `wideLineStartStyle applies only to the leading 2-cell glyph of a line`() {
        val wideStyle = SpanStyle(letterSpacing = 0.2f.em)
        val lineStartStyle =
            wideStyle.copy(textGeometricTransform = TextGeometricTransform(scaleX = 1.08f))
        val adjustments =
            TerminalCellAdjustments(
                wideStyle = wideStyle,
                brailleStyle = null,
                boxDrawingStyle = null,
                wideLineStartStyle = lineStartStyle,
            )
        val text = "代理：   否\nTor：   否\n\n服务器： 是"
        val result = buildTerminalAnnotatedString(text, emptyList(), adjustments)
        val byRange = result.spanStyles.associate { (it.start until it.end) to it.item }

        // Line 0 ("代理：   否"): char 0 gets lineStartStyle, chars 1..2 get wideStyle, mid-line "否" gets wideStyle.
        assertEquals(lineStartStyle, byRange[0 until 1])
        assertEquals(wideStyle, byRange[1 until 3])
        assertEquals(wideStyle, byRange[6 until 7])
        // Line 1 ("Tor：   否"): starts with ASCII, so "：" and "否" both get wideStyle.
        val torColon = text.indexOf("Tor：") + 3
        assertEquals(wideStyle, byRange[torColon until torColon + 1])
        // Line 3 ("服务器： 是"): char 0 ("服") gets lineStartStyle, "务器：" gets wideStyle.
        val line3Start = text.indexOf("服务器")
        assertEquals(lineStartStyle, byRange[line3Start until line3Start + 1])
        assertEquals(wideStyle, byRange[line3Start + 1 until line3Start + 4])
        assertEquals(0, result.paragraphStyles.size)
    }

    @Test
    fun `coalesceBackgroundRuns merges adjacent same-colour spans and strips backgrounds when delegated`() {
        val spans =
            listOf(
                AnsiSpan(start = 0, end = 4, fg = 7, bg = 2),
                AnsiSpan(start = 4, end = 7, fg = 2, bg = 2),
                AnsiSpan(start = 7, end = 10, fg = 7, bg = 1),
                AnsiSpan(start = 10, end = 12, fg = 2, bg = null),
            )
        val runs = coalesceBackgroundRuns(spans)
        assertEquals(2, runs.size)
        assertEquals(0, runs[0].start)
        assertEquals(7, runs[0].end)
        assertEquals(7, runs[1].start)
        assertEquals(10, runs[1].end)

        // With includeBackgrounds = false, inverse-video white fill still flips ink to dark ChipInk
        // while leaving SpanStyle.background unset so TextLine does not paint split run rects.
        val inverse = AnsiDecoder.decode("\u001B[47m\u001B[30m CPU \u001B[0m.")
        val annotated =
            buildTerminalAnnotatedString(
                text = inverse.text,
                spans = inverse.spans,
                adjustments = TerminalCellAdjustments(null, null, null),
                includeBackgrounds = false,
            )
        val spanStyle = annotated.spanStyles.single().item
        assertEquals(Color.Unspecified, spanStyle.background)
        assertEquals(Color(0xFF1B1F27), spanStyle.color)
    }
}
