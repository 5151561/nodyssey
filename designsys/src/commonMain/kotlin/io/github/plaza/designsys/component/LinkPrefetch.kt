package io.github.plaza.designsys.component

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import io.github.plaza.designsys.richtext.LocalHasSelection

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
 * the next statement. See [SelectableLinkText].
 *
 * The default does nothing, which is the honest answer on a platform with no such notion and the
 * one every preview and test gets for free.
 */
fun interface LinkPrefetcher {
    fun prefetch(url: String)
}

/** The prefetcher in force, swapped in at the composition root beside `LocalUriHandler`. */
val LocalLinkPrefetcher = staticCompositionLocalOf { LinkPrefetcher {} }

/**
 * Foundation 1.13.0-alpha02 gives each LinkAnnotation a combinedClickable child that consumes
 * down before Text can start selection. In touch mode draw only the link styles and leave
 * down to Text. Keep the original annotations for hit testing, accessibility actions and
 * keyboard mode. Remove this adapter when Text supports long-press selection on links.
 */
@Composable
internal fun SelectableLinkText(
    text: AnnotatedString,
    style: TextStyle,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    fontWeight: FontWeight? = null,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    inlineContent: Map<String, InlineTextContent> = emptyMap(),
    onTextLayout: (TextLayoutResult) -> Unit = {},
) {
    val adapt = text.hasLinkAnnotations(0, text.length) && LocalInputModeManager.current.inputMode == InputMode.Touch
    val layout = if (adapt) remember(text) { LayoutRef() } else null
    val displayed = if (adapt) {
        remember(text) {
            text.mapAnnotations { range ->
                val link = range.item as? LinkAnnotation
                if (link == null) range else AnnotatedString.Range(link.styles?.style ?: SpanStyle(), range.start, range.end)
            }
        }
    } else {
        text
    }
    Text(
        text = displayed,
        modifier = if (layout == null) modifier else modifier.linkTaps(text, layout),
        color = color,
        style = style,
        fontWeight = fontWeight,
        maxLines = maxLines,
        overflow = overflow,
        inlineContent = inlineContent,
        onTextLayout = {
            layout?.value = it
            onTextLayout(it)
        },
    )
}

@Composable
private fun Modifier.linkTaps(text: AnnotatedString, layout: LayoutRef): Modifier {
    val prefetcher = LocalLinkPrefetcher.current
    val hasSelection = LocalHasSelection.current
    val uriHandler = LocalUriHandler.current
    fun activate(link: LinkAnnotation) {
        val listener = link.linkInteractionListener
        if (listener != null) {
            listener.onClick(link)
        } else if (link is LinkAnnotation.Url) {
            uriHandler.openUri(link.url)
        }
    }
    return semantics {
        customActions = text.getLinkAnnotations(0, text.length).map { range ->
            CustomAccessibilityAction(text.text.substring(range.start, range.end).trim()) {
                activate(range.item)
                true
            }
        }
    }.pointerInput(text, prefetcher, hasSelection, uriHandler) {
        awaitEachGesture {
            val down = awaitFirstDown()
            val link = text.linkAt(down.position, layout.value) ?: return@awaitEachGesture
            if (hasSelection()) return@awaitEachGesture
            if (link is LinkAnnotation.Url) prefetcher.prefetch(link.url)
            val up = waitForUpOrCancellation() ?: return@awaitEachGesture
            if (up.id != down.id || up.uptimeMillis - down.uptimeMillis >= viewConfiguration.longPressTimeoutMillis ||
                (up.position - down.position).getDistance() > viewConfiguration.touchSlop
            ) {
                return@awaitEachGesture
            }
            up.consume()
            activate(link)
        }
    }
}

private class LayoutRef {
    var value: TextLayoutResult? = null
}

/**
 * The link drawn under [position], or null where there is no link — or no text.
 *
 * `getOffsetForPosition` answers with the *nearest* offset rather than admitting a miss, so a press
 * in the margin past the end of a line comes back as that line's last character. The line's own
 * horizontal bounds are checked first, which is what keeps a tap on the empty half of a short line
 * from warming whatever link happens to end it.
 */
private fun AnnotatedString.linkAt(
    position: Offset,
    layout: TextLayoutResult?,
): LinkAnnotation? {
    val result = layout ?: return null
    val line = result.getLineForVerticalPosition(position.y)
    if (position.x < result.getLineLeft(line) || position.x > result.getLineRight(line)) return null
    if (position.y !in result.getLineTop(line)..result.getLineBottom(line)) return null
    // The nearest caret can be just past the final glyph of the link.
    val offset = result.getOffsetForPosition(position)
    val index = when {
        offset < length && result.getBoundingBox(offset).contains(position) -> offset
        offset > 0 && result.getBoundingBox(offset - 1).contains(position) -> offset - 1
        else -> return null
    }
    return getLinkAnnotations(index, index + 1).firstOrNull()?.item
}
