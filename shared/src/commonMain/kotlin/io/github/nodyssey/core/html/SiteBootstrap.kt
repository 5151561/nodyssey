package io.github.nodyssey.core.html

import com.fleeksoft.ksoup.nodes.Document
import io.github.plaza.core.net.SiteError
import io.github.plaza.core.net.SiteException
import kotlin.io.encoding.Base64

/**
 * The base64 `__config__` record NodeSeek server-renders into every page.
 *
 * `<script id="temp-script">` carries the whole signed-in context — a `user` object
 * (`member_id`, `member_name`, `email`, `phone`, `telegram_id`, `coin`, `stardust`, `rank`, `roles`),
 * the category table, `commmentPerPage` — and an inline script decodes it into `window.__config__`
 * and then removes the element.
 *
 * It is not a convenience: several of those values exist nowhere else. The site's own settings page
 * reads the account's email and whether Telegram is bound straight off this object, because no
 * endpoint returns them.
 */
internal object SiteBootstrap {
    private const val ELEMENT_ID = "temp-script"

    /**
     * The decoded JSON text of `__config__`.
     *
     * A page with no bootstrap element is how the site looks to a signed-out visitor, not how a
     * redesign would look — a redesign would still carry *something* where the account was — so that
     * case is [SiteError.LoginRequired] rather than [SiteError.Unparsable].
     */
    fun decode(html: String): String {
        val encoded = extractEncodedText(html)
        if (encoded.isEmpty()) throw SiteException(SiteError.LoginRequired)

        return try {
            decodeBase64(encoded)
        } catch (exception: IllegalArgumentException) {
            throw SiteException(SiteError.Unparsable, exception)
        }
    }

    /**
     * String-level counterpart of [decodeOrNull] that avoids building a full Ksoup DOM when the
     * caller only needs the `__config__` payload (or wants to read it before parsing a sliced body).
     */
    internal fun decodeOrNull(html: String): String? {
        val encoded = extractEncodedText(html)
        if (encoded.isEmpty()) return null
        return try {
            decodeBase64(encoded)
        } catch (exception: IllegalArgumentException) {
            null
        }
    }

    /**
     * The same payload for callers that can do without it.
     *
     * [decode] speaks for pages whose *only* reason to exist is the account — a settings page with no
     * bootstrap element has failed. A post page has not: it renders for signed-out readers too, and it
     * carries content worth showing whether or not the blob came with it. Those callers want null,
     * not an exception that would throw the article away along with the counts.
     *
     * `internal` where [decode] is public, and the difference is the parameter: this one takes an
     * already-parsed `Document`, a Ksoup type that an `implementation` dependency keeps off every
     * consumer's compile classpath. [decode] takes a string of HTML and is what the app calls.
     */
    internal fun decodeOrNull(document: Document): String? {
        val encoded = encodedText(document)
        if (encoded.isEmpty()) return null
        return try {
            decodeBase64(encoded)
        } catch (exception: IllegalArgumentException) {
            null
        }
    }

    private fun extractEncodedText(html: String): String {
        // Fast path: NodeSeek always emits lowercase `<script id="temp-script"...>...</script>`.
        // Using case-sensitive `indexOf` hits the JVM's vectorized intrinsic instead of Kotlin's
        // per-char `ignoreCase` loop over ~100 KB of HTML and Base64 payload.
        extractFast(html, ignoreCase = false)?.let { return it }
        // Only fall back to case-insensitive scan if the exact lowercase token wasn't found as a
        // `<script>` tag (e.g. hand-crafted uppercase test HTML).
        if (html.indexOf(ELEMENT_ID, ignoreCase = false) < 0) {
            extractFast(html, ignoreCase = true)?.let { return it }
        }
        return ""
    }

    private fun extractFast(html: String, ignoreCase: Boolean): String? {
        var searchFrom = 0
        val len = html.length
        while (searchFrom < len) {
            val idIdx = html.indexOf(ELEMENT_ID, searchFrom, ignoreCase = ignoreCase)
            if (idIdx < 0) return null
            val afterId = idIdx + ELEMENT_ID.length
            // Scan backwards for the opening '<' of the tag without crossing '>'.
            var tagStart = idIdx - 1
            while (tagStart >= 0 && html[tagStart] != '<' && html[tagStart] != '>') {
                tagStart--
            }
            if (tagStart >= 0 && html[tagStart] == '<' && isScriptOpenTag(html, tagStart)) {
                val tagEnd = html.indexOf('>', afterId)
                if (tagEnd > afterId && isIdAttributeValue(html, tagStart, idIdx, afterId)) {
                    val closeStart =
                        html.indexOf("</script", tagEnd + 1, ignoreCase = false).takeIf { it >= 0 }
                            ?: html.indexOf("</script", tagEnd + 1, ignoreCase = true)
                    if (closeStart >= tagEnd + 1) {
                        return html.substring(tagEnd + 1, closeStart).trim()
                    }
                }
            }
            searchFrom = afterId
        }
        return null
    }

    private fun isScriptOpenTag(html: String, tagStart: Int): Boolean {
        val afterName = tagStart + 7 // "<script".length
        if (afterName >= html.length) return false
        return html.regionMatches(tagStart, "<script", 0, 7, ignoreCase = true) &&
            html[afterName].isWhitespace()
    }

    private fun isIdAttributeValue(
        html: String,
        tagStart: Int,
        idIdx: Int,
        afterId: Int,
    ): Boolean {
        var before = idIdx - 1
        var quote: Char? = null
        if (before > tagStart && (html[before] == '"' || html[before] == '\'')) {
            quote = html[before]
            before--
        }
        if (quote != null) {
            if (afterId >= html.length || html[afterId] != quote) return false
        } else if (afterId < html.length && !html[afterId].isWhitespace() && html[afterId] != '>') {
            return false
        }
        while (before > tagStart && html[before].isWhitespace()) before--
        if (before <= tagStart || html[before] != '=') return false
        before--
        while (before > tagStart && html[before].isWhitespace()) before--
        if (before - 2 < tagStart) return false
        return html.regionMatches(before - 1, "id", 0, 2, ignoreCase = true) &&
            html[before - 2].isWhitespace()
    }

    private fun encodedText(document: Document): String = document.getElementById(ELEMENT_ID)?.data()?.trim().orEmpty()

    /**
     * `kotlin.io.encoding.Base64` rather than `java.util.Base64`: same RFC 4648 alphabet, no JVM.
     *
     * [Base64.PaddingOption.PRESENT_OPTIONAL] is not a relaxation, it is what the Java decoder did —
     * that one accepts a payload with the trailing `=` and one without. `btoa`, which is what writes
     * this element, always pads, so the difference has never shown up in a capture; matching it
     * anyway keeps a hand-trimmed blob from becoming an [SiteError.Unparsable] it never was.
     */
    private val base64 = Base64.withPadding(Base64.PaddingOption.PRESENT_OPTIONAL)

    private fun decodeBase64(encoded: String): String = base64.decode(encoded).decodeToString()
}
