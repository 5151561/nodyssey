package io.github.plaza.core.net

/** Reads account ownership and Cloudflare clearance from the browser's shared cookie store. */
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
     * Prefer the request origin. Only fall back to another trusted host when it alone
     * carries a session. Read each host once so sign-in and ownership agree.
     */
    fun snapshot(): CookieSnapshot {
        val origins = (listOf(config.baseUrl) + config.sessionUrls).distinct().map(::cookiePairs)
        val signedInOrigin = origins.firstOrNull { cookies ->
            cookies.any { (name, value) -> name in config.sessionCookieNames && value.isNotBlank() }
        }
        val pairs = origins.flatten()
        val clearances = pairs.filter { (name, value) -> name == CLEARANCE_COOKIE && value.isNotBlank() }
            .map { it.second.hashCode() }.toSet()
        val origin = (signedInOrigin ?: origins.first())
            .filterNot { (name, _) -> isOurs(name) || (name != CLEARANCE_COOKIE && isCloudflareCookie(name)) }
            .sortedBy { it.first }
        fun fingerprint(entries: List<Pair<String, String>>) =
            entries.joinToString(";") { (name, value) -> "$name=$value" }.hashCode()

        return CookieSnapshot(
            isSignedIn = signedInOrigin != null,
            hasClearance = clearances.isNotEmpty(),
            clearanceFingerprints = clearances,
            fingerprint = fingerprint(origin.filterNot { it.first == CLEARANCE_COOKIE }),
            // Only a primary-origin session can prove ownership of a clearance-inclusive hash.
            legacyFingerprint = if (signedInOrigin === origins.first()) {
                fingerprint(origin)
            } else {
                null
            },
        )
    }

    /** Cookie *names* only — used for diagnostics; values are never logged. */
    fun cookieNames(): List<String> = config.sessionUrls.flatMap(::cookiePairs).map { (name, _) -> name }

    /** See [SessionCookieStore.flush] for why this is worth calling by hand. */
    fun flush() {
        store.flush()
    }

    /** Flush immediately so the first request after a cold start uses the selected theme. */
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

    /** Clearance changes refresh content without invalidating the account's cached reading history. */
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

    /** An app theme change must not invalidate the session. */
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
    /** Changes whenever a non-Cloudflare deciding cookie on the selected origin changes. */
    val fingerprint: Int,
    internal val clearanceFingerprints: Set<Int>,
    internal val legacyFingerprint: Int? = null,
)
