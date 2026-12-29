package io.github.plaza.core.net

/**
 * Reads a session out of the one cookie store the HTTP client and the sign-in browser share.
 *
 * Nothing here knows which store that is — [WebViewCookieStore] on Android's `CookieManager`, an
 * `NSHTTPCookieStorage` on Apple, a map in a test. What it does know is the site: which cookie
 * names mean signed in, which ones Cloudflare churns on its own schedule, and what a change in them
 * should cost. That is the half worth keeping off any one platform, and it is the whole of this
 * file.
 *
 * The class this was carved out of was `WebViewCookieJar`, which is an OkHttp `CookieJar` and
 * therefore could not come along; that name now belongs to the thin adapter beside the transport.
 */
class SessionCookies(
    private val config: SiteConfig,
    private val store: SessionCookieStore,
) {
    /**
     * What the store says about our access, reduced to what the app needs.
     *
     * Values never leave this class: callers get presence flags and opaque fingerprints, which is enough to
     * notice a change and not enough to leak a session.
     *
     * The two booleans match cookies by name; the fingerprint deliberately does not. Naming is the
     * one thing here we are guessing at — [SiteConfig.sessionCookieNames] is what a site is
     * *believed* to set, not something the app can prove — so the signal that *reloads content* is
     * kept independent of the guess. Get the name wrong and a label is wrong; the feed still
     * refreshes.
     */
    fun snapshot(): CookieSnapshot {
        // The two booleans and clearance set look everywhere a session or clearance can land; the
        // fingerprint stays on the one origin the app actually fetches from and tracks non-Cloudflare
        // site cookies only. See [SiteConfig.sessionUrls] for the first half, and the note below for
        // why mixing the second half's inputs — or `cf_clearance` — would be a mistake: the
        // fingerprint identifies the signed-in account for cache ownership, while clearance renewal
        // is tracked separately so passing a challenge refreshes content without wiping local state.
        val pairs = config.sessionUrls.flatMap(::cookiePairs)
        val clearances = pairs.filter { (name, value) -> name == CLEARANCE_COOKIE && value.isNotBlank() }
            .map { it.second.hashCode() }.toSet()
        return CookieSnapshot(
            // A present-but-empty cookie is how a sign-out looks on the wire, so the value has to be
            // checked. Exact name matching for the same reason `contains("session=")` was wrong: it
            // also matched a cookie called `xsession`.
            isSignedIn = pairs.any { (name, value) -> name in config.sessionCookieNames && value.isNotBlank() },
            hasClearance = clearances.isNotEmpty(),
            clearanceFingerprints = clearances,
            fingerprint =
            cookiePairs(config.baseUrl)
                .filterNot { (name, _) -> isCloudflareCookie(name) || isOurs(name) }
                .sortedBy { (name, _) -> name }
                .joinToString(";") { (name, value) -> "$name=$value" }
                .hashCode(),
        )
    }

    /** Cookie *names* only — used for diagnostics; values are never logged. */
    fun cookieNames(): List<String> = config.sessionUrls.flatMap(::cookiePairs).map { (name, _) -> name }

    /** See [SessionCookieStore.flush] for why this is worth calling by hand. */
    fun flush() {
        store.flush()
    }

    /**
     * Writes the site's own light/dark cookie, so that a request from this app looks like one from a
     * reader who has been on the site before.
     *
     * Here rather than beside the theme because this is the class that holds the one cookie jar, and
     * a jar is what this has to be written into: it is not a header a client can add — the WebView
     * and the HTTP client have to agree on it, and on Apple that agreement is a mirror rather than a
     * shared store. [SiteConfig.colorSchemeCookie] is why a colour is being written at all, and it is
     * the endpoint quirk documented there, not the colour, that makes this load-bearing.
     *
     * Flushed on the caller's behalf: on Android the store batches its writes, and the request that
     * needs this cookie can be the next line of a cold start.
     */
    fun applyColorScheme(dark: Boolean) {
        val cookie = config.colorSchemeCookie ?: return
        val value = if (dark) cookie.dark else cookie.light
        // Attributes the site's own switch writes too. `Max-Age` rather than a session cookie so the
        // next cold start does not have to reach this line before its first request does.
        store.setCookie(config.baseUrl, "${cookie.name}=$value; Path=/; Max-Age=$COLOR_SCHEME_MAX_AGE")
        store.flush()
    }

    /**
     * Expires every [SiteConfig.unreplayableCookies] entry the store holds for the site.
     *
     * Written as an expired cookie rather than removed by name because [SessionCookieStore] has no
     * per-name removal — `CookieManager` offers none — and an overwrite with `Max-Age=0` is how a
     * browser is told the same thing. Host-only and `Path=/`, which is how the site writes it.
     */
    fun dropUnreplayable() {
        if (config.unreplayableCookies.isEmpty()) return
        val held = cookiePairs(config.baseUrl).map { (name, _) -> name }.toSet()
        val present = config.unreplayableCookies.filter { it in held }
        if (present.isEmpty()) return
        present.forEach { name -> store.setCookie(config.baseUrl, "$name=; Path=/; Max-Age=0") }
        store.flush()
    }

    /** Whether a `Set-Cookie` header value names one of the cookies this app must not replay. */
    fun setsUnreplayable(setCookie: String?): Boolean =
        setCookie != null &&
            config.unreplayableCookies.any { name -> Regex("(^|[,;\\s])$name=").containsMatchIn(setCookie) }

    suspend fun clearSession() {
        store.removeAll()
        store.flush()
    }

    /**
     * True for the cookies Cloudflare manages on its own schedule: the bot-management cookie, the
     * per-visitor id, the challenge intermediates that churn on every tick of a live challenge, and
     * [CLEARANCE_COOKIE] itself.
     *
     * Excluding the challenge intermediates keeps a live challenge from firing cache invalidations
     * on every tick. Excluding [CLEARANCE_COOKIE] as well keeps [CookieSnapshot.fingerprint] tied
     * to the forum account rather than Cloudflare's clearance lifecycle: clearance updates are
     * tracked separately in [CookieSnapshot.clearanceFingerprints] so completing a challenge still
     * bumps session generation and refreshes content without wiping the account's cached threads,
     * read marks, reading positions, or collected metadata.
     */
    private fun isCloudflareCookie(name: String): Boolean =
        name.startsWith("__cf") || name.startsWith("_cf") || name.startsWith("cf_")

    private fun cookiePairs(url: String): List<Pair<String, String>> =
        store
            .cookieHeader(url)
            .orEmpty()
            .split(';')
            .mapNotNull { raw ->
                val entry = raw.trim()
                if (entry.isEmpty()) return@mapNotNull null
                val name = entry.substringBefore('=').trim()
                if (name.isEmpty()) null else name to entry.substringAfter('=', "").trim()
            }

    /**
     * True for a cookie this app wrote itself.
     *
     * Kept out of the fingerprint for the same reason as Cloudflare's noise, arrived at from the
     * other end: the fingerprint is what the feed reloads on, and a reader switching the app to dark
     * mode has learned nothing new about the site.
     */
    private fun isOurs(name: String): Boolean = name == config.colorSchemeCookie?.name

    private companion object {
        /** Cloudflare's proof that a human cleared the challenge. Bound to the UA, hence the shared one. */
        const val CLEARANCE_COOKIE = "cf_clearance"

        /** A year, which is what the site's own switch writes. */
        const val COLOR_SCHEME_MAX_AGE = 31_536_000
    }
}

/** What the shared cookie store says about our access to the site, without the secrets. */
data class CookieSnapshot(
    val isSignedIn: Boolean,
    val hasClearance: Boolean,
    /** Changes whenever a non-Cloudflare deciding cookie on the primary origin changes. */
    val fingerprint: Int,
    internal val clearanceFingerprints: Set<Int>,
)
