package io.github.nodyssey.core.html

import com.fleeksoft.ksoup.Ksoup
import com.fleeksoft.ksoup.nodes.Document
import com.fleeksoft.ksoup.nodes.TextNode
import io.github.nodyssey.core.NodeSeekSite

/**
 * Parses a page NodeSeek served, and undoes the one rewrite Cloudflare performs on the way out.
 *
 * Every page parser goes through here rather than calling Ksoup directly, so that a new parser gets
 * the repair without having to know it exists.
 */
internal object SiteHtml {

    fun parse(html: String): Document {
        val document = Ksoup.parse(html, NodeSeekSite.BASE_URL)
        val hasProtectedHref = html.contains(EMAIL_PROTECTION_PATH)
        val hasCfEmail = html.contains(CF_EMAIL_ATTR)
        if (hasProtectedHref || hasCfEmail) {
            restoreEmails(document, hasProtectedHref, hasCfEmail)
        }
        return document
    }

    /**
     * Parses only the main content column (`#nsk-body-left` up to `#nsk-right-panel-container` or
     * `<footer>`) when a full NodeSeek page is passed, avoiding Ksoup tokenization and DOM
     * allocation for `<head>`, `<header>`, SVG icon sprites, sidebars, footer, and inline scripts.
     *
     * Falls back seamlessly to [parse] for minimal HTML fragments or reshaped layouts.
     */
    fun parseMainBody(html: String): Document {
        val slice = sliceMainBody(html) ?: html
        return parse(slice)
    }

    private fun sliceMainBody(html: String): String? {
        val start =
            html.indexOf(BODY_LEFT_DOUBLE_QUOTE).takeIf { it >= 0 }
                ?: html.indexOf(BODY_LEFT_SINGLE_QUOTE).takeIf { it >= 0 }
                ?: return null
        val end =
            html.indexOf(RIGHT_PANEL_DOUBLE_QUOTE, start).takeIf { it > start }
                ?: html.indexOf(RIGHT_PANEL_SINGLE_QUOTE, start).takeIf { it > start }
                ?: html.indexOf(FOOTER_OPEN, start).takeIf { it > start }
                ?: return null
        return html.substring(start, end)
    }

    private const val BODY_LEFT_DOUBLE_QUOTE = "<div id=\"nsk-body-left\""
    private const val BODY_LEFT_SINGLE_QUOTE = "<div id='nsk-body-left'"
    private const val RIGHT_PANEL_DOUBLE_QUOTE = "<div id=\"nsk-right-panel-container\""
    private const val RIGHT_PANEL_SINGLE_QUOTE = "<div id='nsk-right-panel-container'"
    private const val FOOTER_OPEN = "<footer"

    /**
     * Cloudflare's Email Address Obfuscation, undone.
     *
     * The site is behind Cloudflare with that feature on, so an email address an author typed
     * reaches us as `<span class="__cf_email__" data-cfemail="…">[email&#160;protected]</span>` —
     * the address itself is only in the attribute, XOR'd against its own first byte. A browser never
     * shows the placeholder because Cloudflare injects `/cdn-cgi/scripts/…/email-decode.min.js`,
     * which swaps every one of those elements back for the address before the reader sees the page.
     * We render the markup natively and run none of the page's JavaScript, so without this the
     * placeholder is what the reader gets — which is why every address in the app read
     * `[email protected]` while the same post on the web showed the address as plain text.
     *
     * The same feature rewrites `mailto:` hrefs, so both of Cloudflare's shapes are undone here in
     * the order its own script undoes them: the href first, then the element itself. An address the
     * author wrote as a link carries both, and ends up as text either way — the placeholder is what
     * the anchor says, and an anchor reading `[email protected]` is worth less than the address.
     */
    private fun restoreEmails(
        document: Document,
        hasProtectedHref: Boolean,
        hasCfEmail: Boolean,
    ) {
        if (hasProtectedHref) {
            for (anchor in document.select("a[href^=$EMAIL_PROTECTION_PATH]")) {
                val href = anchor.attr("href")
                val address = decodeCfEmail(href.substringAfter('#', missingDelimiterValue = "")) ?: continue
                // The author's own link text is kept: this branch is the `[联系我](mailto:…)` case, where
                // the address is the destination rather than the words on the page.
                anchor.attr("href", "mailto:$address")
            }
        }
        if (hasCfEmail) {
            for (element in document.select("[$CF_EMAIL_ATTR]")) {
                val address = decodeCfEmail(element.attr(CF_EMAIL_ATTR)) ?: continue
                // Replaced by bare text, not by a `mailto:` link, because that is what the site's own
                // page ends up as: the authors write the address in running text, and Cloudflare's
                // script puts a text node back exactly where the placeholder stood.
                element.replaceWith(TextNode(address))
            }
        }
    }

    /** What Cloudflare puts in an obfuscated `mailto:` href, with the payload in the fragment. */
    private const val EMAIL_PROTECTION_PATH = "/cdn-cgi/l/email-protection"
    private const val CF_EMAIL_ATTR = "data-cfemail"

    /**
     * `data-cfemail` is hex: the first byte is the key, every byte after it is one byte of the
     * address XOR'd with that key. Bytes rather than chars because the payload is UTF-8 — the
     * site's script reads it the same way, and an address on a non-ASCII domain would otherwise
     * come back as mojibake.
     *
     * @return null for anything that is not a well-formed payload, which leaves the element alone
     *   rather than putting a garbled string where an address was.
     */
    private fun decodeCfEmail(hex: String): String? {
        val len = hex.length
        if (len < 4 || (len and 1) != 0) return null
        val keyHi = hexValue(hex[0])
        val keyLo = hexValue(hex[1])
        if (keyHi < 0 || keyLo < 0) return null
        val key = (keyHi shl 4) or keyLo

        val bytes = ByteArray((len - 2) ushr 1)
        var outIndex = 0
        var i = 2
        while (i < len) {
            val hi = hexValue(hex[i])
            val lo = hexValue(hex[i + 1])
            if (hi < 0 || lo < 0) return null
            bytes[outIndex++] = (((hi shl 4) or lo) xor key).toByte()
            i += 2
        }
        return bytes.decodeToString()
    }

    private fun hexValue(c: Char): Int =
        when (c) {
            in '0'..'9' -> c - '0'
            in 'a'..'f' -> c - 'a' + 10
            in 'A'..'F' -> c - 'A' + 10
            else -> -1
        }
}
