package io.github.plaza.designsys.richtext

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuItem
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuKeys
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuSession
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
import androidx.test.core.app.ApplicationProvider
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

    private val opened = mutableListOf<String>()

    private fun setContent(nodes: List<RichNode> = listOf(RichNode.Paragraph(listOf(InlineNode.Text(BODY))))) {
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
                                onLinkClick = opened::add,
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
    fun `long pressing a link offers copy and a later short tap opens it once`() {
        val link = InlineNode.Link(text = "alpha bravo charlie", url = "https://example.com")
        setContent(listOf(RichNode.Paragraph(listOf(link))))
        val node = composeRule.onNodeWithText(link.text)
        node.performTouchInput { longClick(center) }
        composeRule.waitForIdle()
        assertTrue(toolbar.open)
        assertTrue(TextContextMenuKeys.CopyKey in keys())
        assertTrue(opened.isEmpty())
        node.performTouchInput { click(center) }
        composeRule.waitForIdle()
        assertFalse(toolbar.open)
        assertTrue(opened.isEmpty())
        // A second immediate tap belongs to Compose's double-tap selection gesture.
        node.performTouchInput {
            advanceEventTime(600)
            click(center)
        }
        composeRule.waitForIdle()
        assertEquals(listOf(link.url), opened)
    }

    @Test
    fun `dragging from a link into plain text copies both without navigating`() {
        val link = InlineNode.Link(text = "alpha", url = "https://example.com")
        setContent(listOf(RichNode.Paragraph(listOf(link, InlineNode.Text(" bravo charlie")))))
        val node = composeRule.onNodeWithText("alpha bravo charlie")
        node.performTouchInput { down(center.copy(x = width * 0.1f)) }
        composeRule.mainClock.advanceTimeBy(800)
        node.performTouchInput {
            advanceEventTime(800)
            moveTo(center.copy(x = width - 1f))
            up()
        }
        composeRule.runOnIdle {
            assertTrue(opened.isEmpty())
            assertTrue(toolbar.open)
            val copy = toolbar.dataProvider!!.data().components.filterIsInstance<TextContextMenuItem>()
                .single { it.key == TextContextMenuKeys.CopyKey }
            copy.onClick(object : TextContextMenuSession {
                override fun close() = Unit
            })
        }
        composeRule.waitForIdle()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
        assertEquals("alpha bravo charlie", clip?.getItemAt(0)?.text?.toString())
    }

    @Test
    fun `long pressing a table header link selects it without opening it`() {
        val link = InlineNode.Link(text = "report", url = "https://example.com")
        val label = listOf(InlineNode.Text("item"))
        setContent(listOf(RichNode.Table(cells = listOf(listOf(label, listOf(link)), listOf(label, label)))))
        composeRule.onNodeWithText(link.text).performTouchInput { longClick(center) }
        composeRule.waitForIdle()
        assertTrue(toolbar.open)
        assertTrue(TextContextMenuKeys.CopyKey in keys())
        assertTrue(opened.isEmpty())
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
        const val ELSEWHERE = "elsewhere"
    }
}
