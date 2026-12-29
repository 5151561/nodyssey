package io.github.nodyssey.ui.postdetail

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.nodyssey.ThreadPreview
import io.github.nodyssey.model.PostContent
import io.github.nodyssey.model.PostReactions
import io.github.nodyssey.model.ReactionAction
import io.github.nodyssey.model.countOf
import io.github.nodyssey.model.hasSpent
import io.github.nodyssey.ui.common.BoardTag
import io.github.nodyssey.ui.common.NodeSeekIcons
import io.github.nodyssey.ui.common.UserNoteTag
import io.github.nodyssey.ui.common.sharedThreadAuthor
import io.github.nodyssey.ui.common.sharedThreadAvatar
import io.github.nodyssey.ui.common.sharedThreadBoard
import io.github.nodyssey.ui.common.sharedThreadTitle
import io.github.nodyssey.ui.compare.ReportOriginFloor
import io.github.nodyssey.ui.resources.Res
import io.github.nodyssey.ui.resources.post_author_joined_days
import io.github.nodyssey.ui.resources.post_badge_awarded
import io.github.nodyssey.ui.resources.post_body_empty
import io.github.nodyssey.ui.resources.post_collect_action
import io.github.nodyssey.ui.resources.post_collected_action
import io.github.nodyssey.ui.resources.post_open_original
import io.github.nodyssey.ui.resources.post_reaction_feed
import io.github.nodyssey.ui.richtext.PostRichContent
import io.github.nodyssey.ui.sticker.ImageActionsFrom
import io.github.plaza.core.richtext.RichNode
import io.github.plaza.designsys.component.BadgeChip
import io.github.plaza.designsys.component.BadgeTone
import io.github.plaza.designsys.component.LayerCard
import io.github.plaza.designsys.component.MetaText
import io.github.plaza.designsys.component.PlazaIcons
import io.github.plaza.designsys.component.SkeletonBar
import io.github.plaza.designsys.component.TonalTag
import io.github.plaza.designsys.component.UserAvatar
import io.github.plaza.designsys.theme.PostTitle
import io.github.plaza.designsys.theme.Sizes
import io.github.plaza.designsys.theme.Spacing
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt

/**
 * Full-width opening punctuation draws its ink in the right half of the em box, so a title like
 * 「【出】92折出SG落地机」 starts a good half character right of everything under it. That gap was
 * invisible while the opening post sat in its own container — the title and the container were on
 * different left edges anyway — and became the most obvious misalignment on the screen once they
 * shared one. Hanging the first line out by half an em puts the bracket's ink back on the margin.
 */
private val HANGING_PUNCTUATION = setOf('【', '「', '『', '《', '〈', '（', '〔', '“', '‘')

private fun TextStyle.hangLeadingPunctuation(text: String): TextStyle =
    if (text.firstOrNull() in HANGING_PUNCTUATION) {
        copy(textIndent = TextIndent(firstLine = fontSize * -0.5f))
    } else {
        this
    }

/** The top of the opening post's card: its tags, then the title under them, as 1b stacks them. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ThreadHeader(
    title: String,
    postId: Long,
    body: PostContent?,
    isAwarded: Boolean,
    /**
     * What the list that opened this thread already said about it, drawn wherever [body] cannot yet.
     * See [io.github.nodyssey.PostDetailKey.preview].
     */
    preview: ThreadPreview?,
    modifier: Modifier = Modifier,
    /** Fetches page 1 and scrolls to the opening post; null when it is already on screen. */
    onOpenOriginalPost: (() -> Unit)? = null,
    onTitlePlaced: (LayoutCoordinates) -> Unit = {},
) {
    Column(
        modifier =
        modifier.then(if (onOpenOriginalPost != null) Modifier.clickable(onClick = onOpenOriginalPost) else Modifier),
    ) {
        val category = body?.categoryTitle ?: preview?.categoryTitle
        if (category != null || isAwarded) {
            FlowRow(
                modifier = Modifier.padding(bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                // The slug comes from the preview even once the body has arrived: the thread page's
                // own markup carries the board's name but not its slug, and the tag colours read the
                // slug first. Without it a tag would change colour under the reader the moment the
                // network answered — and it is the same tag, still in flight from the row.
                BoardTag(
                    title = category,
                    slug = preview?.categorySlug,
                    modifier = Modifier.sharedThreadBoard(postId),
                )
                // A labelled tag rather than the list's bare diamond: here there is room to name the thing.
                if (isAwarded) {
                    TonalTag(
                        text = stringResource(Res.string.post_badge_awarded),
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                        // The list's diamond, so the mark reads as the same one on both screens.
                        icon = NodeSeekIcons.Award,
                    )
                }
            }
        }
        Text(
            text = title,
            style = PostTitle.hangLeadingPunctuation(title),
            color = MaterialTheme.colorScheme.onSurface,
            // Where the row's title lands. This header is also what the skeleton draws while the
            // thread loads, so the landing place exists from the first frame of the flight rather
            // than appearing once the network answers.
            modifier = Modifier
                .sharedThreadTitle(postId)
                .onPlaced(onTitlePlaced),
        )
        if (onOpenOriginalPost != null) {
            // The title alone carries no affordance on a phone — no hover, no underline, nothing to
            // say it goes anywhere — and this is a screen the reader landed on knowing nothing about
            // where the post went. So the tap is spelled out, and the title stays tappable too.
            TextButton(
                onClick = onOpenOriginalPost,
                contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = 0.dp),
                modifier = Modifier.offset(x = -Spacing.sm),
            ) {
                Icon(
                    PlazaIcons.Article,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = stringResource(Res.string.post_open_original),
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(start = Spacing.xs),
                )
            }
        }
    }
}

