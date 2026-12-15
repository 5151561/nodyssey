package io.github.plaza.designsys.richtext

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuItem
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuKeys
import androidx.compose.foundation.text.contextmenu.provider.LocalTextContextMenuDropdownProvider
import androidx.compose.foundation.text.contextmenu.provider.LocalTextContextMenuToolbarProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuDataProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuProvider
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import io.github.plaza.core.richtext.InlineNode
import io.github.plaza.core.richtext.RichNode
import io.github.plaza.designsys.theme.PlazaTheme
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A selection in a post body is put down by a tap anywhere, and its toolbar leaves as it was.
 *
 * The second half is the 全选 that flashed on every dismissal: clearing a selection drops 复制 from
 * the menu's data while the toolbar is still open, and the platform redraws it with 全选 alone before
 * it goes. What the platform toolbar would draw is whatever the data provider it was handed answers,
 * so that is what is read here, after the selection is gone.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
// API 27: from 28 on a selection drag shows the platform Magnifier, whose dismiss() throws under
// Robolectric (no Surface behind its popup). The menu and the gestures under test are the same there.
@Config(qualifiers = "w360dp-h800dp", sdk = [27])
class TextSelectionDismissTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val toolbar = RecordingToolbar()

    private val openedLinks = mutableListOf<String>()

    private fun setContent(
        nodes: List<RichNode> = listOf(RichNode.Paragraph(listOf(InlineNode.Text(BODY)))),
    ) {
        openedLinks.clear()
        composeRule.setContent {
            PlazaTheme {
                CompositionLocalProvider(
                    LocalTextContextMenuToolbarProvider provides toolbar,
                    LocalTextContextMenuDropdownProvider provides RecordingToolbar(),
                ) {
                    DismissTextSelectionOnTap {
                        Column {
                            RichContent(
                                nodes = nodes,
                                onLinkClick = openedLinks::add,
                                onImageClick = {},
                            )
                            Box(Modifier.fillMaxWidth().height(200.dp).testTag(ELSEWHERE))
                        }
                    }
                }
            }
        }
    }

    private fun keys(): List<Any> =
        toolbar.dataProvider!!.data().components.filterIsInstance<TextContextMenuItem>().map { it.key }

    @Test
    fun `a tap outside the body puts the selection down and the toolbar leaves with copy still on it`() {
        setContent()
        composeRule.onNodeWithText(BODY).performTouchInput { longClick(center) }
        composeRule.waitForIdle()
        assertTrue("long press did not open the toolbar", toolbar.open)
        assertTrue(TextContextMenuKeys.CopyKey in keys())

        composeRule.onNodeWithTag(ELSEWHERE).performTouchInput { click(center) }
        composeRule.waitForIdle()

        assertFalse("tap outside the body left the selection up", toolbar.open)
        assertTrue("the closing toolbar lost 复制", TextContextMenuKeys.CopyKey in keys())
    }

    @Test
    fun `a long press elsewhere is not a tap and does not take the selection down`() {
        setContent()
        composeRule.onNodeWithText(BODY).performTouchInput { longClick(center) }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(ELSEWHERE).performTouchInput { longClick(center) }
        composeRule.waitForIdle()

        assertTrue(toolbar.open)
    }

    @Test
    fun `long pressing a link selects its text without opening the url`() {
        setContent(
            nodes =
            listOf(
                RichNode.Paragraph(listOf(InlineNode.Link(text = LINK_TEXT, url = LINK_URL))),
            ),
        )

        composeRule.onNodeWithText(LINK_TEXT).performTouchInput { longClick(center) }
        composeRule.waitForIdle()

        assertTrue("long press on a link did not open the selection toolbar", toolbar.open)
        assertTrue(TextContextMenuKeys.CopyKey in keys())
        assertEquals("long press must not trigger link navigation", emptyList<String>(), openedLinks)
    }

    @Test
    fun `tapping a link opens the url and tapping it while selected only dismisses selection`() {
        setContent(
            nodes =
            listOf(
                RichNode.Paragraph(listOf(InlineNode.Link(text = LINK_TEXT, url = LINK_URL))),
            ),
        )

        composeRule.onNodeWithText(LINK_TEXT).performTouchInput { click(center) }
        composeRule.waitForIdle()

        assertEquals(listOf(LINK_URL), openedLinks)
        assertFalse(toolbar.open)

        // Start selection by long-pressing the link, then tap the link to put the selection down.
        composeRule.onNodeWithText(LINK_TEXT).performTouchInput { longClick(center) }
        composeRule.waitForIdle()
        assertTrue(toolbar.open)

        composeRule.onNodeWithText(LINK_TEXT).performTouchInput { click(center) }
        composeRule.waitForIdle()

        assertFalse("tapping a link while selected should dismiss selection", toolbar.open)
        assertEquals("dismissing selection on a link must not open the url", listOf(LINK_URL), openedLinks)
    }

    @Test
    fun `long pressing a link inside a table cell also selects text without opening the url`() {
        setContent(
            nodes =
            listOf(
                RichNode.Table(
                    cells =
                    listOf(
                        listOf(listOf(InlineNode.Text("项")), listOf(InlineNode.Text("链接"))),
                        listOf(
                            listOf(InlineNode.Text("报告")),
                            listOf(InlineNode.Link(text = LINK_TEXT, url = LINK_URL)),
                        ),
                    ),
                ),
            ),
        )

        composeRule.onNodeWithText(LINK_TEXT).performTouchInput { longClick(center) }
        composeRule.waitForIdle()

        assertTrue("long press on a table link did not open the selection toolbar", toolbar.open)
        assertEquals(emptyList<String>(), openedLinks)
    }

    private class RecordingToolbar : TextContextMenuProvider {
        var dataProvider: TextContextMenuDataProvider? = null
        var open = false

        override suspend fun showTextContextMenu(dataProvider: TextContextMenuDataProvider) {
            this.dataProvider = dataProvider
            open = true
            try {
                awaitCancellation()
            } finally {
                open = false
            }
        }
    }

    private companion object {
        const val BODY = "手机号注册的，开始要验证真人了"
        const val LINK_TEXT = "https://www.nodeseek.com/post-1129454-1"
        const val LINK_URL = "https://www.nodeseek.com/post-1129454-1"
        const val ELSEWHERE = "elsewhere"
    }
}
