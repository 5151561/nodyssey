package io.github.nodyssey.ui.account

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import io.github.nodyssey.ui.common.shortMessage
import io.github.nodyssey.ui.common.siteErrorRecovery
import io.github.nodyssey.ui.common.snackbarDuration
import io.github.nodyssey.ui.postlist.toSiteError
import io.github.nodyssey.ui.resources.Res
import io.github.nodyssey.ui.resources.action_cancel
import io.github.plaza.core.net.SiteError
import io.github.plaza.core.net.SiteException
import io.github.plaza.designsys.component.TonalTagShape
import io.github.plaza.designsys.theme.LocalPlazaLayers
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/**
 * Something a sub-page needs to tell the user once, in a snackbar.
 */
sealed interface AccountMessage {
    data class Info(val textRes: StringResource) : AccountMessage

    data class Failure(val error: SiteError) : AccountMessage

    /**
     * The site's own sentence for a refusal it explained itself.
     *
     * Worth a variant of its own where the refusal is about *what the user typed* — blocking a name
     * that does not exist is answered by the site and by nothing we could infer from a status code.
     */
    data class Detail(val text: String) : AccountMessage
}

/** Turns a thrown load/save failure into something sayable. */
fun Throwable.toAccountMessage(): AccountMessage {
    if (this is SiteException && error is SiteError.Http) {
        detail?.let { return AccountMessage.Detail(it) }
    }
    return AccountMessage.Failure(toSiteError())
}

@Composable
internal fun accountMessageText(message: AccountMessage): String =
    when (message) {
        is AccountMessage.Info -> stringResource(message.textRes)
        is AccountMessage.Failure -> message.error.shortMessage()
        is AccountMessage.Detail -> message.text
    }

/**
 * The one snackbar every account sub-page says its news through.
 *
 * Each page used to run its own `showSnackbar(text)`, which said the right sentence and offered
 * nothing to press — so a setting refused by Cloudflare read as a statement of fact. The sentence is
 * still [accountMessageText]'s; what this adds is [siteErrorRecovery]'s button, and only a
 * [AccountMessage.Failure] has an error to derive one from. An 「已保存」 needs no button and a
 * refusal the site explained in its own words has none to offer.
 *
 * The recoveries are nullable and default to none: a page with no way to reach the sign-in page or
 * the web view passes nothing and shows no button, rather than one wired to a no-op.
 */
@Composable
internal fun AccountMessageSnackbar(
    message: AccountMessage?,
    snackbarHostState: SnackbarHostState,
    onShown: () -> Unit,
    onSignIn: (() -> Unit)? = null,
    onVerify: ((String) -> Unit)? = null,
    onRetry: (() -> Unit)? = null,
) {
    val text = message?.let { accountMessageText(it) }
    val error = (message as? AccountMessage.Failure)?.error
    val action = error?.let { siteErrorRecovery(it, onVerify = onVerify, onSignIn = onSignIn, onRetry = onRetry) }
    LaunchedEffect(message, text) {
        if (text == null) return@LaunchedEffect
        val result =
            snackbarHostState.showSnackbar(
                message = text,
                actionLabel = action?.label,
                duration = error?.let { snackbarDuration(it) } ?: SnackbarDuration.Short,
            )
        onShown()
        if (result == SnackbarResult.ActionPerformed) action?.onClick?.invoke()
    }
}

/**
 * The Local / Remote storage badge d6 puts beside every preference row.
 *
 * The site itself splits its settings by where they live — this browser or this account — and the
 * app keeps the distinction visible because it changes what the user should expect: a Local row is
 * instant and this-device-only, a Remote row follows the account. Monospace, like the design, so it
 * reads as a technical annotation rather than part of the row's title.
 */
@Composable
internal fun StorageBadge(
    local: Boolean,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = TonalTagShape,
        color =
        if (local) {
            LocalPlazaLayers.current.inset
        } else {
            MaterialTheme.colorScheme.primaryContainer
        },
        contentColor =
        if (local) {
            MaterialTheme.colorScheme.onSurfaceVariant
        } else {
            MaterialTheme.colorScheme.onPrimaryContainer
        },
        border =
        if (local) {
            androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        } else {
            null
        },
        modifier = modifier,
    ) {
        Text(
            text = if (local) "Local" else "Remote",
            style =
            MaterialTheme.typography.labelSmall.copy(
                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
            ),
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
        )
    }
}

/**
 * The second confirmation every high-risk action on these screens goes through.
 *
 * 8g deliberately gives none of these a switch: a mis-tapped toggle that rebinds two-factor auth or
 * changes a password is unrecoverable from inside the app, so each one is a page you have to reach and
 * then a dialog you have to read. [destructive] tints the confirm action for the ones that delete.
 */
@Composable
internal fun HighRiskDialog(
    icon: ImageVector,
    title: String,
    body: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    destructive: Boolean = false,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        // AlertDialog centres both icon and title on its own once an icon is present, which is the
        // layout the design shows; there is nothing to override here.
        icon = { Icon(icon, contentDescription = null) },
        title = { Text(title) },
        text = { Text(body, style = MaterialTheme.typography.bodyMedium) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(
                    confirmLabel,
                    color =
                    if (destructive) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(Res.string.action_cancel)) }
        },
        shape = MaterialTheme.shapes.extraLarge,
    )
}
