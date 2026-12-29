package io.github.nodyssey.ui.postdetail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.nodyssey.data.FreeChickenLegs
import io.github.nodyssey.model.PostContent
import io.github.nodyssey.model.ReactionAction
import io.github.nodyssey.model.countOf
import io.github.nodyssey.model.hasSpent
import io.github.nodyssey.ui.common.LocalUserNotes
import io.github.nodyssey.ui.common.NodeSeekIcons
import io.github.nodyssey.ui.common.PlazaSheet
import io.github.nodyssey.ui.common.describedAsLoading
import io.github.nodyssey.ui.resources.Res
import io.github.nodyssey.ui.resources.action_cancel
import io.github.nodyssey.ui.resources.chicken_dialog_body
import io.github.nodyssey.ui.resources.chicken_dialog_body_free
import io.github.nodyssey.ui.resources.chicken_dialog_confirm
import io.github.nodyssey.ui.resources.chicken_dialog_title
import io.github.nodyssey.ui.resources.dislike_dialog_body
import io.github.nodyssey.ui.resources.dislike_dialog_confirm
import io.github.nodyssey.ui.resources.dislike_dialog_title
import io.github.nodyssey.ui.resources.post_body_copied
import io.github.nodyssey.ui.resources.post_copy_body
import io.github.nodyssey.ui.resources.post_edit_action
import io.github.nodyssey.ui.resources.post_floor_actions
import io.github.nodyssey.ui.resources.post_quote_floor
import io.github.nodyssey.ui.resources.post_reaction_chicken
import io.github.nodyssey.ui.resources.post_reaction_cost
import io.github.nodyssey.ui.resources.post_reaction_dislike
import io.github.nodyssey.ui.resources.post_reaction_free
import io.github.nodyssey.ui.resources.post_reaction_free_today
import io.github.nodyssey.ui.resources.post_reaction_irreversible
import io.github.nodyssey.ui.resources.post_reaction_like
import io.github.nodyssey.ui.resources.post_reaction_spent
import io.github.nodyssey.ui.resources.post_reply_to
import io.github.nodyssey.ui.resources.post_share_image
import io.github.nodyssey.ui.resources.user_note_action
import io.github.plaza.designsys.component.GroupedListItem
import io.github.plaza.designsys.component.PlazaIcons
import io.github.plaza.designsys.component.PlazaSpinner
import io.github.plaza.designsys.component.QuotePreview
import io.github.plaza.designsys.component.TonalTile
import io.github.plaza.designsys.component.UserAvatar
import io.github.plaza.designsys.component.rememberClipboardCopy
import io.github.plaza.designsys.theme.LocalPlazaLayers
import io.github.plaza.designsys.theme.Sizes
import io.github.plaza.designsys.theme.Spacing
import io.github.plaza.designsys.theme.TABULAR_FIGURES
import io.github.plaza.designsys.theme.cardBorderStroke
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/**
 * 点赞 or 投喂 on the opening post: a tonal pill, filled solid once spent.
 *
 * Spent is drawn, not merely disabled. These marks cannot be undone, so the row has to answer "did I
 * already do this?" at a glance — and in colour rather than by being greyed, because greyed is also
 * what an unusable button looks like to a signed-out reader.
 */
