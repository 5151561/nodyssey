package io.github.plaza.designsys.component

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextLayoutResult
import io.github.plaza.designsys.richtext.LocalHasActiveTextSelection

/**
 * Tells whoever will open a link that a link is *about* to be opened.
 *
 * A browser handed a URL cold does everything in series — start its process, bring up its network
 * stack, resolve the host, open the socket, negotiate TLS — and only then asks for the page. A
 * browser told the URL a moment early does the first four while the finger is still on the glass,
 * which is most of what "the same link is instant in the browser" is actually measuring: over there
 * the process was already running and the connection pool already warm.
 *
 * The seam is here rather than in the handler because only the *text* knows a press happened.
 * `LinkAnnotation` reports a click, which is too late to be worth anything — by then the launch is
 * the next statement. See [prefetchLinksOnPress].
 *
 * The default does nothing, which is the honest answer on a platform with no such notion and the
 * one every preview and test gets for free.
 */
fun interface LinkPrefetcher {
    fun prefetch(url: String)
}

/** The prefetcher in force, swapped in at the composition root beside `LocalUriHandler`. */
val LocalLinkPrefetcher = staticCompositionLocalOf { LinkPrefetcher {} }

/** Annotation tag for URL links rendered through [selectableTextLinks]. */
const val TEXT_LINK_URL_TAG = "plaza.link.url"

/** Annotation tag for in-app clickable runs (such as quote chips) rendered through [selectableTextLinks]. */
const val TEXT_LINK_ACTION_TAG = "plaza.link.action"

/**
 * Hands [LocalLinkPrefetcher] the URL under the finger the moment the finger lands on it.
 *
 * Only the link actually pressed, and only once it is pressed. The cheaper thing to write would be
 * to prefetch every link in a post as it renders, and it would be faster still — but a forum post is
 * other people's links, and warming them all means the reader's IP arriving at twenty hosts they
 * never opened. A press is the reader having chosen.
 *
 * [layout] is read rather than captured because the result arrives after the first composition and
 * changes on every reflow; the modifier has to see the current one, not the one that existed when
 * the gesture handler was installed.
 *
 * The down event is watched on [PointerEventPass.Initial] and left unconsumed, so this sees the press
 * before the text's own link handling does and takes nothing away from it — the tap still lands, the
 * link still opens, and a press that turns into a scroll has merely warmed a connection nobody used.
 */
@Composable
fun Modifier.prefetchLinksOnPress(
    text: AnnotatedString,
    layout: () -> TextLayoutResult?,
): Modifier {
    if (text.isEmpty() || !text.hasAnyUrlLinks()) return this
    val prefetcher = LocalLinkPrefetcher.current
    return this.pointerInput(text, prefetcher) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            text.urlAt(down.position, layout())?.let(prefetcher::prefetch)
        }
    }
}

/**
 * Handles link press-prefetch and short-tap activation without blocking an enclosing
 * `SelectionContainer`'s long-press text selection.
 *
 * Official `LinkAnnotation.Url` / `LinkAnnotation.Clickable` in Compose Foundation 1.13.0-alpha02
 * mount a child `Box(Modifier.combinedClickable(...))` over each link in `TextLinkScope`. That
 * child consumes `DOWN` on [PointerEventPass.Main] before the parent `SelectionContainer`'s
 * `SelectionGesturesKt.awaitDown` sees it, so long-pressing a link cannot start selection and
 * releasing after a long press fires `onClick` instead. Watching `DOWN` without consuming it lets
 * `SelectionContainer` own long-press selection while a clean short tap still opens the link.
 * Remove this workaround once Compose Foundation lets long presses on `LinkAnnotation` reach an
 * enclosing `SelectionContainer`.
 */
