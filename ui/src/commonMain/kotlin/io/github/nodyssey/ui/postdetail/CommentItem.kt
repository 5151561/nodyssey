package io.github.nodyssey.ui.postdetail

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import io.github.nodyssey.model.PostContent
import io.github.nodyssey.model.PostReactions
import io.github.nodyssey.model.ReactionAction
import io.github.nodyssey.model.countOf
import io.github.nodyssey.model.hasSpent
import io.github.nodyssey.ui.common.RoleBadgeRow
import io.github.nodyssey.ui.common.UserNoteTag
import io.github.nodyssey.ui.compare.ReportOriginFloor
import io.github.nodyssey.ui.composer.FloorReference
import io.github.nodyssey.ui.resources.Res
import io.github.nodyssey.ui.resources.post_badge_hot_comment
import io.github.nodyssey.ui.resources.post_badge_original_poster
import io.github.nodyssey.ui.resources.post_comment_blocked
import io.github.nodyssey.ui.resources.post_comment_blocked_show
import io.github.nodyssey.ui.resources.post_edit_action
import io.github.nodyssey.ui.resources.post_edited
import io.github.nodyssey.ui.resources.post_edited_at
import io.github.nodyssey.ui.resources.post_floor_actions
import io.github.nodyssey.ui.resources.post_reply_action
import io.github.nodyssey.ui.richtext.PostRichContent
import io.github.nodyssey.ui.sticker.ImageActionsFrom
import io.github.plaza.core.TimeFormat
import io.github.plaza.core.richtext.InlineNode
import io.github.plaza.core.richtext.RichNode
import io.github.plaza.designsys.component.BadgeChip
import io.github.plaza.designsys.component.BadgeTone
import io.github.plaza.designsys.component.MetaText
import io.github.plaza.designsys.component.PlazaIcons
import io.github.plaza.designsys.component.UserAvatar
import io.github.plaza.designsys.theme.LocalPlazaLayers
import io.github.plaza.designsys.theme.Sizes
import io.github.plaza.designsys.theme.Spacing
import io.github.plaza.designsys.theme.TABULAR_FIGURES
import io.github.plaza.designsys.theme.asSignature
import org.jetbrains.compose.resources.stringResource
import kotlin.math.ceil

/**
 * One reply, flat on the page (Lean 2b).
 *
 * Real replies on this forum are anywhere between two characters and several screens, so the avatar
 * stands beside a two-line header — the name, the badges and the floor number at the far end, then
 * the time — and the body runs under the header rather than under the avatar.
 *
 * The foot carries only what a reader does on most floors — 点赞, 投喂, 回复 — and a ⋯ for the rest
 * of the site's set (点踩, 引用), which [FloorActionSheet] lays out with their prices. A long press on
 * the header or the foot opens the same panel; on the text it selects, as it always has — see
 * [floorLongPress] for why the row as a whole does not listen.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CommentRow(
    comment: PostContent,
    onOpenBrowser: (String) -> Unit,
    onImageClick: (String) -> Unit,
    onJumpToFloor: (String) -> Unit,
    pendingReaction: ReactionAction?,
    onReact: (ReactionAction) -> Unit,
    /** Null on this account's own floor, where [onEdit] takes its place. */
    onReply: (() -> Unit)?,
    onEdit: (() -> Unit)?,
    onMore: () -> Unit,
    onAuthorClick: (Long) -> Unit,
    voteContent: @Composable (Long) -> Unit,
    stardustContent: (@Composable (RichNode.StardustReceive) -> Unit)?,
) {
    FloorRow(modifier = Modifier.floorLongPressSemantics(onMore)) {
        UserAvatar(
            url = comment.avatarUrl,
            name = comment.authorName,
            size = Sizes.avatarComment,
            modifier = Modifier
                .authorClickable(comment.authorUid, onAuthorClick)
                // The name beside it is the same way in, and the one a screen reader is told about.
                .clearAndSetSemantics {},
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs),
        ) {
            Column(Modifier.floorLongPress(onMore)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                ) {
                    // The avatar and the name open the author's space; the badges and the note
                    // beside them do not. Wrapping rather than squeezing: whatever does not fit after the name moves to
                    // a second line, and a single line stays exactly as it was.
                    FlowRow(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = comment.authorName,
                            style = floorNameStyle(),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.authorClickable(comment.authorUid, onAuthorClick),
                        )
                        FloorBadges(comment)
                        UserNoteTag(comment.authorUid)
                    }
                    if (comment.isHot) {
                        BadgeChip(
                            text = stringResource(Res.string.post_badge_hot_comment),
                            tone = BadgeTone.Warning,
                        )
                    }
                    comment.floor?.let { FloorLabel(it) }
                }
                FloorTimeLine(comment)
            }
            ReportOriginFloor(comment.floor) {
                ImageActionsFrom(comment.authorName, comment.floor) {
                    PostRichContent(
                        nodes = comment.nodes,
                        onLinkClick = onOpenBrowser,
                        onImageClick = onImageClick,
                        onQuoteRefClick = { ref -> onJumpToFloor(ref.floor) },
                        textStyle = replyBodyStyle(),
                        voteContent = voteContent,
                        stardustContent = stardustContent,
                    )
                }
            }
            UserSignature(
                nodes = comment.signatureNodes,
                bodyStyle = replyBodyStyle(),
                onOpenBrowser = onOpenBrowser,
                onImageClick = onImageClick,
                onJumpToFloor = onJumpToFloor,
            )
            CommentFoot(
                reactions = comment.reactions,
                pending = pendingReaction,
                onReact = onReact,
                onReply = onReply,
                onEdit = onEdit,
                onMore = onMore,
                modifier = Modifier.floorLongPress(onMore),
            )
        }
    }
}