@Composable
internal fun ReactionPill(
    action: ReactionAction,
    text: String,
    spent: Boolean,
    pending: Boolean,
    onClick: (() -> Unit)?,
) {
    val scheme = MaterialTheme.colorScheme
    val layers = LocalPlazaLayers.current
    // 点赞 wears the primary tone and 投喂 the page's inset grey, as 1b draws them; spent turns
    // each to its own filled colour — the same tertiary 投喂 wears on the 1c panel.
    val (container, content) =
        when (action) {
            ReactionAction.Upvote ->
                if (spent) scheme.primary to scheme.onPrimary else scheme.primaryContainer to scheme.onPrimaryContainer

            else ->
                if (spent) scheme.tertiaryContainer to scheme.onTertiaryContainer else layers.inset to scheme.onSurface
        }
    FilledTonalButton(
        onClick = onClick ?: {},
        enabled = onClick != null && !spent && !pending,
        colors =
        ButtonDefaults.filledTonalButtonColors(
            containerColor = container,
            contentColor = content,
            disabledContainerColor = if (spent) container else container.copy(alpha = DISABLED_PILL_ALPHA),
            disabledContentColor = if (spent) content else content.copy(alpha = DISABLED_PILL_ALPHA),
        ),
        border = layers.cardBorderStroke,
        shape = MaterialTheme.shapes.medium,
        contentPadding = PaddingValues(horizontal = 10.dp),
        // Shorter than Material's 40dp button, as 2b draws the row; the target is still 48dp.
        modifier = Modifier.height(ReactionPillHeight),
    ) {
        if (pending) {
            PlazaSpinner(
                modifier = Modifier.describedAsLoading(),
                strokeWidth = 2.dp,
                size = 16.dp,
            )
        } else {
            Icon(action.icon(), contentDescription = stringResource(action.labelRes()), modifier = Modifier.size(16.dp))
        }
        if (text.isNotEmpty()) {
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp, fontFeatureSettings = TABULAR_FIGURES),
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 5.dp),
            )
        }
    }
}

/** ⋯ — the way into a floor's 1c panel that does not depend on knowing about the long press. */
@Composable
internal fun FloorMoreButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    iconSize: Dp = 18.dp,
) {
    IconButton(onClick = onClick, modifier = modifier) {
        Icon(
            PlazaIcons.MoreHoriz,
            contentDescription = stringResource(Res.string.post_floor_actions),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(iconSize),
        )
    }
}

/**
 * A reply's foot, a step under Material's 40dp buttons as 2b draws it: 28dp of paint, which Compose
 * still hit-tests at 48dp, so a two-line reply is not mostly foot.
 */
internal val FootHeight = 28.dp

internal val FootIconSize = 16.dp

/** The foot's buttons' own inset — also how far the row is pulled back to put the first icon on the margin. */
internal val FootButtonInset = Spacing.sm

internal val FootButtonPadding = PaddingValues(horizontal = FootButtonInset)

@Composable
internal fun footLabelStyle(): TextStyle =
    MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium, fontFeatureSettings = TABULAR_FIGURES)

internal val PRIMARY_REACTIONS = listOf(ReactionAction.Upvote, ReactionAction.ChickenLeg)

private val ReactionPillHeight = 30.dp

private const val DISABLED_PILL_ALPHA = 0.5f

/** Each mark's glyph, wherever it is drawn — the row, the pill, the 1c tile. */
internal fun ReactionAction.icon(): ImageVector =
    when (this) {
        ReactionAction.Upvote -> Icons.Default.ThumbUp
        ReactionAction.ChickenLeg -> NodeSeekIcons.ChickenLeg
        ReactionAction.Dislike -> PlazaIcons.ThumbDown
    }

internal fun ReactionAction.labelRes(): StringResource =
    when (this) {
        ReactionAction.Upvote -> Res.string.post_reaction_like
        ReactionAction.ChickenLeg -> Res.string.post_reaction_chicken
        ReactionAction.Dislike -> Res.string.post_reaction_dislike
    }

@Composable
internal fun QuietReaction(
    icon: ImageVector,
    label: StringResource,
    count: String,
    onClick: (() -> Unit)? = null,
    spent: Boolean = false,
    pending: Boolean = false,
    /**
     * On, and still tappable — which is what makes it not [spent].
     *
     * Collection is the only reversible thing on this row, so it needs the "already done" colour
     * without the "and that is final" disabling. Folding it into [spent] would leave a reader who
     * collected a thread unable to un-collect it.
     */
    selected: Boolean = false,
    /** A reply's foot rather than the opening post's row: see [FootHeight]. */
    compact: Boolean = false,
) {
    /*
     * Spent is drawn, not merely disabled. These three cannot be undone, so the row has to answer
     * "did I already do this?" at a glance — and it has to answer it in colour rather than by being
     * greyed, because greyed is also what an unusable button looks like to a signed-out reader.
     */
    TextButton(
        onClick = onClick ?: {},
        enabled = onClick != null && !spent && !pending,
        colors =
        when {
            spent -> ButtonDefaults.textButtonColors(disabledContentColor = MaterialTheme.colorScheme.primary)

            selected -> ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.primary)

            // Quiet until used: the accent is kept for what this reader has done.
            else -> ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant)
        },
        contentPadding = if (compact) FootButtonPadding else ButtonDefaults.TextButtonContentPadding,
        modifier = if (compact) Modifier.height(FootHeight) else Modifier,
    ) {
        val iconSize = if (compact) FootIconSize else 18.dp
        if (pending) {
            PlazaSpinner(
                modifier = Modifier.describedAsLoading(),
                strokeWidth = 2.dp,
                size = iconSize,
            )
        } else {
            Icon(icon, contentDescription = stringResource(label), modifier = Modifier.size(iconSize))
        }
        if (count.isNotEmpty()) {
            Text(
                text = count,
                style = footLabelStyle(),
                modifier = Modifier.padding(start = Spacing.xs),
            )
        }
    }
}

