package io.github.plaza.core.net

/**
 * A scraped forum sits behind Cloudflare, and some of its boards require a signed-in account. Both
 * failures come back as a 200-with-HTML rather than a useful status code, so the body has to be
 * inspected.
 *
 * Pure logic on purpose: it is covered by JVM unit tests against captured fixtures. What counts as
 * which failure is [markers], because only the site knows its own wording.
 */
class ChallengeDetector(private val markers: PageMarkers) {

    /**
     * Returns the reason this response is unusable, or `null` when it carries real content.
     *
     * [url] selects route-specific refusals and the address to open for a challenge.
     */
    fun detect(
        html: String,
        statusCode: Int,
        headers: Map<String, String>,
        url: String,
        finalUrl: String = url,
    ): SiteError? {
        accessFailure(html, statusCode, headers, url, markers)?.let { return it }
        // The transport follows redirects. A guest search can finish with a successful foreign page.
        if (url != finalUrl && markers.searchPath != null && WebUrl.parse(url)?.path == markers.searchPath &&
            WebUrl.parse(finalUrl)?.host?.lowercase() in markers.guestSearchHosts
        ) {
            return SiteError.LoginRequired
        }
        if (statusCode in 200..299 && markers.content.any(html::contains)) return null

        // Before the login markers, not after: see [PageMarkers.levelRequired] — the two refusals
        // can share a phrase, and only the more specific one carries a level to show.
        markers.levelRequired.firstNotNullOfOrNull { it.find(html) }?.let { match ->
            return SiteError.LevelRequired(match.groupValues.getOrNull(1)?.toIntOrNull())
        }

        // A private thread has an ordinary signed-in frame and status 404.
        if (markers.privatePost.any { html.contains(it) }) return SiteError.PrivatePost

        if (markers.loginRequired.any { html.contains(it) }) return SiteError.LoginRequired

        if ((statusCode == 200 || statusCode == 404) &&
            markers.shortQuery.any(html::contains) &&
            markers.searchPath != null && WebUrl.parse(url)?.path == markers.searchPath
        ) {
            return SiteError.QueryTooShort
        }
        if (markers.rateLimit.any(html::contains)) return SiteError.RateLimited
        if (statusCode !in 200..299) return SiteError.Http(statusCode)
        if (markers.usablePage.any(html::contains)) return null

        return SiteError.Unparsable
    }
}

/** These refusals outrank endpoint-specific JSON, HTML and redirect handling. */
internal fun accessFailure(
    body: String,
    status: Int,
    headers: Map<String, String>,
    url: String,
    markers: PageMarkers,
): SiteError? {
    val mitigated = headers.entries.firstOrNull { it.key.equals("cf-mitigated", ignoreCase = true) }?.value
    return when {
        isChallengeAnswer(body, mitigated, markers) -> SiteError.Cloudflare(url)
        status == 429 -> SiteError.RateLimited
        status == 401 -> SiteError.LoginRequired
        else -> null
    }
}
