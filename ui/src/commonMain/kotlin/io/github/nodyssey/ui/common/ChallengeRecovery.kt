package io.github.nodyssey.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.nodyssey.core.NodeSeekSite
import io.github.nodyssey.data.session.SessionState
import io.github.plaza.core.AppClock
import io.github.plaza.core.net.SiteError
import kotlinx.coroutines.flow.StateFlow

internal val LocalChallengeRecovery = compositionLocalOf<ChallengeRecovery?> { null }

/** Only visible read failures ask for a WebView. Workers and write failures never enter this path. */
internal class ChallengeRecovery(
    val session: StateFlow<SessionState>,
    private val clock: AppClock,
    private val open: (String) -> Unit,
) {
    private var lastAttempt: Long? = null

    fun request(url: String, manual: Boolean = false) {
        if (!url.startsWith(NodeSeekSite.BASE_URL + "/") && url != NodeSeekSite.BASE_URL) return
        val now = clock.nowMillis()
        if (!manual && lastAttempt?.let { now - it in 0L until 30_000L } == true) return
        lastAttempt = now
        open(url)
    }

    fun closed() {
        lastAttempt = clock.nowMillis()
    }
}

/**
 * Navigation disposes the covered screen. Save only the generation it saw, never a callback or
 * cookie. On return, wait for publication (the final WebKit cookie copy can finish after Back).
 */
@Composable
internal fun rememberChallengeAction(
    error: SiteError.Cloudflare,
    onVerify: (String) -> Unit,
    retry: (() -> Unit)?,
): () -> Unit {
    val recovery = LocalChallengeRecovery.current ?: return { onVerify(error.url) }
    val session by recovery.session.collectAsStateWithLifecycle()
    var attempted by rememberSaveable(error.url) { mutableStateOf(false) }
    var observed by rememberSaveable(error.url) { mutableStateOf(session.generation) }
    LifecycleResumeEffect(error.url, session.generation) {
        if (session.hasClearance && session.clearanceGeneration > observed) {
            observed = session.generation
            attempted = true
            retry?.invoke()
        } else if (!attempted) {
            attempted = true
            recovery.request(error.url)
        }
        onPauseOrDispose { }
    }
    return { recovery.request(error.url, manual = true) }
}
