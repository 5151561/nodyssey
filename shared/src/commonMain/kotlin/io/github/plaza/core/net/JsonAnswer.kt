package io.github.plaza.core.net

/** A JSON field may quote the entire challenge page, including its script. */
fun isChallengeAnswer(
    body: String,
    cfMitigated: String?,
    markers: PageMarkers? = null,
): Boolean {
    if (cfMitigated?.trim()?.equals("challenge", ignoreCase = true) == true) return true
    if (!isHtmlAnswer(body) || markers?.usablePage?.any(body::contains) == true) return false
    return (markers?.challenge ?: CLOUDFLARE_CHALLENGE_MARKERS).any(body::contains)
}

/**
 * Whether the answer is a web page rather than data.
 *
 * Checked *after* the status, never before it: a 403 that carries a page is still a 403, and the
 * recovery the reader needs for it is the one the status names. What is left for this to catch is
 * the case with no status to speak for it — a 200 carrying a page.
 */
fun isHtmlAnswer(body: String): Boolean = body.trimStart { it.isWhitespace() || it == '\uFEFF' }.startsWith("<")

/**
 * The `<title>` of a page that arrived where data was expected, for the message that reports it.
 *
 * Read with a substring rather than a parser because it is a diagnostic, not content: `NodeSeek`
 * says the SPA shell came back, `Just a moment...` says it really was Cloudflare after all, and
 * either one turns "some endpoint is broken" into a name.
 */
fun htmlTitle(body: String): String? {
    val open = body.indexOf("<title", ignoreCase = true).takeIf { it >= 0 } ?: return null
    val start = body.indexOf('>', open).takeIf { it > 0 }?.plus(1) ?: return null
    val end = body.indexOf("</title", start, ignoreCase = true).takeIf { it > start } ?: return null
    return body.substring(start, end).trim().take(MAX_TITLE).ifBlank { null }
}

private const val MAX_TITLE = 60