/**
 * Draws [floor], or the one-line stand-in the site's block list has earned it.
 *
 * A blocked floor is *kept*, not dropped: NodeSeek sends it and hides it, so the app collapses it the
 * same way. Dropping it would renumber nothing — floors carry their own numbers — but it would leave
 * a reply quoting #12 pointing at a floor that, as far as the reader can tell, never existed.
 *
 * [revealed] is 临时显示被屏蔽内容 and opens every floor at once; the row's own 显示 opens exactly one
 * and forgets it when the item scrolls out of the composition, which is the lighter of the two ways
 * to answer "what did they actually say".
 */
@Composable
internal fun BlockAware(
    content: PostContent,
    revealed: Boolean,
    floor: @Composable () -> Unit,
) {
    var openedHere by rememberSaveable(content.commentId) { mutableStateOf(false) }
    if (!content.isBlocked || revealed || openedHere) {
        floor()
    } else {
        // A row like the floor it stands in for, but a slim one: it is a line, not a post.
        FloorRow(verticalPadding = 0.dp) {
            BlockedFloorRow(floor = content.floor, onShow = { openedHere = true })
        }
    }
}

@Composable
internal fun BlockedFloorRow(
    floor: String?,
    onShow: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        Icon(
            PlazaIcons.VisibilityOff,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = floor?.let { "$it · " }.orEmpty() + stringResource(Res.string.post_comment_blocked),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onShow) {
            Text(stringResource(Res.string.post_comment_blocked_show))
        }
    }
}

/**
 * A floor on the page rather than in a card: the gutter's inset, and a hairline under it that does
 * the separating a gap between cards used to.
 */
@Composable
internal fun FloorRow(
    modifier: Modifier = Modifier,
    verticalPadding: Dp = 10.dp,
    content: @Composable RowScope.() -> Unit,
) {
    Column(modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = FloorInset, end = FloorInset, top = verticalPadding, bottom = Spacing.xs),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            content = content,
        )
        HorizontalDivider(color = LocalPlazaLayers.current.divider)
    }
}

/**
 * How far a floor sits in from the page gutter — the 18dp from the screen edge 2b puts replies and
 * the comments header at, a few dp outside the opening post's text.
 */
internal val FloorInset = 10.dp

/** A floor author's name: 13sp, a step under the title roles, heavier than the meta line under it. */
@Composable
internal fun floorNameStyle(): TextStyle = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)

/**
 * A reply's body: a step under the opening post's — the reading size scaled the same way, down to the
 * 14/22 the Lean round's 2b sets replies in.
 */
@Composable
internal fun replyBodyStyle(): TextStyle =
    MaterialTheme.typography.bodyMedium.let {
        it.copy(fontSize = it.fontSize * REPLY_BODY_SCALE, lineHeight = it.lineHeight * REPLY_LINE_SCALE)
    }

