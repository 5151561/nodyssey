package io.github.nodyssey.data.session

import io.github.nodyssey.core.net.ForumReads
import io.github.plaza.core.net.SessionCookies
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Publish cookie changes explicitly so a WebView challenge in progress cannot trigger feed reloads. */
class SessionRepository(
    private val cookies: SessionCookies,
) {
    val reads = ForumReads()
    private val _state = MutableStateFlow(read())

    val state: StateFlow<SessionState> = _state.asStateFlow()

    /** Poll without publishing a new generation while verification is in progress. */
    fun peek(): SessionState {
        val current = _state.value
        return read().copy(generation = current.generation, clearanceGeneration = current.clearanceGeneration)
    }

    fun applyColorScheme(dark: Boolean) {
        cookies.applyColorScheme(dark)
    }

    /** Re-reads the cookie store, publishes what it says, and persists it. */
    fun sync(): SessionState {
        // Before the read, because the in-app browser shares the store and deposits the site's
        // list-order cookie whenever it opens a list page — see [SiteConfig.unreplayableCookies].
        cookies.dropUnreplayable()
        val snapshot = read()
        val current = _state.value
        // Clearance changes refresh content independently of account ownership.
        // Compare the published flags too, even if two cookie sets hash to the same value.
        if (snapshot.fingerprint == current.fingerprint &&
            snapshot.isSignedIn == current.isSignedIn &&
            snapshot.hasClearance == current.hasClearance &&
            snapshot.clearanceFingerprints == current.clearanceFingerprints
        ) {
            return current
        }
        // Persist immediately: the cookie that just arrived is the entire point of the WebView,
        // and it usually came from an XHR, so no page load will flush it for us.
        cookies.flush()
        reads.onSessionChanged()
        _state.value = snapshot.copy(
            generation = current.generation + 1,
            clearanceGeneration = if (snapshot.hasNewClearanceSince(current)) {
                current.generation + 1
            } else {
                current.clearanceGeneration
            },
        )
        return _state.value
    }

    /** Android may report sign-in success before CookieManager finishes writing the session. */
    suspend fun syncAwaitingSession(): SessionState {
        repeat(SESSION_SETTLE_ATTEMPTS - 1) {
            val state = sync()
            if (state.isSignedIn) return state
            delay(SESSION_SETTLE_MILLIS)
        }
        return sync()
    }

    // Suspend because [SessionCookies.clearSession] only returns once the store is actually empty —
    // the [sync] on the next line is a re-read, and re-reading before the removal lands published
    // nothing (the fingerprint had not changed yet), which looked like a sign-out that did not take.
    suspend fun signOut(clearData: suspend () -> Unit = {}) {
        reads.duringSignOut {
            clearData()
            cookies.clearSession()
        }
        sync()
    }

    private fun read(): SessionState {
        val snapshot = cookies.snapshot()
        return SessionState(
            isSignedIn = snapshot.isSignedIn,
            hasClearance = snapshot.hasClearance,
            fingerprint = snapshot.fingerprint,
            legacyFingerprint = snapshot.legacyFingerprint,
            clearanceFingerprints = snapshot.clearanceFingerprints,
        )
    }

    private companion object {
        /** Enough that a write which is merely slow has landed; few enough to stay imperceptible. */
        const val SESSION_SETTLE_ATTEMPTS = 4

        const val SESSION_SETTLE_MILLIS = 120L
    }
}

data class SessionState(
    val isSignedIn: Boolean = false,
    val hasClearance: Boolean = false,
    /** Opaque; only equality matters. See [SessionCookies.snapshot]. */
    val fingerprint: Int = 0,
    /**
     * Bumped every time the deciding cookies change.
     *
     * Reloads key on this rather than on [isSignedIn], because clearing a Cloudflare challenge
     * changes what the site will serve without changing who we are.
     */
    val generation: Int = 0,
    internal val clearanceFingerprints: Set<Int> = emptySet(),
    /** Last published issuance, so a returning screen can distinguish Back from success. */
    val clearanceGeneration: Int = 0,
    internal val legacyFingerprint: Int? = null,
) {
    fun hasNewClearanceSince(previous: SessionState): Boolean =
        hasClearance && clearanceFingerprints.any { it !in previous.clearanceFingerprints }
}