/**
 * Who wrote a thread, at the size the opening post states it.
 *
 * Extracted because the loading state draws it too, from what the list already knew, and the two
 * have to agree to the pixel: the avatar and the name are mid-flight from a feed row when the
 * loading state is on screen, and they land again — without moving — when the thread replaces it.
 * Two hand-matched copies of this geometry would drift, and the drift would show as a twitch at the
 * exact moment the reader is watching.
 */
@Composable
private fun ThreadAuthorRow(
    postId: Long,
    avatarUrl: String?,
    authorName: String,
    modifier: Modifier = Modifier,
    /** Put on the avatar and the name only — the badges, note and time beside them are not a way in. */
    identity: Modifier = Modifier,
    badges: @Composable RowScope.() -> Unit = {},
    subtitle: @Composable () -> Unit = {},
) {
    Row(
        // Top, not centred: the avatar is shorter than the name and time beside it, and centring it
        // would tie where it lands to how tall that text measures — which changes the moment badges
        // arrive with the thread, under an avatar still settling out of its flight.
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        modifier = modifier,
    ) {
        UserAvatar(
            url = avatarUrl,
            name = authorName,
            size = Sizes.avatarOriginalPost,
            modifier = Modifier
                .sharedThreadAvatar(postId)
                .then(identity)
                // The name beside it is the same way in, and the one a screen reader is told about.
                .clearAndSetSemantics {},
        )
        Column(Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
            ) {
                Text(
                    text = authorName,
                    style = floorNameStyle(),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .sharedThreadAuthor(postId)
                        .then(identity),
                )
                badges()
            }
            subtitle()
        }
    }
}

/**
 * The opening post's card (1b) — tags, title, author, body and its own action row — and, before the
 * thread arrives, the part of it the list that opened this thread already knew.
 *
 * A null [body] is the thread still loading, and this draws it rather than handing the screen over
 * to a separate skeleton, because the title, the avatar and the author's name here are shared
 * elements landing out of a flight from a feed row. Two composables would mean two sets of nodes,
 * and swapping one for the other the moment the body arrived would look to the shared-element
 * machinery like a fresh transition — it would fly them a second time, from wherever the replacement
 * was first measured. One call site whose arguments change is the whole fix: nothing is disposed, so
 * nothing moves.
 */