/** The floor a confirmation is asking about, and what it would spend on it. */
internal data class ReactionConfirm(
    val content: PostContent,
    val commentId: Long,
    val action: ReactionAction,
)

/**
 * The one gate in front of an irreversible spend.
 *
 * Only 加鸡腿 and 反对 get one, matching the site: 点赞 costs nothing and is sent on the tap. The body
 * has to name the price, because these are the only two places in the app where reading a thread can
 * cost the reader currency — and 反对 costs *two*, which is the kind of thing a reader discovers
 * afterwards if the dialog only says "确定吗".
 */
@Composable
internal fun ReactionConfirmDialog(
    target: ReactionConfirm,
    freeChickenLegs: FreeChickenLegs?,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val isChicken = target.action == ReactionAction.ChickenLeg
    // Only claim it is free when the site told us so; an unread quota says nothing either way, and
    // "免费" that turns out to have cost a chicken leg is the worse of the two mistakes.
    val free = isChicken && freeChickenLegs != null && freeChickenLegs.remaining > 0
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                if (isChicken) NodeSeekIcons.ChickenLeg else PlazaIcons.ThumbDown,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        },
        title = {
            Text(
                stringResource(
                    if (isChicken) Res.string.chicken_dialog_title else Res.string.dislike_dialog_title,
                ),
            )
        },
        text = {
            Text(
                when {
                    free ->
                        stringResource(
                            Res.string.chicken_dialog_body_free,
                            target.content.authorName,
                            freeChickenLegs.remaining,
                        )

                    isChicken -> stringResource(Res.string.chicken_dialog_body, target.content.authorName)

                    else -> stringResource(Res.string.dislike_dialog_body)
                },
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(
                    stringResource(
                        if (isChicken) Res.string.chicken_dialog_confirm else Res.string.dislike_dialog_confirm,
                    ),
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(Res.string.action_cancel)) }
        },
    )
}

/**
 * What a floor's 1c panel can do besides the three marks, as that floor's own row already wired it.
 *
 * Built where the row is, because that is where the answers are: whether this account wrote the
 * floor (编辑 instead of 回复), which site page carries its Markdown, and whether it is the opening
 * post — which the site offers neither 回复 nor 引用 of.
 */
internal class FloorActions(
    val content: PostContent,
    val onReply: (() -> Unit)?,
    val onQuote: (() -> Unit)?,
    val onEdit: (() -> Unit)?,
)

