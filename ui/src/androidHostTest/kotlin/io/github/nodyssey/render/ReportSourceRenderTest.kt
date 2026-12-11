package io.github.nodyssey.render

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import io.github.nodyssey.guard.repositoryRoot
import io.github.nodyssey.ui.richtext.ReportSourceBlock
import io.github.plaza.core.ansi.AnsiDecoder
import io.github.plaza.designsys.theme.PlazaTheme
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** 测评报告原文 at phone width: verifies CJK + ASCII terminal cell-grid alignment. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h1000dp-xhdpi")
class ReportSourceRenderTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun onlyWhenRendering() = assumeRendering()

    @Test
    fun `ip quality source aligns cjk and ascii columns`() {
        val raw =
            File(repositoryRoot(), "shared/src/commonTest/resources/fixtures/reports/ip-quality.txt")
                .readText()
                .replace(" 家宽 ", "\u001B[42m 家宽 \u001B[0m")
                .replace(" 机房 ", "\u001B[41m 机房 \u001B[0m")
                .replace(" 解锁 ", "\u001B[42m 解锁 \u001B[0m")
                .replace(" 广播IP ", "\u001B[43m 广播IP \u001B[0m")
        val decoded = AnsiDecoder.decode(raw)
        composeRule.setContent {
            PlazaTheme(darkTheme = true) {
                Box(Modifier.padding(12.dp)) {
                    ReportSourceBlock(
                        title = "IP质量体检报告",
                        source = decoded.text,
                        spans = decoded.spans,
                        columns = decoded.columns,
                        onExpand = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onRoot().captureRender("report-source-ip-quality")
    }
}
