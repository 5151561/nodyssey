package io.github.nodyssey.ui.postdetail

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.WavyProgressIndicatorDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.nodyssey.core.NodeSeekSite
import io.github.nodyssey.data.composer.PostEditTarget
import io.github.nodyssey.model.PostContent
import io.github.nodyssey.model.ReactionAction
import io.github.nodyssey.ui.composer.FloorReference
import io.github.nodyssey.ui.resources.Res
import io.github.nodyssey.ui.resources.post_auto_paging
import io.github.nodyssey.ui.resources.post_comments_empty
import io.github.nodyssey.ui.resources.post_comments_empty_hint
import io.github.nodyssey.ui.resources.post_comments_header
import io.github.nodyssey.ui.resources.post_new_replies_divider
import io.github.plaza.core.richtext.RichNode
import io.github.plaza.designsys.component.AppendSpinner
import io.github.plaza.designsys.component.AvatarShape
import io.github.plaza.designsys.component.LayerCard
import io.github.plaza.designsys.component.LayerPageGutter
import io.github.plaza.designsys.component.SkeletonBar
import io.github.plaza.designsys.theme.Sizes
import io.github.plaza.designsys.theme.Spacing
import io.github.plaza.designsys.theme.TABULAR_FIGURES
import io.github.plaza.designsys.theme.readableWidth
import org.jetbrains.compose.resources.stringResource

/**
 * The thread as one scroll.
 *
 * The site paginates comments; this does not. Later pages append into the same list, so the reader
 * never meets a "page 2" boundary — which is the single biggest difference from the mobile web.
 *
 * The opening post is one card on the page holding the title as well as the post; the replies run
 * flat on the page under it, a hairline between each (Lean 2b). A card per floor spent a card's
 * padding and a gap on every two-line reply, which on this forum is most of them.
 */
