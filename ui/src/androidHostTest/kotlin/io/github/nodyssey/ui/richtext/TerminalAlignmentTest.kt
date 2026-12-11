package io.github.nodyssey.ui.richtext

import androidx.compose.material3.Text
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.sp
import io.github.plaza.core.ansi.AnsiDecoder
import io.github.plaza.designsys.component.rememberTerminalText
import io.github.plaza.designsys.theme.PlazaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/**
 * Verifies that mixed CJK-leading and ASCII-leading rows land on the same horizontal grid columns
 * when laid out by Android's real text engine.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h1000dp-xhdpi")
class TerminalAlignmentTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `cjk-leading and ascii-leading rows align on the same columns`() {
        val lines =
            listOf(
                "自治系统号：            AS199159",
                "组织：                  Anexia Cloud Solutions GmbH",
                "IP类型：                原生IP",
                "代理：      否      否      否      无      否      否      否      否",
                "Tor：       否      否      否      无      否      否      否      无",
                "VPN：       否      否      否      无      否      否      否      无",
                "服务器：    是      是      是      无      否      否      否      无",
                "服务商：  TikTok   Disney+  Netflix  Youtube  AmazonPV Reddit   ChatGPT",
                "状态：     解锁     解锁     解锁     解锁     解锁     解锁     解锁  ",
            )
        val decoded = AnsiDecoder.decode(lines.joinToString("\n"))
        var layoutResult: TextLayoutResult? = null

        compose.setContent {
            PlazaTheme(darkTheme = true) {
                val style = ReportTerminalStyle.copy(fontSize = 6.34.sp, lineHeight = 9.51.sp)
                Text(
                    text = rememberTerminalText(decoded.text, decoded.spans, style = style),
                    style = style,
                    softWrap = false,
                    onTextLayout = { layoutResult = it },
                )
            }
        }
        compose.waitForIdle()

        val lr = requireNotNull(layoutResult)
        val decodedLines = decoded.text.lines()
        assertEquals("ParagraphStyle indents must not split extra blank lines", decodedLines.size, lr.lineCount)
        val lineOffsets =
            buildList {
                var offset = 0
                for (line in decodedLines) {
                    add(offset)
                    offset += line.length + 1
                }
            }

        fun xOf(lineIndex: Int, token: String, last: Boolean = false): Float {
            val idx = if (last) decodedLines[lineIndex].lastIndexOf(token) else decodedLines[lineIndex].indexOf(token)
            require(idx >= 0) { "Token '$token' not found on line $lineIndex" }
            return lr.getHorizontalPosition(lineOffsets[lineIndex] + idx, usePrimaryDirection = true)
        }

        // Section 1: CJK-leading ("自治系统号：", "组织：") vs ASCII-leading ("IP类型：")
        val xAs = xOf(0, "AS199159")
        val xOrg = xOf(1, "Anexia")
        val xIpType = xOf(2, "原生IP")
        assertAligned("AS199159 vs Anexia", xAs, xOrg)
        assertAligned("AS199159 vs IP类型", xAs, xIpType)

        // Section 4 col 1 and col 8: CJK-leading ("代理：", "服务器：") vs ASCII-leading ("Tor：", "VPN：")
        assertAligned("代理 col1 vs Tor col1", xOf(3, "否"), xOf(4, "否"))
        assertAligned("服务器 col1 vs VPN col1", xOf(6, "是"), xOf(5, "否"))
        assertAligned("代理 col8 vs Tor col8", xOf(3, "否", last = true), xOf(4, "无", last = true))
        assertAligned("服务器 col8 vs VPN col8", xOf(6, "无", last = true), xOf(5, "无", last = true))

        // Section 5: col 7 ("ChatGPT" at cell 64 vs last "解锁" at cell 65 = +1 cell)
        val cellPx = xOf(0, "S199159") - xAs
        val xChatGpt = xOf(7, "ChatGPT")
        val xLastUnlock = xOf(8, "解锁", last = true)
        assertAligned("ChatGPT + 1 cell vs last 解锁", xChatGpt + cellPx, xLastUnlock)
    }

    private fun assertAligned(label: String, expected: Float, actual: Float) {
        val diff = abs(expected - actual)
        assertTrue(
            "$label drifted by ${diff}px (expected=$expected, actual=$actual)",
            diff <= 1.0f,
        )
    }
}