@Composable
fun Modifier.selectableTextLinks(
    text: AnnotatedString,
    layout: () -> TextLayoutResult?,
    onUrlClick: ((String) -> Unit)? = null,
    onActionClick: ((String) -> Unit)? = null,
): Modifier {
    val hasUrls = text.hasAnyUrlLinks()
    val hasActions = onActionClick != null && text.hasStringAnnotations(TEXT_LINK_ACTION_TAG, 0, text.length)
    if (text.isEmpty() || (!hasUrls && !hasActions)) return this
    val prefetcher = LocalLinkPrefetcher.current
    val hasActiveSelection = LocalHasActiveTextSelection.current
    val currentOnUrlClick by rememberUpdatedState(onUrlClick)
    val currentOnActionClick by rememberUpdatedState(onActionClick)
    return this.pointerInput(text, prefetcher, hasUrls, hasActions) {
        awaitEachGesture {
            val initialDown = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val hadSelection = hasActiveSelection()
            val initialHit = text.textLinkAt(initialDown.position, layout())
            if (initialHit?.tag == TEXT_LINK_URL_TAG) {
                prefetcher.prefetch(initialHit.value)
            }
            if (initialHit == null || hadSelection) return@awaitEachGesture
            val handler =
                when (initialHit.tag) {
                    TEXT_LINK_URL_TAG -> currentOnUrlClick
                    TEXT_LINK_ACTION_TAG -> currentOnActionClick
                    else -> null
                } ?: return@awaitEachGesture

            // Check the same DOWN on Main without consuming it so SelectionContainer still sees an
            // unconsumed DOWN and can start long-press text selection on links just like plain text.
            val mainDown =
                awaitPointerEvent(PointerEventPass.Main).changes.firstOrNull { it.id == initialDown.id }
                    ?: return@awaitEachGesture
            if (mainDown.isConsumed) return@awaitEachGesture

            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Main)
                if (event.changes.size > 1) return@awaitEachGesture
                val change = event.changes.firstOrNull { it.id == mainDown.id } ?: return@awaitEachGesture
                if (change.isConsumed) return@awaitEachGesture
                if ((change.position - mainDown.position).getDistance() > viewConfiguration.touchSlop) {
                    return@awaitEachGesture
                }
                if (change.changedToUp()) {
                    if (change.uptimeMillis - mainDown.uptimeMillis < viewConfiguration.longPressTimeoutMillis) {
                        change.consume()
                        handler(initialHit.value)
                    }
                    return@awaitEachGesture
                }
            }
        }
    }
}

private data class TextLinkHit(
    val tag: String,
    val value: String,
)

private fun AnnotatedString.hasAnyUrlLinks(): Boolean =
    hasStringAnnotations(TEXT_LINK_URL_TAG, 0, length) || hasLinkAnnotations(0, length)

private fun AnnotatedString.urlAt(
    position: Offset,
    layout: TextLayoutResult?,
): String? = textLinkAt(position, layout)?.takeIf { it.tag == TEXT_LINK_URL_TAG }?.value

/**
 * The link or action annotation drawn under [position], or null where there is none.
 *
 * `getOffsetForPosition` answers with the *nearest* cursor offset rather than admitting a miss (and
 * maps the right half of character `i` to `i + 1`). Checking the line bounds and the character
 * bounding box ensures a press in the empty margin past a short line never hits a trailing link,
 * while tapping the right half of a link's final glyph still hits that link.
 */
private fun AnnotatedString.textLinkAt(
    position: Offset,
    layout: TextLayoutResult?,
): TextLinkHit? {
    val result = layout ?: return null
    if (isEmpty()) return null
    val line = result.getLineForVerticalPosition(position.y)
    if (position.y < result.getLineTop(line) || position.y > result.getLineBottom(line)) return null
    if (position.x < result.getLineLeft(line) || position.x > result.getLineRight(line)) return null
    val rawOffset = result.getOffsetForPosition(position)
    val charIndex =
        when {
            rawOffset < length && position.x in result.getBoundingBox(rawOffset).let { it.left..it.right } -> rawOffset
            rawOffset > 0 && position.x in result.getBoundingBox(rawOffset - 1).let { it.left..it.right } -> rawOffset - 1
            else -> return null
        }
    getStringAnnotations(TEXT_LINK_URL_TAG, charIndex, charIndex)
        .firstOrNull()
        ?.let { return TextLinkHit(TEXT_LINK_URL_TAG, it.item) }
    getStringAnnotations(TEXT_LINK_ACTION_TAG, charIndex, charIndex)
        .firstOrNull()
        ?.let { return TextLinkHit(TEXT_LINK_ACTION_TAG, it.item) }
    getLinkAnnotations(charIndex, charIndex)
        .firstNotNullOfOrNull { (it.item as? LinkAnnotation.Url)?.url }
        ?.let { return TextLinkHit(TEXT_LINK_URL_TAG, it) }
    return null
}