@Composable
internal fun ThreadList(
    state: PostDetailUiState,
    listState: LazyListState,
    /** What the floating controls measured to — see the property that holds it in [PostDetailScreen]. */
    bottomRoom: Dp,
    /** See [PostDetailScreen]'s own — null when the opening post is already in the list. */
    onOpenOriginalPost: (() -> Unit)?,
    onOpenBrowser: (String) -> Unit,
    onImageClick: (String) -> Unit,
    onJumpToFloor: (String) -> Unit,
    onReact: (PostContent, ReactionAction) -> Unit,
    /** Opens a floor's 1c panel — the marks and actions its own row has no room for. */
    onOpenFloorActions: (FloorActions) -> Unit,
    onReplyToFloor: (FloorReference?) -> Unit,
    onQuoteFloor: (FloorReference) -> Unit,
    onEditFloor: (PostEditTarget) -> Unit,
    onAuthorClick: (Long) -> Unit,
    onCollect: () -> Unit,
    voteContent: @Composable (Long) -> Unit,
    stardustContent: (@Composable (RichNode.StardustReceive) -> Unit)?,
    /** Where the title ends inside the opening post's card, in px — see its use in [PostDetailScreen]. */
    onTitleBottom: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        state = listState,
        contentPadding =
        PaddingValues(start = LayerPageGutter, end = LayerPageGutter, top = Spacing.xs, bottom = bottomRoom),
        modifier = modifier
            .fillMaxHeight()
            .readableWidth(),
    ) {
        /*
         * Present whether or not the thread has arrived — which is the whole reason this is one item
         * and not an `item` guarded by `state.body != null`.
         *
         * The title, the avatar and the author's name inside it are shared elements, still settling
         * out of their flight from a feed row while the thread is on its way. A guard here would
         * dispose them the instant the body landed and compose fresh ones in a new subtree; the
         * shared-element machinery reads that as a *second* transition and flies them again, from
         * wherever the new node happened to be measured first. Same call site, changing arguments,
         * and nothing moves. See [ThreadOpeningPost].
         *
         * The title used to be an item of its own above this one. It moved inside when the opening
         * post became a card, because a card cannot be split across two items without a seam where
         * one item's shadow falls over the other's paint.
         */
        item(key = "body", contentType = "body") {
            val body = state.body
            // The opening post is always on page 1, wherever the reader currently is.
            val onEdit = body?.commentId
                ?.takeIf { body.isMine }
                ?.let { id ->
                    {
                        onEditFloor(
                            PostEditTarget(
                                postId = state.postId,
                                commentId = id,
                                page = 1,
                                isOpeningPost = true,
                            ),
                        )
                    }
                }
            ThreadOpeningPost(
                title = state.title,
                isAwarded = state.isAwarded,
                onOpenOriginalPost = onOpenOriginalPost,
                body = body,
                preview = state.preview,
                postId = state.postId,
                authorLevel = state.authorLevel,
                authorJoinedDays = state.authorJoinedDays,
                showBlockedContent = state.showBlockedContent,
                onOpenBrowser = onOpenBrowser,
                onImageClick = onImageClick,
                onJumpToFloor = onJumpToFloor,
                pendingReaction = body?.let { state.pendingReactionFor(it) },
                onReact = { action -> body?.let { onReact(it, action) } },
                onAuthorClick = onAuthorClick,
                // The opening post keeps the site's own set: no 回复 or 引用 of it, 编辑 on your own.
                onMore = body?.let { { onOpenFloorActions(FloorActions(it, onReply = null, onQuote = null, onEdit)) } },
                collected = state.collected,
                collectionCount = state.collectionCount,
                collectPending = state.collectPending,
                onCollect = onCollect,
                voteContent = voteContent,
                stardustContent = stardustContent,
                onTitleBottom = onTitleBottom,
            )
        }

        if (state.hasContent) {
            item(key = "comments-header", contentType = "comments-header") {
                CommentsHeader(count = state.comments.size)
            }
        } else {
            // "共 0 条回复" would be a claim, and nobody has counted yet.
            item(key = "comments-skeleton", contentType = "comments-skeleton") { CommentSkeletons() }
        }

        itemsIndexed(
            items = state.comments,
            key = { index, comment -> comment.commentId ?: -index.toLong() - 1 },
            contentType = { _, comment ->
                if (comment.isBlocked && !state.showBlockedContent) "comment-blocked" else "comment"
            },
        ) { index, comment ->
            // The site page this floor came from, which is the only page whose `__config__` carries
            // its Markdown. Read from the index rather than derived from the floor number: the list
            // is one scroll over several pages, and the two disagree as soon as a floor above has
            // been deleted.
            val onEdit = comment.commentId
                ?.takeIf { comment.isMine }
                ?.let { id ->
                    {
                        onEditFloor(
                            PostEditTarget(
                                postId = state.postId,
                                commentId = id,
                                page = state.commentPages.getOrNull(index) ?: state.lastLoadedPage,
                                isOpeningPost = false,
                            ),
                        )
                    }
                }
            // 回复 gives way to 编辑 on this account's own floor, which is what the site does.
            val onReply = { onReplyToFloor(comment.toFloorReference()) }.takeIf { onEdit == null }
            val onQuote = { comment.toFloorReference()?.let(onQuoteFloor) ?: Unit }
            // Inside this floor's own item rather than an item of its own, so every index helper
            // below that mirrors the list's order stays one comment, one row.
            if (state.startsNewReplies(index)) NewRepliesDivider()
            BlockAware(content = comment, revealed = state.showBlockedContent) {
                CommentRow(
                    comment = comment,
                    onOpenBrowser = onOpenBrowser,
                    onImageClick = onImageClick,
                    onJumpToFloor = onJumpToFloor,
                    pendingReaction = state.pendingReactionFor(comment),
                    onReact = { action -> onReact(comment, action) },
                    onReply = onReply,
                    onEdit = onEdit,
                    onMore = { onOpenFloorActions(FloorActions(comment, onReply, onQuote, onEdit)) },
                    onAuthorClick = onAuthorClick,
                    voteContent = voteContent,
                    stardustContent = stardustContent,
                )
            }
        }

        if (state.isAppending) {
            item(key = "appending", contentType = "appending") { AppendSpinner() }
        }
    }
}