@Composable
internal fun ThreadOpeningPost(
    title: String,
    isAwarded: Boolean,
    onOpenOriginalPost: (() -> Unit)?,
    body: PostContent?,
    preview: ThreadPreview?,
    postId: Long,
    authorLevel: Int?,
    authorJoinedDays: Int?,
    showBlockedContent: Boolean,
    onOpenBrowser: (String) -> Unit,
    onImageClick: (String) -> Unit,
    onJumpToFloor: (String) -> Unit,
    pendingReaction: ReactionAction?,
    onReact: (ReactionAction) -> Unit,
    onAuthorClick: (Long) -> Unit,
    /** Opens the post's 1c panel; null until there is a post to act on. */
    onMore: (() -> Unit)?,
    /* Collection is whole-thread, so it belongs on the opening post and nowhere else. */
    collected: Boolean?,
    collectionCount: Int?,
    collectPending: Boolean,
    onCollect: () -> Unit,
    voteContent: @Composable (Long) -> Unit,
    stardustContent: (@Composable (RichNode.StardustReceive) -> Unit)?,
    /** Where the title ends inside this card, in px, each time the two are laid out. */
    onTitleBottom: (Int) -> Unit = {},
) {
    // [BlockAware]'s job, done here rather than around this composable: a wrapper that swapped the
    // whole opening post out would take the shared elements with it, which is the thing this
    // arrangement exists to prevent. A blocked author is the one case where they *should* go — the
    // point of blocking is that the name and the face are not shown. The title stays: it is the
    // thread's, not the author's.
    var revealedHere by rememberSaveable(body?.commentId) { mutableStateOf(false) }
    val blocked = body != null && body.isBlocked && !showBlockedContent && !revealedHere
    val longPress = onMore.takeUnless { blocked }
    // Read in the title's placement callback, never in composition; the card is placed first.
    val card = remember { CardCoordinates() }

    LayerCard(
        modifier = Modifier
            .fillMaxWidth()
            .onPlaced { card.coordinates = it }
            .floorLongPressSemantics(longPress),
        contentPadding = OpeningPostPadding,
        verticalArrangement = Arrangement.spacedBy(OpeningPostGap),
    ) {
        ThreadHeader(
            title = title,
            postId = postId,
            body = body,
            isAwarded = isAwarded,
            preview = preview,
            onOpenOriginalPost = onOpenOriginalPost,
            onTitlePlaced = { title ->
                card.coordinates?.takeIf { it.isAttached }?.let { cardCoordinates ->
                    val bottom = cardCoordinates.localPositionOf(title, Offset(0f, title.size.height.toFloat())).y
                    onTitleBottom(bottom.roundToInt())
                }
            },
            modifier = Modifier.floorLongPress(longPress),
        )
        if (body != null && blocked) {
            BlockedFloorRow(floor = body.floor, onShow = { revealedHere = true })
            return@LayerCard
        }

        Row(
            modifier = Modifier.floorLongPress(longPress),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            // The avatar and the name open the author's space; the rest of the row does not.
            ThreadAuthorRow(
                postId = postId,
                avatarUrl = body?.avatarUrl ?: preview?.avatarUrl,
                authorName = body?.authorName ?: preview?.authorName.orEmpty(),
                modifier = Modifier.weight(1f),
                identity = Modifier.authorClickable(body?.authorUid, onAuthorClick),
                badges = {
                    if (body != null) {
                        FloorBadges(body)
                    }
                    if (
                        authorLevel != null &&
                        body?.badges?.none {
                            it.equals("Lv.$authorLevel", ignoreCase = true) ||
                                it.equals("Lv$authorLevel", ignoreCase = true)
                        } != false
                    ) {
                        BadgeChip(
                            text = "Lv.$authorLevel",
                            tone = if (authorLevel <= 1) BadgeTone.Caution else BadgeTone.Neutral,
                        )
                    }
                    if (authorJoinedDays != null) {
                        BadgeChip(
                            text = stringResource(Res.string.post_author_joined_days, authorJoinedDays),
                            tone = if (authorJoinedDays < 100) BadgeTone.Caution else BadgeTone.Neutral,
                        )
                    }
                    if (body != null) {
                        UserNoteTag(body.authorUid, Modifier.weight(1f, fill = false))
                    }
                },
                // A bar the height of the line, until there is a time to put in it. The list knows
                // when the thread was last active, which is not when it was posted.
                subtitle = { if (body != null) FloorTimeLine(body) else MetaLinePlaceholder() },
            )
            body?.floor?.let { FloorLabel(it) }
        }

        if (body == null) {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
                listOf(0.98f, 0.94f, 0.99f, 0.62f).forEach { SkeletonBar(it, 14.dp) }
            }
            return@LayerCard
        }

        if (body.nodes.isEmpty()) {
            Text(
                text = stringResource(Res.string.post_body_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            ReportOriginFloor(body.floor) {
                ImageActionsFrom(body.authorName, body.floor) {
                    PostRichContent(
                        nodes = body.nodes,
                        onLinkClick = onOpenBrowser,
                        onImageClick = onImageClick,
                        onQuoteRefClick = { onJumpToFloor(it.floor) },
                        textStyle = MaterialTheme.typography.bodyMedium,
                        voteContent = voteContent,
                        stardustContent = stardustContent,
                    )
                }
            }
        }
        UserSignature(
            nodes = body.signatureNodes,
            bodyStyle = MaterialTheme.typography.bodyMedium,
            onOpenBrowser = onOpenBrowser,
            onImageClick = onImageClick,
            onJumpToFloor = onJumpToFloor,
        )
        OpeningPostActions(
            reactions = body.reactions,
            pending = pendingReaction,
            onReact = onReact,
            collected = collected,
            collectionCount = collectionCount,
            collectPending = collectPending,
            onCollect = onCollect,
            onMore = onMore,
            modifier = Modifier.floorLongPress(longPress),
        )
    }
}

/**
 * The opening post's action row (1b): 点赞 and 投喂 as tonal pills with their tallies, then 收藏 and
 * the ⋯ that opens the rest. 点踩 and 编辑 live in the panel; the pills are the two things readers
 * actually do to an opening post.
 *
 * A [FlowRow] rather than a Row. The four need about all of a 360dp phone's card at 100% text, and
 * a Row hands any shortfall to the child it measures last — the ⋯, which is the only visible way to
 * 点踩, 编辑 and 复制正文 here: a larger text size, a four-digit tally or the English labels squeezed
 * it to a sliver or to nothing. Wrapped, 收藏 and ⋯ move to a line of their own instead, still
 * against the end.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OpeningPostActions(
    reactions: PostReactions?,
    pending: ReactionAction?,
    onReact: (ReactionAction) -> Unit,
    /*
     * Null [collected] is an absence — no fetched page has said which way the bookmark points — and
     * the bookmark is simply not drawn.
     */
    collected: Boolean?,
    collectionCount: Int?,
    collectPending: Boolean,
    onCollect: () -> Unit,
    onMore: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(Spacing.xs),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        val feedLabel = stringResource(Res.string.post_reaction_feed)
        PRIMARY_REACTIONS.forEach { action ->
            val count = reactions?.countOf(action)
            ReactionPill(
                action = action,
                // 点赞 is the one mark with no word beside it in 1b — its thumb is the word.
                text =
                when (action) {
                    ReactionAction.ChickenLeg -> listOfNotNull(feedLabel, count?.toString()).joinToString(" ")
                    else -> count?.toString().orEmpty()
                },
                spent = reactions?.hasSpent(action) == true,
                pending = pending == action,
                // A floor whose tallies we never read is a floor we cannot say is unspent — offering
                // the button there invites a round trip that ends in "已经进行过".
                onClick = if (reactions != null && pending == null) ({ onReact(action) }) else null,
            )
        }
        // One item, so 收藏 and ⋯ wrap together. Whether it fits on the pills' line is its intrinsic
        // width; the weight then spends only what is left of whichever line it lands on, which is
        // what keeps the pair against the end. The TextButton's own padding is the gap between them.
        Row(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (collected != null) {
                QuietReaction(
                    icon = if (collected) PlazaIcons.Bookmark else PlazaIcons.BookmarkBorder,
                    label = if (collected) Res.string.post_collected_action else Res.string.post_collect_action,
                    count = collectionCount?.toString().orEmpty(),
                    selected = collected,
                    pending = collectPending,
                    onClick = onCollect.takeUnless { collectPending },
                )
            }
            if (onMore != null) FloorMoreButton(onMore)
        }
    }
}

/**
 * A bar standing in for the posting time, in a box exactly as tall as the line it replaces.
 *
 * The height matters and the bar's own does not: the author's name is centred against this column,
 * so a placeholder even a dp off centres the name a dp high and drops it into place the moment the
 * thread arrives — one visible step, in an element the reader has just watched fly across the
 * screen.
 *
 * The height comes from the style the real line is drawn in, so it follows the reading-size
 * preference along with the text it stands in for. A single-line [MetaText] is exactly its style's
 * `lineHeight` tall.
 */
@Composable
private fun MetaLinePlaceholder() {
    val lineHeight = with(LocalDensity.current) {
        MaterialTheme.typography.labelSmall.lineHeight.toDp()
    }
    Box(Modifier.height(lineHeight), contentAlignment = Alignment.CenterStart) {
        SkeletonBar(0.22f, 10.dp)
    }
}

/** The opening post's card, as last placed — see `onTitleBottom` on [ThreadOpeningPost]. */
private class CardCoordinates {
    var coordinates: LayoutCoordinates? = null
}

/** The opening post's card inset, tighter below where its action row carries touch slack of its own. */
internal val OpeningPostPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 14.dp, bottom = Spacing.sm)

internal val OpeningPostGap = 10.dp
