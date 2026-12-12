package io.github.nodyssey.ui.login

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import io.github.nodyssey.data.session.SessionRepository
import io.github.plaza.core.net.UserAgent

/**
 * The desktop target opens the system browser and cannot access its sign-in cookies.
 */
@Composable
actual fun WebViewRoute(
    url: String,
    title: String,
    goal: WebViewGoal,
    session: SessionRepository,
    userAgent: UserAgent,
    onOpenExternal: (String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier,
    isBound: (suspend () -> Boolean)?,
) {
    LaunchedEffect(url) {
        onOpenExternal(url)
        onClose()
    }
}