@Composable
private fun CommentsHeader(count: Int) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = FloorInset, end = FloorInset, top = Spacing.xs)
            .heightIn(min = 36.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(Res.string.post_comments_header, count),
            style = MaterialTheme.typography.titleSmall.copy(
                fontWeight = FontWeight.Bold,
                fontFeatureSettings = TABULAR_FIGURES,
            ),
            modifier = Modifier.weight(1f),
        )
        // Where 1b draws a 从早到晚 order control. NodeSeek has no comment order to choose — floors
        // come oldest first and nothing else — so the slot keeps saying how the list continues.
        Text(
            text = stringResource(Res.string.post_auto_paging),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (count == 0) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.lg, vertical = Spacing.xl),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Spacing.xs),
        ) {
            Text(
                text = stringResource(Res.string.post_comments_empty),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(Res.string.post_comments_empty_hint),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Whether 以下是新回复 belongs above the comment at [index]: the first loaded floor at or past
 * [PostDetailUiState.firstNewFloor]. "At or past" because the floor it names may have been deleted,
 * and the line still belongs above whatever came after it.
 */
private fun PostDetailUiState.startsNewReplies(index: Int): Boolean {
    val first = firstNewFloor ?: return false
    val number = NodeSeekSite.parseFloorNumber(comments[index].floor) ?: return false
    if (number < first) return false
    val previous = comments.getOrNull(index - 1)?.let { NodeSeekSite.parseFloorNumber(it.floor) }
    // The top of a window that starts mid-thread: only where the new floors begin, not wherever a
    // jump happened to land among them.
    if (previous == null) return index == 0 && NodeSeekSite.pageOfFloor(first) == NodeSeekSite.pageOfFloor(number)
    return previous < first
}

/**
 * A wavy rule with 以下是新回复 across it — where this visit's unseen floors begin.
 *
 * Material has no wavy divider; the wave is Expressive's [LinearWavyProgressIndicator], pinned full
 * with no track. [WavyProgressIndicatorDefaults.indicatorAmplitude] flattens the wave at 100%, so
 * the amplitude is held at full, and the speed is zero so a reading list has nothing crawling in it.
 * Swap this for a real divider component if Material ever ships one.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun NewRepliesDivider() {
    val color = MaterialTheme.colorScheme.primary
    val wave: @Composable RowScope.() -> Unit = {
        LinearWavyProgressIndicator(
            progress = { 1f },
            modifier = Modifier.weight(1f),
            color = color,
            trackColor = Color.Transparent,
            stopSize = 0.dp,
            amplitude = { 1f },
            waveSpeed = 0.dp,
        )
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = FloorInset, vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        wave()
        Text(
            text = stringResource(Res.string.post_new_replies_divider),
            style = MaterialTheme.typography.labelMedium,
            color = color,
        )
        wave()
    }
}

/**
 * The skeleton for a thread nothing told us anything about — a notification, a deep link, a cold
 * start straight into a restored destination.
 *
 * Grey all the way down, because grey is the only honest thing this screen can draw when it is
 * holding no facts. Nothing is in flight either, so unlike its sibling above this one owes the
 * final layout nothing.
 */
@Composable
internal fun UnopenedThreadSkeleton() {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = LayerPageGutter, vertical = Spacing.xs),
    ) {
        // The same card the opening post will be drawn in, so the page does not change shape when it
        // arrives — only what is in the card does.
        LayerCard(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = OpeningPostPadding,
            verticalArrangement = Arrangement.spacedBy(OpeningPostGap),
        ) {
            SkeletonBar(0.92f, 22.dp)
            SkeletonBar(0.55f, 22.dp)
            Row(
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(Sizes.avatarOriginalPost)
                        .clip(AvatarShape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SkeletonBar(0.35f, 12.dp)
                    SkeletonBar(0.22f, 10.dp)
                }
            }
            listOf(0.98f, 0.94f, 0.99f, 0.62f).forEach { SkeletonBar(it, 14.dp) }
        }
        CommentSkeletons()
    }
}

/** The first few reply stubs under the opening post, each in the row its reply will have. Grey either way. */
@Composable
private fun CommentSkeletons() {
    // Where the comments header will be, so the first reply lands where its stub was.
    Column(Modifier.padding(top = Spacing.xs + 36.dp)) {
        repeat(3) {
            FloorRow {
                Box(
                    Modifier
                        .size(Sizes.avatarComment)
                        .clip(AvatarShape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                )
                Column(
                    modifier = Modifier.weight(1f).padding(bottom = Spacing.sm),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SkeletonBar(0.4f, 12.dp)
                    SkeletonBar(0.85f, 12.dp)
                }
            }
        }
    }
}
