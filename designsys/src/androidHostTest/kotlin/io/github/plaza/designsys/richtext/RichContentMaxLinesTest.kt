package io.github.plaza.designsys.richtext

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import io.github.plaza.core.richtext.InlineNode
import io.github.plaza.core.richtext.RichNode
import io.github.plaza.designsys.theme.PlazaTheme
import io.github.plaza.designsys.theme.asSignature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Guards [RichContent]'s `maxLines` budget: text blocks truncate cleanly on a whole line with an
 * ellipsis instead of being sliced mid-glyph by a pixel clip, and blocks past the budget are not
 * composed.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h800dp")
class RichContentMaxLinesTest {
    @get:Rule
    val composeRule = createComposeRule()

    private fun layoutOf(node: SemanticsNode): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        return results.single()
    }

    @Test
    fun `a single paragraph past maxLines truncates on a whole line with ellipsis`() {
        val paragraph =
            RichNode.Paragraph(
                listOf(
                    InlineNode.Text("line-one"),
                    InlineNode.LineBreak,
                    InlineNode.Text("line-two"),
                    InlineNode.LineBreak,
                    InlineNode.Text("line-three"),
                    InlineNode.LineBreak,
                    InlineNode.Text("line-four"),
                ),
            )
        composeRule.setContent {
            PlazaTheme {
                RichContent(
                    nodes = listOf(paragraph),
                    onLinkClick = {},
                    onImageClick = {},
                    textStyle = MaterialTheme.typography.bodyMedium.asSignature(),
                    maxLines = 2,
                )
            }
        }

        val layout = layoutOf(composeRule.onNode(hasText("line-one", substring = true)).fetchSemanticsNode())
        assertEquals(2, layout.lineCount)
        assertTrue("expected line 2 to ellipsize", layout.isLineEllipsized(1))
    }

    @Test
    fun `multiple blocks share the maxLines budget and skip blocks past the cap`() {
        val blocks = (1..4).map { RichNode.Paragraph(listOf(InlineNode.Text("block-$it"))) }
        composeRule.setContent {
            PlazaTheme {
                RichContent(
                    nodes = blocks,
                    onLinkClick = {},
                    onImageClick = {},
                    textStyle = MaterialTheme.typography.bodyMedium.asSignature(),
                    maxLines = 2,
                )
            }
        }

        composeRule.onNodeWithText("block-1").assertIsDisplayed()
        composeRule.onNodeWithText("block-2").assertIsDisplayed()
        composeRule.onNodeWithText("block-3").assertDoesNotExist()
        composeRule.onNodeWithText("block-4").assertDoesNotExist()
    }

    @Test
    fun `a list block shares the maxLines budget across items`() {
        val list =
            RichNode.ListBlock(
                ordered = false,
                items = (1..4).map { listOf(RichNode.Paragraph(listOf(InlineNode.Text("item-$it")))) },
            )
        composeRule.setContent {
            PlazaTheme {
                RichContent(
                    nodes = listOf(list),
                    onLinkClick = {},
                    onImageClick = {},
                    textStyle = MaterialTheme.typography.bodyMedium.asSignature(),
                    maxLines = 2,
                )
            }
        }

        composeRule.onNodeWithText("item-1").assertIsDisplayed()
        composeRule.onNodeWithText("item-2").assertIsDisplayed()
        composeRule.onNodeWithText("item-3").assertDoesNotExist()
        composeRule.onNodeWithText("item-4").assertDoesNotExist()
    }
}
