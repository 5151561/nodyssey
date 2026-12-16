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
     * [url] is the address that was requested, and it is here for one case: a challenge is cleared
     * by opening the refused address in a web view, and only the caller knows what that was. See
     * [SiteError.Cloudflare].
     */
    fun detect(html: String, statusCode: Int, headers: Map<String, String>, url: String): SiteError? {
        val mitigated = headers.entries.firstOrNull { it.key.equals("cf-mitigated", ignoreCase = true) }?.value
        if (isChallengeAnswer(html, mitigated, markers)) return SiteError.Cloudflare(url)
        if (statusCode == 429) return SiteError.RateLimited
        if (statusCode == 401) return SiteError.LoginRequired
        if (statusCode in 200..299 && markers.content.any(html::contains)) return null

        // Before the login markers, not after: see [PageMarkers.levelRequired] — the two refusals
        // can share a phrase, and only the more specific one carries a level to show.
        markers.levelRequired.firstNotNullOfOrNull { it.find(html) }?.let { match ->
            return SiteError.LevelRequired(match.groupValues.getOrNull(1)?.toIntOrNull())
        }

        // Beside the level wall and for the same reason: the page it arrives on is an ordinary
        // signed-in frame carrying `id="nsk-body"`, so anything checked after [markers.usablePage]
        // would never see it. Its 404 is invisible for the same reason.
        if (markers.privatePost.any { html.contains(it) }) return SiteError.PrivatePost

        if (markers.loginRequired.any { html.contains(it) }) return SiteError.LoginRequired

        if (statusCode == 403 || statusCode in 500..599) return SiteError.Http(statusCode)

        // Some site refusals (including short searches) use a 404 page with a normal frame.
        if (markers.usablePage.any(html::contains)) return null

        if (markers.rateLimit.any(html::contains)) return SiteError.RateLimited

        if (statusCode !in 200..299) return SiteError.Http(statusCode)

        return SiteError.Unparsable
    }
}