/**
 * 楼层互动 (1c): the floor quoted at the top, its three marks as tiles that say what each costs, and
 * the floor's other actions as a list.
 *
 * The set is the site's and fixed — 点赞 / 投喂鸡腿 / 点踩, then 回复 (编辑 on your own floor) and 引用
 * — with 复制正文 the one thing the app adds, because a selection drag across a long floor is the
 * other way to get its text and it is a poor one. A tile only asks for the mark: [onReact] closes
 * the panel and goes through the same gates the row does, so 投喂 and 点踩 still stop at their
 * confirmations and a signed-out reader still goes to sign in.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FloorActionSheet(
    content: PostContent,
    actions: FloorActions,
    pending: ReactionAction?,
    freeChickenLegs: FreeChickenLegs?,
    onDismiss: () -> Unit,
    onReact: (ReactionAction) -> Unit,
    /** 分享为图片; null where this platform has no share sheet, or while one is already being drawn. */
    onShareImage: (() -> Unit)? = null,
) {
    val copy = rememberClipboardCopy()
    val copied = stringResource(Res.string.post_body_copied)
    val notes = LocalUserNotes.current
    PlazaSheet(
        onDismiss = onDismiss,
        sheetState =
        rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        ),
    ) {
        Column(
            modifier = Modifier
                // A landscape phone, a split screen or a large text size is shorter than the panel,
                // and the sheet only clips what it cannot show — 复制正文 and the note under it
                // were simply out of reach there. The sheet hands the scroll its drag first.
                .verticalScroll(rememberScrollState())
                .padding(start = Spacing.md, end = Spacing.md, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // The panel's head: whose floor this is, and the first line of it, so the reader knows
            // what they are marking.
            QuotePreview(
                title = listOfNotNull(content.authorName, content.floor).joinToString(" · "),
                excerpt = content.nodes.excerpt(),
                leading = { UserAvatar(url = content.avatarUrl, name = content.authorName, size = FloorSheetAvatar) },
            )
            // One height for the three, since a label or a price may take a second line.
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.height(IntrinsicSize.Min)) {
                listOf(ReactionAction.Upvote, ReactionAction.ChickenLeg, ReactionAction.Dislike).forEach { action ->
                    val reactions = content.reactions
                    ReactionTile(
                        action = action,
                        count = reactions?.countOf(action),
                        price = action.price(freeChickenLegs),
                        spent = reactions?.hasSpent(action) == true,
                        pending = pending == action,
                        // Same rule as the row: tallies never read are marks we cannot say are unspent.
                        onClick = if (reactions != null && pending == null) ({ onReact(action) }) else null,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    )
                }
            }
            val rows =
                buildList {
                    actions.onEdit?.let { add(Triple(Icons.Default.Edit, stringResource(Res.string.post_edit_action), it)) }
                        ?: actions.onReply?.let {
                            add(Triple(PlazaIcons.Reply, stringResource(Res.string.post_reply_to, content.authorName), it))
                        }
                    actions.onQuote?.let {
                        add(Triple(PlazaIcons.FormatQuote, stringResource(Res.string.post_quote_floor), it))
                    }
                    // The whole floor, code and lists and tables included — see [copyableText]. A floor
                    // with no text at all (a picture, a poll) has nothing to offer here: a row that
                    // copied an empty string, or only a picture's address, would still say it had
                    // copied the body.
                    if (content.nodes.hasCopyableText()) {
                        val bodyText = content.nodes.copyableText()
                        add(
                            Triple(PlazaIcons.ContentCopy, stringResource(Res.string.post_copy_body)) {
                                copy("post", bodyText, copied)
                            },
                        )
                    }
                    onShareImage?.let {
                        add(Triple(PlazaIcons.Image, stringResource(Res.string.post_share_image), it))
                    }
                    // 备注 is about other people; a note on yourself has nobody to remind.
                    val uid = content.authorUid
                    if (uid != null && !content.isMine) {
                        add(
                            Triple(PlazaIcons.Badge, stringResource(Res.string.user_note_action)) {
                                notes.edit(uid, content.authorName)
                            },
                        )
                    }
                }
            Column {
                rows.forEachIndexed { index, (icon, label, action) ->
                    GroupedListItem(
                        first = index == 0,
                        last = index == rows.lastIndex,
                        onClick = {
                            onDismiss()
                            action()
                        },
                        leadingContent = { Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp)) },
                        headlineContent = {
                            Text(label, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium))
                        },
                        // Three short verbs under the tiles, a step under a settings page's 56dp rows.
                        // 3a draws them at 44; an interactive list row keeps Material's 48dp target.
                        contentPadding = PaddingValues(horizontal = 14.dp),
                        modifier = Modifier.heightIn(min = Sizes.minTouchTarget),
                    )
                }
            }
            Text(
                text = stringResource(Res.string.post_reaction_irreversible),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/**
 * One mark as a tile: glyph, name and tally, and under them what it costs — 免费, 今日免费 N 次, 扣 2
 * 鸡腿 — or 已表态 once spent. The price is on the tile because the tile is where the choice is made;
 * the confirmation still says it again before anything is spent.
 */
@Composable
private fun ReactionTile(
    action: ReactionAction,
    count: Int?,
    price: String,
    spent: Boolean,
    pending: Boolean,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val (container, ink) =
        when (action) {
            ReactionAction.Upvote -> scheme.primaryContainer to scheme.onPrimaryContainer
            ReactionAction.ChickenLeg -> scheme.tertiaryContainer to scheme.onTertiaryContainer
            ReactionAction.Dislike -> scheme.surfaceContainerHigh to scheme.onSurface
        }
    TonalTile(
        onClick = onClick ?: {},
        containerColor = container,
        contentColor = ink,
        enabled = onClick != null && !spent && !pending,
        border = LocalPlazaLayers.current.cardBorderStroke,
        contentPadding = PaddingValues(start = 6.dp, end = 6.dp, top = 10.dp, bottom = 9.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
        modifier = modifier,
    ) {
        if (pending) {
            PlazaSpinner(modifier = Modifier.describedAsLoading(), strokeWidth = 2.dp, size = ReactionTileIcon)
        } else {
            Icon(action.icon(), contentDescription = null, modifier = Modifier.size(ReactionTileIcon))
        }
        // Two lines for the label and the price rather than one: a third of a phone's width holds
        // 点赞 and 扣 2 鸡腿, but not "Send a drumstick" or "Costs 2 drumsticks", and the price is the
        // thing this tile is here to say.
        //
        // The tally always has a line of its own under the label. It used to share the label's line
        // in a FlowRow and wrap under it when too wide, but the panel gives the three tiles one height
        // through IntrinsicSize.Min, and measured that way the FlowRow came out a line short whenever
        // it wrapped: at 360dp a four-digit 投喂 tally pushed 今日免费 1 次 out through the bottom of
        // its tile. A Column's intrinsic height is just its lines, so the tiles grow with it — and the
        // three are built alike whatever their tallies, where the FlowRow could put one tally beside
        // its label and the next one under it.
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                stringResource(action.labelRes()),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            count?.let {
                Text(
                    it.toString(),
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = TABULAR_FIGURES),
                    maxLines = 1,
                )
            }
        }
        Text(
            text = if (spent) stringResource(Res.string.post_reaction_spent) else price,
            style = MaterialTheme.typography.labelSmall,
            color = if (action == ReactionAction.Dislike) scheme.onSurfaceVariant else ink,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** The floor's face at the head of the 楼层互动 panel, as 3a draws it. */
private val FloorSheetAvatar = 24.dp

/** A mark's glyph on its tile, as 3a draws it: a hair under Material's 24. */
private val ReactionTileIcon = 22.dp

/**
 * What a mark costs, as the tile states it.
 *
 * 投喂 is only called free when the site said today's allowance covers it; an unread quota says the
 * full price, which is what the confirmation says in the same case.
 */
@Composable
private fun ReactionAction.price(freeChickenLegs: FreeChickenLegs?): String =
    when {
        this == ReactionAction.Upvote -> stringResource(Res.string.post_reaction_free)

        this == ReactionAction.ChickenLeg && freeChickenLegs != null && freeChickenLegs.remaining > 0 ->
            stringResource(Res.string.post_reaction_free_today, freeChickenLegs.remaining)

        else -> stringResource(Res.string.post_reaction_cost, chickenLegCost)
    }

/** The floor with [commentId] among what is loaded, the opening post included. */
internal fun PostDetailUiState.contentWithId(commentId: Long?): PostContent? =
    commentId?.let { id -> body?.takeIf { it.commentId == id } ?: comments.firstOrNull { it.commentId == id } }

/** The mark in flight on [content], if any — only one floor at a time can have one. */
internal fun PostDetailUiState.pendingReactionFor(content: PostContent): ReactionAction? =
    pendingReaction?.takeIf { it.commentId == content.commentId }?.action
