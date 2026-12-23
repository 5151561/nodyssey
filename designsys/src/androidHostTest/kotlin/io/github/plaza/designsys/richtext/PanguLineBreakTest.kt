package io.github.plaza.designsys.richtext

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import io.github.plaza.core.richtext.InlineNode
import io.github.plaza.core.richtext.RichNode
import io.github.plaza.designsys.theme.PlazaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Guards against Android `StaticLayout` kicking a line-final character onto an orphan line when
 * 盘古之白 (`PANGU_SPAN`) touches a hard line break inside a short wrap-content paragraph.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp-xxhdpi")
class PanguLineBreakTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun layoutOf(node: SemanticsNode): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        return results.single()
    }

    @Test
    fun `line-end pangu seam before a hard break does not wrap its trailing character`() {
        val paragraph =
            RichNode.Paragraph(
                listOf(
                    InlineNode.Text("便宜点的，有v4的"),
                    InlineNode.LineBreak,
                    InlineNode.Text("别是雷霆大硬盘"),
                    InlineNode.LineBreak,
                    InlineNode.Text("也别雷霆大余额"),
                ),
            )
        composeRule.setContent {
            PlazaTheme {
                RichContent(
                    nodes = listOf(paragraph),
                    onLinkClick = {},
                    onImageClick = {},
                    textStyle = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        val layout = layoutOf(composeRule.onNode(hasText("便宜点的", substring = true)).fetchSemanticsNode())
        assertEquals(3, layout.lineCount)
        assertEquals("便宜点的，有v4的\n", layout.layoutInput.text.text.substring(layout.getLineStart(0), layout.getLineEnd(0)))
    }

    @Test
    fun `wrap-content container keeps tight width while avoiding orphan wrap`() {
        val paragraph =
            RichNode.Paragraph(
                listOf(
                    InlineNode.Text("买2个，要带v4的"),
                    InlineNode.LineBreak,
                    InlineNode.Text("有货请私信"),
                ),
            )
        var maxBubbleWidthPx = 0f
        composeRule.setContent {
            PlazaTheme {
                maxBubbleWidthPx = with(LocalDensity.current) { 260.dp.toPx() }
                Box(Modifier.widthIn(max = 260.dp)) {
                    RichContent(
                        nodes = listOf(paragraph),
                        onLinkClick = {},
                        onImageClick = {},
                        textStyle = MaterialTheme.typography.bodyMedium,
                        selectable = false,
                    )
                }
            }
        }
        val layout = layoutOf(composeRule.onNode(hasText("买2个", substring = true)).fetchSemanticsNode())
        assertEquals(2, layout.lineCount)
        assertTrue("expected wrap-content width < 260dp, got ${layout.size.width}px vs $maxBubbleWidthPx", layout.size.width < maxBubbleWidthPx * 0.7f)
    }
}