/** `bodyMedium`'s 15/25, taken down to 14/22. */
private const val REPLY_BODY_SCALE = 14f / 15f
private const val REPLY_LINE_SCALE = 22f / 25f

/**
 * NodeSeek's public Markdown signature, visually separated from the floor's actual content.
 *
 * [bodyStyle] is the style of the floor this signature hangs off, which [asSignature] steps down
 * from — a signature is a footer to *that* text, so it has to stay smaller than it at any reading
 * size rather than sit at a size of its own.
 */
@Composable
internal fun UserSignature(
    nodes: List<RichNode>,
    bodyStyle: TextStyle,
    onOpenBrowser: (String) -> Unit,
    onImageClick: (String) -> Unit,
    onJumpToFloor: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (nodes.isEmpty()) return

    val signatureStyle =
        bodyStyle.asSignature().copy(
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    // Match NodeSeek web's `.signature { max-height: 44px; overflow: hidden; }` two-line ceiling,
    // using the per-line ceiled pixel height (matching StaticLayout) plus any RichContent
    // inter-block gap between the first two blocks so a two-block signature is not sliced mid-line.
    val maxSignatureHeightPx =
        with(LocalDensity.current) {
            val singleLinePx =
                when {
                    signatureStyle.lineHeight.isSpecified -> ceil(signatureStyle.lineHeight.toPx()).toInt()
                    signatureStyle.fontSize.isSpecified -> ceil((signatureStyle.fontSize * 1.5f).toPx()).toInt()
                    else -> SIGNATURE_FALLBACK_MAX_HEIGHT.roundToPx() / SIGNATURE_MAX_LINES
                }
            singleLinePx * SIGNATURE_MAX_LINES + signatureFirstBlockGap(nodes).roundToPx()
        }

    Column(modifier) {
        HorizontalDivider(
            color = LocalPlazaLayers.current.divider,
            modifier = Modifier.padding(bottom = Spacing.sm),
        )
        Box(
            modifier = Modifier
                .clipToBounds()
                .layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints.copy(maxHeight = Constraints.Infinity))
                    layout(placeable.width, minOf(placeable.height, maxSignatureHeightPx)) { placeable.place(0, 0) }
                },
        ) {
            PostRichContent(
                nodes = nodes,
                onLinkClick = onOpenBrowser,
                onImageClick = onImageClick,
                onQuoteRefClick = { onJumpToFloor(it.floor) },
                textStyle = signatureStyle,
            )
        }
    }
}

private const val SIGNATURE_MAX_LINES = 2
private val SIGNATURE_FALLBACK_MAX_HEIGHT = 44.dp

/** Matches `RichContent.blockSpacing` between the first two blocks so line 2 is not sliced. */
private fun signatureFirstBlockGap(nodes: List<RichNode>): Dp {
    if (nodes.size < 2) return 0.dp
    val first = nodes[0]
    val second = nodes[1]
    return when {
        first is RichNode.BlockImage && second is RichNode.BlockImage -> 0.dp
        second is RichNode.Heading -> 18.dp
        first is RichNode.Heading -> 6.dp
        else -> 10.dp
    }
}

/** Tappable only when the uid was actually parsed; a dead ripple would promise a screen we cannot open. */
internal fun Modifier.authorClickable(uid: Long?, onAuthorClick: (Long) -> Unit): Modifier =
    if (uid == null) this else clickable { onAuthorClick(uid) }

/**
 * A long press on a floor's header or foot opens its 1c panel.
 *
 * Put on those two and not on the card: the body and the signature are selectable text, and a
 * selection's long press does not consume the pointer, so a detector on the card timed out on the
 * same press and the panel rose over the selection the reader had just started — both fired, every
 * time. Nothing inside the header or the foot is selectable, so there the press means the panel.
 *
 * Not [io.github.plaza.designsys.component.LayerCard]'s own `onLongClick` either: that makes the card
 * a `combinedClickable`, and a card whose tap does nothing would still ripple on every tap a reader
 * makes while reading. A gesture detector that listens only for the long press leaves the tap alone.
 * Screen readers get the action on the card as a whole, from [floorLongPressSemantics], beside the
 * ⋯ that is always there.
 */
@Composable
internal fun Modifier.floorLongPress(onLongPress: (() -> Unit)?): Modifier {
    if (onLongPress == null) return this
    val haptics = LocalHapticFeedback.current
    val current by rememberUpdatedState(onLongPress)
    return pointerInput(Unit) {
        detectTapGestures(
            onLongPress = {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                current()
            },
        )
    }
}

