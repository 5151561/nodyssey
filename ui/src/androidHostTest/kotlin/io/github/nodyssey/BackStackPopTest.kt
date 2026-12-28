package io.github.nodyssey

import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import io.github.nodyssey.ui.login.WebViewGoal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards against the #163 crash (`NavDisplay entries cannot be empty`) and against double-popping
 * past the screen whose exit callback fired.
 *
 * A screen animating out stays composed until its exit transition ends, so a second tap on its back
 * button — or a race between a manual close and an auto-close — can invoke its exit callback twice.
 * Without identity- and root-guarded popping, the second call removes the entry underneath.
 */
class BackStackPopTest {
    @Test
    fun `popping the top entry removes it`() {
        val detail = PostDetailKey(1)
        val stack = mutableListOf<NavKey>(PostListKey, detail)

        assertTrue(stack.popEntry(detail))
        assertEquals(listOf<NavKey>(PostListKey), stack)
    }

    @Test
    fun `popping the same entry twice on a depth-2 stack keeps the root`() {
        val detail = PostDetailKey(1)
        val stack = mutableListOf<NavKey>(PostListKey, detail)

        assertTrue(stack.popEntry(detail))
        assertFalse(stack.popEntry(detail))
        assertEquals(listOf<NavKey>(PostListKey), stack)
    }

    @Test
    fun `popping the same entry twice on a depth-3 stack does not pop the screen underneath`() {
        val space = UserSpaceKey(uid = 7)
        val detail = PostDetailKey(1)
        val stack = mutableListOf<NavKey>(PostListKey, space, detail)

        assertTrue(stack.popEntry(detail))
        assertFalse(stack.popEntry(detail))
        assertEquals(listOf<NavKey>(PostListKey, space), stack)
    }

    @Test
    fun `identity matching distinguishes two equal keys on the same stack`() {
        val lower = PostDetailKey(1)
        val upper = PostDetailKey(1)
        val stack = mutableListOf<NavKey>(PostListKey, lower, upper)

        assertFalse(stack.popEntry(lower))
        assertEquals(listOf<NavKey>(PostListKey, lower, upper), stack)

        assertTrue(stack.popEntry(upper))
        assertFalse(stack.popEntry(upper))
        assertEquals(listOf<NavKey>(PostListKey, lower), stack)
    }

    @Test
    fun `popping the root entry is a no-op`() {
        val stack = mutableListOf<NavKey>(PostListKey)

        assertFalse(stack.popEntry(PostListKey))
        assertEquals(listOf<NavKey>(PostListKey), stack)
    }

    @Test
    fun `two-pane mode lets a visible list pane dismiss itself together with its detail panes`() {
        val search = SearchKey()
        val detail = PostDetailKey(1)
        val stack = mutableListOf<NavKey>(PostListKey, search, detail)

        assertTrue(stack.popEntry(search, listDetailExpanded = true))
        assertFalse(stack.popEntry(search, listDetailExpanded = true))
        assertEquals(listOf<NavKey>(PostListKey), stack)
    }

    @Test
    fun `two-pane mode pops a visible user space list together with multiple detail panes`() {
        val space = UserSpaceKey(uid = 7)
        val detail1 = PostDetailKey(1)
        val detail2 = MessageThreadKey(uid = 7, userName = "alice")
        val stack = mutableListOf<NavKey>(PostListKey, space, detail1, detail2)

        assertTrue(stack.popEntry(space, listDetailExpanded = true))
        assertEquals(listOf<NavKey>(PostListKey), stack)
    }

    @Test
    fun `compact mode does not let a covered list pane pop what sits above it`() {
        val search = SearchKey()
        val detail = PostDetailKey(1)
        val stack = mutableListOf<NavKey>(PostListKey, search, detail)

        assertFalse(stack.popEntry(search, listDetailExpanded = false))
        assertEquals(listOf<NavKey>(PostListKey, search, detail), stack)
    }

    @Test
    fun `two-pane mode does not let a list pane covered by a full-screen screen pop`() {
        val search = SearchKey()
        val detail = PostDetailKey(1)
        val viewer = ImageViewerKey(urls = listOf("https://example.invalid/a.png"))
        val stack = mutableListOf<NavKey>(PostListKey, search, detail, viewer)

        assertFalse(stack.popEntry(search, listDetailExpanded = true))
        assertEquals(listOf<NavKey>(PostListKey, search, detail, viewer), stack)
    }

    @Test
    fun `two-pane mode does not let a list pane covered by a newer list pane pop`() {
        val search = SearchKey()
        val space = UserSpaceKey(uid = 8)
        val detail = PostDetailKey(1)
        val stack = mutableListOf<NavKey>(PostListKey, search, space, detail)

        assertFalse(stack.popEntry(search, listDetailExpanded = true))
        assertEquals(listOf<NavKey>(PostListKey, search, space, detail), stack)
    }

    @Test
    fun `two-pane mode does not let a list pane covered by a web view pop`() {
        val search = SearchKey()
        val web = WebKey("https://example.invalid", "NodeSeek", WebViewGoal.MANAGE)
        val stack = mutableListOf<NavKey>(PostListKey, search, web)

        assertFalse(stack.popEntry(search, listDetailExpanded = true))
        assertEquals(listOf<NavKey>(PostListKey, search, web), stack)
    }

    @Test
    fun `real NavBackStack rejects a second pop of the same entry`() {
        val detail = PostDetailKey(1)
        val stack = NavBackStack<NavKey>(PostListKey, detail)

        assertTrue(stack.popEntry(detail))
        assertFalse(stack.popEntry(detail))
        assertEquals(listOf<NavKey>(PostListKey), stack.toList())
    }
}