/** The [floorLongPress] panel as a screen reader's long-click action, on the whole card. */
@Composable
internal fun Modifier.floorLongPressSemantics(onLongPress: (() -> Unit)?): Modifier {
    if (onLongPress == null) return this
    val current by rememberUpdatedState(onLongPress)
    val label = stringResource(Res.string.post_floor_actions)
    return semantics {
        onLongClick(label) {
            current()
            true
        }
    }
}

/**
 * A reply's foot (1b): 点赞 and 投喂 with their tallies on the left, then a quiet 回复 — 编辑 on this
 * account's own floor — and the ⋯ that opens the rest.
 *
 * A [FlowRow] for the reason [OpeningPostActions] is one: a Row hands any shortfall to the child it
 * measures last, which here was the ⋯ — about 21dp wide at twice the text size, and the ⋯ is the
 * only visible way into the rest of the floor's actions. Wrapped, 回复 and ⋯ move to a line of their
 * own instead, still against the end.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CommentFoot(
    reactions: PostReactions?,
    pending: ReactionAction?,
    onReact: (ReactionAction) -> Unit,
    onReply: (() -> Unit)?,
    onEdit: (() -> Unit)?,
    onMore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        // Each mark is a TextButton, which keeps its content padding inside its own bounds. Laid out
        // honestly the first icon starts that far right of the margin the name and the body sit on;
        // shifting the row back by as much lines the ink up instead.
        modifier = modifier
            .fillMaxWidth()
            .offset(x = -FootButtonInset),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        PRIMARY_REACTIONS.forEach { action ->
            QuietReaction(
                icon = action.icon(),
                label = action.labelRes(),
                // No count at all rather than a zero when the page did not carry the tallies: an
                // unread number and "nobody has done this" are different claims.
                count = reactions?.countOf(action)?.toString().orEmpty(),
                spent = reactions?.hasSpent(action) == true,
                pending = pending == action,
                onClick = if (reactions != null && pending == null) ({ onReact(action) }) else null,
                compact = true,
            )
        }
        // One item, so 回复 and ⋯ wrap together; the weight then spends what is left of whichever
        // line it lands on, which keeps the pair against the end — as on the opening post.
        Row(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // The one labelled button on the row: it carries the floor into the editor, which is what
            // 2c's "回复 #12 · nssk" header is showing. In the row's own grey, as 2b draws it.
            val (action, icon, label) =
                when {
                    onEdit != null -> Triple(onEdit, Icons.Default.Edit, Res.string.post_edit_action)
                    onReply != null -> Triple(onReply, PlazaIcons.Reply, Res.string.post_reply_action)
                    else -> Triple(null, null, null)
                }
            if (action != null && icon != null && label != null) {
                TextButton(
                    onClick = action,
                    contentPadding = FootButtonPadding,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant),
                    modifier = Modifier
                        .height(FootHeight)
                        // Its narrowest is its whole label. The foot decides whether this pair fits
                        // beside the tallies from the pair's narrowest, and a label that could break
                        // after one character said it would — then the ⋯ got what was left.
                        .width(IntrinsicSize.Max)
                        .offset(x = FootButtonInset),
                ) {
                    Icon(icon, contentDescription = null, modifier = Modifier.size(FootIconSize))
                    Text(
                        stringResource(label),
                        style = footLabelStyle(),
                        maxLines = 1,
                        modifier = Modifier.padding(start = Spacing.xs),
                    )
                }
            }
            FloorMoreButton(
                onClick = onMore,
                iconSize = FootIconSize,
                modifier = Modifier
                    .offset(x = FootButtonInset)
                    .size(width = Sizes.minTouchTarget - Spacing.sm, height = FootHeight),
            )
        }
    }
}

/**
 * The header's badge chips: everything the parser read, with 楼主 prepended when the page marked
 * the author as OP some other way (the opening post itself carries no `is-poster` span on page 1
 * of some templates). Capped at three plus a +N chip — see [RoleBadgeRow].
 */
@Composable
internal fun FloorBadges(content: PostContent) {
    val opLabel = stringResource(Res.string.post_badge_original_poster)
    val labels =
        if (content.isOriginalPoster && content.badges.none { it == opLabel }) {
            listOf(opLabel) + content.badges
        } else {
            content.badges
        }
    if (labels.isNotEmpty()) RoleBadgeRow(labels)
}

/**
 * The floor's time, and after it the dashed-underline 已编辑 marker (b1 §8).
 *
 * A [FlowRow], so at a large text size the marker moves under the time whole instead of both being
 * folded into columns a word wide.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FloorTimeLine(
    content: PostContent,
    modifier: Modifier = Modifier,
) {
    if (content.createdAtText == null && !content.isEdited) return
    FlowRow(
        modifier = modifier,
        itemVerticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        // Drawn without its "ago", spoken with it: read aloud, a bare "5min" is not a time.
        content.createdAtText?.let { raw ->
            val shown = remember(raw) { TimeFormat.withoutAgo(raw) }
            MetaText(shown, Modifier.semantics { contentDescription = raw })
        }
        if (content.isEdited) {
            if (content.createdAtText != null) MetaText("·")
            EditedMarker(content)
        }
    }
}

/**
 * 已编辑, and after it the moment — `编辑于 5min ago`, the same claim the site prints.
 *
 * The time is dropped rather than invented when the page did not carry one: some floors carry a bare
 * marker, and "编辑于" with nothing after it would read as a truncation.
 */
@Composable
private fun EditedMarker(content: PostContent) {
    val plain = stringResource(Res.string.post_edited)
    val editedAt = remember(content.editedAtText) { content.editedAtText?.let(TimeFormat::withoutAgo) }
    val label = editedAt?.let { stringResource(Res.string.post_edited_at, it) } ?: plain
    // The absolute stamp is the accessible name where the page gave one — a relative label read
    // aloud out of context ("5min ago", from a screen opened ten minutes back) dates itself.
    // Without one, the relative label is spoken whole — "ago" and all, which only the drawn one drops.
    val spoken =
        (content.editedAtTitle ?: content.editedAtText)?.let { stringResource(Res.string.post_edited_at, it) }
            ?: plain
    val underline = MaterialTheme.colorScheme.outlineVariant
    val density = LocalDensity.current
    val dashEffect =
        remember(density) {
            with(density) { PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 2.dp.toPx())) }
        }
    Text(
        text = label,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier =
        Modifier
            .semantics { contentDescription = spoken }
            .drawBehind {
                // TextDecoration has no dashed variant, so the spec's dashed underline is drawn.
                val y = size.height - 0.5.dp.toPx()
                drawLine(
                    color = underline,
                    start = Offset(0f, y),
                    end = Offset(size.width, y),
                    strokeWidth = 1.dp.toPx(),
                    pathEffect = dashEffect,
                )
            },
    )
}

/**
 * The context the reply editor opens with.
 *
 * `null` for a floor with no number — an answer that says "回复 #" answers nothing, and the editor
 * handles a missing target perfectly well by opening empty.
 */
internal fun PostContent.toFloorReference(): FloorReference? {
    val number = floor?.trimStart('#')?.toIntOrNull() ?: return null
    return FloorReference(
        floor = number,
        author = authorName,
        excerpt = nodes.excerpt(),
        // The absolute timestamp, not the "3小时前" one: the quote outlives the moment it was written.
        postedAt = createdAtTitle,
    )
}

/**
 * The floor's readable text, in full.
 *
 * Deliberately not truncated here: the same string is the chip's label, the preview's quote block
 * *and* the blockquote that goes on the wire, and only the first of those wants to be short. The
 * chip ellipsizes at render time; publishing a quote cut to 40 characters with a `…` would put a
 * mangled quote into a real thread the moment the comment endpoint is wired up.
 */
internal fun List<RichNode>.excerpt(): String = mapNotNull { node ->
    when (node) {
        is RichNode.Paragraph -> node.inlines.plainText()
        is RichNode.Heading -> node.inlines.plainText()
        else -> null
    }?.trim()?.takeIf(String::isNotBlank)
}.joinToString("\n")

private fun List<InlineNode>.plainText(): String = joinToString("") { inline ->
    when (inline) {
        is InlineNode.Text -> inline.text
        is InlineNode.Link -> inline.text
        else -> ""
    }
}

/** Tabular figures so `#9` and `#127` sit on the same right edge as the list scrolls. */
@Composable
internal fun FloorLabel(floor: String) {
    Text(
        text = floor,
        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = TABULAR_FIGURES),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
