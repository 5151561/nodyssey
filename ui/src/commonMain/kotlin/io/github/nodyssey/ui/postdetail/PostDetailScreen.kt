package io.github.nodyssey.ui.postdetail

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingToolbarDefaults.floatingToolbarVerticalNestedScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import io.github.nodyssey.data.composer.PostEditTarget
import io.github.nodyssey.model.PostContent
import io.github.nodyssey.model.ReactionAction
import io.github.nodyssey.ui.common.BottomPullToRefreshBox
import io.github.nodyssey.ui.common.PageJumpRail
import io.github.nodyssey.ui.common.SiteErrorSnackbar
import io.github.nodyssey.ui.common.SiteErrorState
import io.github.nodyssey.ui.common.describedAsLoading
import io.github.nodyssey.ui.common.rememberChallengeAction
import io.github.nodyssey.ui.common.rememberShareText
import io.github.nodyssey.ui.compare.LocalReportOrigin
import io.github.nodyssey.ui.compare.ReportOrigin
import io.github.nodyssey.ui.composer.FloorReference
import io.github.nodyssey.ui.resources.Res
import io.github.nodyssey.ui.resources.action_back
import io.github.nodyssey.ui.resources.action_copy_link
import io.github.nodyssey.ui.resources.action_more
import io.github.nodyssey.ui.resources.action_open_in_browser
import io.github.nodyssey.ui.resources.action_refresh
import io.github.nodyssey.ui.resources.action_share
import io.github.nodyssey.ui.resources.post_link_copied
import io.github.nodyssey.ui.resources.post_open_original
import io.github.nodyssey.ui.resources.post_reply_action
import io.github.nodyssey.ui.resources.post_share_image
import io.github.nodyssey.ui.resources.post_share_image_failed
import io.github.nodyssey.ui.resources.post_share_image_generating
import io.github.nodyssey.ui.resources.post_track_full
import io.github.nodyssey.ui.resources.post_track_thread
import io.github.nodyssey.ui.resources.post_tracked
import io.github.nodyssey.ui.resources.post_untrack_thread
import io.github.nodyssey.ui.sticker.ImageActionsSheet
import io.github.nodyssey.ui.sticker.LocalImageActions
import io.github.nodyssey.ui.sticker.rememberImageActionsState
import io.github.plaza.core.net.SiteError
import io.github.plaza.core.richtext.InlineNode
import io.github.plaza.core.richtext.RichNode
import io.github.plaza.designsys.component.LoadingState
import io.github.plaza.designsys.component.PlazaExtendedFab
import io.github.plaza.designsys.component.PlazaFabHeight
import io.github.plaza.designsys.component.PlazaIcons
import io.github.plaza.designsys.component.rememberClipboardCopy
import io.github.plaza.designsys.theme.PlazaTheme
import io.github.plaza.designsys.theme.Sizes
import io.github.plaza.designsys.theme.Spacing
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PostDetailScreen(
    state: PostDetailUiState,
    postUrl: String,
    onBack: () -> Unit,
    onOpenBrowser: (String) -> Unit,
    onImageClick: (String) -> Unit,
    onRetry: () -> Unit,
    onLoadMore: () -> Unit,
    modifier: Modifier = Modifier,
    /** [onRetry] as a pull gesture; separate so the view model can route it to its own indicator. */
    onPullRefresh: () -> Unit = onRetry,
    /** The same gesture at the other end of a finished thread — see [PostDetailViewModel.refreshTail]. */
    onRefreshTail: () -> Unit = {},
    /** Re-fetches the given page in place — the 刷新 menu item, aimed at the page on screen. */
    onRefreshPage: (Int) -> Unit = { onRetry() },
    onLoadPage: (Int) -> Unit = { onLoadMore() },
    /**
     * Fetches a page adjoining the loaded ones without moving the reader — the step controls scroll
     * into it themselves. See [PostDetailViewModel.extendToPage].
     */
    onExtendToPage: (Int) -> Unit = onLoadPage,
    /** Scrolls to a floor, fetching its page first when that floor is not loaded. */
    onJumpToFloor: (String) -> Unit = {},
    onScrollHandled: () -> Unit = {},
    /** Reports where the reader is, so a later visit can offer to come back to it. */
    onReadingPositionChange: (Int, String?) -> Unit = { _, _ -> },
    /** Returns to where a previous visit left off; only reachable when there was one. */
    onResumeReading: () -> Unit = {},
    showBackButton: Boolean = true,
    /** Opens the sign-in page. Separate from [onOpenBrowser] because "登录" is not "看看网页版". */
    onSignIn: () -> Unit = { onOpenBrowser(postUrl) },
    /** Clears a Cloudflare challenge on this thread's own URL. */
    onVerify: (String) -> Unit,
    /** `null` opens an empty reply; a floor addresses one (6d). The editor itself is hosted by the route. */
    onReply: (FloorReference?) -> Unit = {},
    /** Appends one more 引用 block to whatever the editor already holds. */
    onQuote: (FloorReference) -> Unit = {},
    /**
     * 编辑. Offered only where [PostContent.isMine] says the site itself would offer it, which is
     * also the only case where the endpoint would accept the write.
     */
    onEdit: (PostEditTarget) -> Unit = {},
    /** Spends one mark on a floor. Confirmation, where the site has one, happens before this. */
    onReact: (Long, ReactionAction) -> Unit = { _, _ -> },
    /** Asked for when a 投喂 confirmation opens, so it can say whether this one is free. */
    onLoadFreeChickenLegs: () -> Unit = {},
    onReactionFailureShown: () -> Unit = {},
    /** Collects the thread, or takes it out. Whole-thread, so only the opening post offers it. */
    onCollect: () -> Unit = {},
    onCollectFailureShown: () -> Unit = {},
    /** 追踪新回复 / 取消追踪, from the overflow menu. */
    onToggleTrack: () -> Unit = {},
    onTrackMessageShown: () -> Unit = {},
    /**
     * Draws the votes embedded in the body and the comments.
     *
     * Supplied by the navigation layer, which is the only place that can reach [AppContainer] to
     * build a per-vote ViewModel. Defaults to nothing, which is what a preview or a screen test wants.
     */
    voteContent: @Composable (Long) -> Unit = {},
    stardustContent: (@Composable (RichNode.StardustReceive) -> Unit)? = null,
    /** Hides the bottom toolbar while the editor covers it. */
    replyOpen: Boolean = false,
    /** Body/comment links. Separate from [onOpenBrowser] so our own URLs can stay in the app. */
    onLinkClick: (String) -> Unit = onOpenBrowser,
    /** Opens the tapped author's space. */
    onAuthorClick: (Long) -> Unit = {},
    /**
     * Hands a picture of a floor to the platform's share sheet, answering whether it did. Null — a
     * preview, a test, a platform with no sheet — hides 分享为图片 from the floor panel.
     */
    shareImage: (suspend (ImageBitmap, String?) -> Boolean)? = null,
) {
    val scope = rememberCoroutineScope()
    var confirmTarget by remember { mutableStateOf<ReactionConfirm?>(null) }

    /** The floor whose 1c panel is open — from its ⋯, or a long press on its card. */
    var floorActions by remember { mutableStateOf<FloorActions?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }

    /** The floor 分享为图片 is drawing, from the panel's tap until the share sheet has it. */
    var shareImageOf by remember { mutableStateOf<PostContent?>(null) }
    var showPageSheet by remember { mutableStateOf(false) }
    val density = LocalDensity.current

    /**
     * The room the thread keeps below itself: the tallest [DetailBottomActions] has measured to.
     *
     * Not a written-down number, because there is no single right one to write. The rail stands two
     * keys taller expanded than retracted, and the reply FAB grows with the reader's text scale, so
     * the controls are anywhere between roughly 140dp and 240dp tall depending on the state and the
     * phone. Keyed on the density so a change of text scale measures again from scratch rather than
     * keeping a mark set at the old one.
     *
     * The tallest rather than the current height, and that is the part that matters on a thread
     * short enough to fit one screen. Retracting the rail is a scroll gesture, and this room is what
     * makes such a thread scrollable at all — so following the height back down would shorten the
     * list mid-drag, bounce the reader to a top they never left, and unfold the rail again over the
     * floor it had just moved off. The high-water mark keeps that loop from existing: a long thread
     * ends a rail's-worth of air above a retracted rail, which is the same air the reader sees the
     * moment they scroll back up and it unfolds.
     *
     * [ThreadBottomBarRoom] is the first frame's answer, before there is anything to measure.
     */
    var bottomActionsHeight by remember(density) { mutableStateOf(ThreadBottomBarRoom) }
    val scrollState =
        rememberThreadScrollState(
            state = state,
            showPageSheet = showPageSheet,
            onLoadMore = onLoadMore,
            onLoadPage = onLoadPage,
            onExtendToPage = onExtendToPage,
            onJumpToFloor = onJumpToFloor,
            onScrollHandled = onScrollHandled,
            onReadingPositionChange = onReadingPositionChange,
        )

    /**
     * 点标题看正文 — the way back to the opening post from a read that started past it.
     *
     * Offered only when the body is genuinely absent, which is a thread opened straight onto a later
     * page and never cached before: NodeSeek serves the opening post on page 1 alone. Page 1 is then
     * fetched like any other page, and [firstIndexOfPage] lands the scroll on the top of the list
     * rather than on that page's first floor, because the post is what was asked for.
     *
     * "Genuinely absent" means floors arrived and the post was not among them — not merely that
     * nothing has arrived yet. A thread still loading has no body either, and this used to offer the
     * button to it; nobody saw that until the loading state started drawing the real header, at
     * which point the button appeared for the length of the fetch and then vanished, dropping
     * everything under it — including an avatar still settling out of its flight — by its own
     * height.
     *
     * Same answer the site gives — its title is a link to `/post-703863-1` — rather than a control of
     * our own, so a reader who knows the web knows this one.
     */
    val openOriginalPost: (() -> Unit)? =
        if (state.body == null && state.comments.isNotEmpty()) ({ scrollState.goToPage(1) }) else null

    /**
     * One mark on one floor, from wherever it was asked for — the floor's own row, or a tile of its
     * 1c panel. Both go through the same gates, so neither can spend what the other would have asked
     * about first.
     */
    val latestState by rememberUpdatedState(state)
    val latestOnSignIn by rememberUpdatedState(onSignIn)
    val latestOnReact by rememberUpdatedState(onReact)
    val latestOnLoadFreeChickenLegs by rememberUpdatedState(onLoadFreeChickenLegs)
    val latestOnEdit by rememberUpdatedState(onEdit)
    val latestOnCollect by rememberUpdatedState(onCollect)
    val reactTo: (PostContent, ReactionAction) -> Unit =
        remember {
            { content, action ->
                val commentId = content.commentId
                when {
                    // Same rule as the editor: the account has to exist before the action, not after a
                    // rejection that also spent the tap.
                    !latestState.isSignedIn -> latestOnSignIn()

                    commentId == null -> Unit

                    // 点赞 costs nothing and the site does not confirm it either.
                    action == ReactionAction.Upvote -> latestOnReact(commentId, action)

                    else -> {
                        confirmTarget = ReactionConfirm(content, commentId, action)
                        if (action == ReactionAction.ChickenLeg) latestOnLoadFreeChickenLegs()
                    }
                }
            }
        }
    val handleOpenFloorActions: (FloorActions) -> Unit = remember { { floorActions = it } }
    val handleEditFloor: (PostEditTarget) -> Unit =
        remember {
            { target ->
                // Same gate as everything else that writes: an expired session is
                // discovered before the editor opens, not after a save is refused.
                if (latestState.isSignedIn) latestOnEdit(target) else latestOnSignIn()
            }
        }
    val handleCollect: () -> Unit =
        remember {
            // Same gate as the editor and the marks: the account has to exist before
            // the action, not after a rejection that also spent the tap.
            { if (latestState.isSignedIn) latestOnCollect() else latestOnSignIn() }
        }
    val reportOrigin = remember(state.postId, state.title) { ReportOrigin(state.postId, state.title) }

    val imageActions = rememberImageActionsState()
    ImageActionsSheet(imageActions, snackbarHostState)

    Scaffold(
        modifier = modifier,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            DetailTopBar(
                title = state.title,
                showTitle = { scrollState.showCollapsedTitleState.value },
                onTitleClick = openOriginalPost,
                postUrl = postUrl,
                onBack = onBack,
                onOpenInBrowser = { onOpenBrowser(postUrl) },
                onRefresh = { onRefreshPage(scrollState.visiblePageState.value) },
                showBackButton = showBackButton,
                tracked = state.tracked,
                onToggleTrack = onToggleTrack,
            )
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            // First in the Box, though it is never drawn: see [FloorShareCapture].
            val sharing = shareImageOf
            if (sharing != null && shareImage != null) {
                val generating = stringResource(Res.string.post_share_image_generating)
                val failed = stringResource(Res.string.post_share_image_failed)
                val shareLabel = stringResource(Res.string.post_share_image)
                LaunchedEffect(sharing) { snackbarHostState.showSnackbar(generating, duration = SnackbarDuration.Indefinite) }
                FloorShareCapture(
                    content = sharing,
                    threadTitle = state.title,
                    postUrl = postUrl,
                    onCaptured = { image ->
                        scope.launch {
                            shareImageOf = null
                            snackbarHostState.currentSnackbarData?.dismiss()
                            val shared = image != null && shareImage(image, shareLabel)
                            if (!shared) snackbarHostState.showSnackbar(failed)
                        }
                    },
                )
            }
            val error = state.error
            if (state.hasContent && error is SiteError.Cloudflare) {
                val verify = rememberChallengeAction(error, onVerify, retry = null)
                SiteErrorSnackbar(
                    error = error,
                    snackbarHostState = snackbarHostState,
                    onShown = {},
                    onVerify = { verify() },
                )
            }
            when {
                /*
                 * Only where nothing told us anything about this thread — a notification, a deep
                 * link, a cold start into a restored destination.
                 *
                 * A thread opened from a list does *not* come through here, even while it is still
                 * loading. It goes straight to [ThreadList], which draws what the list already knew
                 * and grey bars for the rest. Sending it here instead would put the loading state
                 * and the thread in two different subtrees, and swapping one for the other disposes
                 * the four shared elements mid-landing and flies them again.
                 */
                !state.hasContent && state.isLoading && state.preview == null ->
                    UnopenedThreadSkeleton()

                !state.hasContent && error != null ->
                    SiteErrorState(
                        reloadsOnSessionChange = true,
                        error = error,
                        onRetry = onRetry,
                        // A locked thread is fixed by signing in, not by loading it again in a
                        // browser; a challenge is fixed on this thread's own URL. Both are named
                        // rather than folded into [onOpenBrowser] by a `when` here — picking the
                        // recovery per error is SiteErrorState's job, and the copy of that decision
                        // this used to hold is exactly the copy that goes stale.
                        onOpenBrowser = { onOpenBrowser(postUrl) },
                        onVerify = onVerify,
                        onSignIn = onSignIn,
                        // 等级不足 has no action that clears it, so the way out is the only button —
                        // and this screen, unlike a tab root, always has somewhere to go back to.
                        onBack = onBack.takeIf { showBackButton },
                    )

                else ->
                    PullToRefreshBox(
                        isRefreshing = state.isRefreshing,
                        onRefresh = onPullRefresh,
                    ) {
                        // The same gesture at the foot of a thread the site has no more pages of:
                        // where auto-append stops, dragging on re-reads the last page and brings in
                        // the floors posted since. Disabled while a next page exists, because there
                        // the drag already means "load it".
                        BottomPullToRefreshBox(
                            isRefreshing = state.isRefreshingTail,
                            onRefresh = onRefreshTail,
                            enabled = state.hasContent && !state.hasNextPage && !state.isAppending,
                            // Clear of the floating controls rather than under them: the same room
                            // the list's last floor keeps puts the spinner where it can be seen.
                            indicatorBottomPadding = bottomActionsHeight,
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            // Which thread a report on these floors came from, for 测评对比's basket;
                            // each floor adds its own number on top. See [LocalReportOrigin].
                            CompositionLocalProvider(
                                LocalReportOrigin provides reportOrigin,
                                // 1a: a long press on a picture in any floor opens the sheet above.
                                LocalImageActions provides imageActions.open,
                            ) {
                                ToolbarScrollHost(
                                    expanded = { scrollState.toolbarExpandedState.value },
                                    onExpand = scrollState.onExpandToolbar,
                                    onCollapse = scrollState.onCollapseToolbar,
                                ) { scrollModifier ->
                                    ThreadList(
                                        state = state,
                                        listState = scrollState.listState,
                                        bottomRoom = bottomActionsHeight,
                                        onOpenOriginalPost = openOriginalPost,
                                        onOpenBrowser = onLinkClick,
                                        onImageClick = onImageClick,
                                        onJumpToFloor = scrollState.onJumpToFloor,
                                        onReact = reactTo,
                                        onOpenFloorActions = handleOpenFloorActions,
                                        onReplyToFloor = onReply,
                                        onQuoteFloor = onQuote,
                                        onEditFloor = handleEditFloor,
                                        onAuthorClick = onAuthorClick,
                                        onCollect = handleCollect,
                                        voteContent = voteContent,
                                        stardustContent = stardustContent,
                                        onTitleBottom = scrollState.onTitleBottom,
                                        modifier = scrollModifier,
                                    )
                                }
                            }
                        }
                    }
            }

            // A jump replaces the whole list, so the append spinner at its foot would be pointing at
            // content that is on its way out. This says "a different page is coming" where the reader
            // is already looking — and it is the only feedback between the tap and the new page.
            // A pull-to-refresh is the one load excused: its own indicator is already saying it.
            if (state.isLoading && !state.isRefreshing && state.hasContent) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().align(Alignment.TopCenter).describedAsLoading(),
                )
            }

            if (state.hasContent && !replyOpen) {
                DetailBottomActions(
                    toolbarExpanded = { scrollState.toolbarExpandedState.value },
                    page = { scrollState.visiblePageState.value },
                    totalPages = state.totalPages,
                    onPrevious = { page -> scrollState.goToPage((page - 1).coerceAtLeast(1)) },
                    onNext = { page -> scrollState.goToPage((page + 1).coerceAtMost(latestState.totalPages)) },
                    onPageClick = { showPageSheet = true },
                    onReply = { onReply(null) },
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .onSizeChanged { size ->
                            val measured = with(density) { size.height.toDp() }
                            if (measured > bottomActionsHeight) bottomActionsHeight = measured
                        },
                )
            }
        }
    }

    confirmTarget?.let { target ->
        ReactionConfirmDialog(
            target = target,
            freeChickenLegs = state.freeChickenLegs,
            onDismiss = { confirmTarget = null },
            onConfirm = {
                confirmTarget = null
                onReact(target.commentId, target.action)
            },
        )
    }

    floorActions?.let { target ->
        // The floor as it is now, not as it was when the panel opened: a mark landing while the
        // panel is up has to turn its tile to 已表态 rather than leave it offering a second spend.
        val live = state.contentWithId(target.content.commentId) ?: target.content
        FloorActionSheet(
            content = live,
            actions = target,
            pending = state.pendingReactionFor(live),
            freeChickenLegs = state.freeChickenLegs,
            onDismiss = { floorActions = null },
            onReact = { action ->
                floorActions = null
                reactTo(live, action)
            },
            onShareImage = if (shareImage != null && shareImageOf == null) ({ shareImageOf = live }) else null,
        )
    }
    // The 投喂 tile says whether today's feed is free, which only the site knows. Asked for as the
    // panel opens — the same once-per-thread request the confirmation makes — and only for an
    // account that could spend one.
    val actionsOpen = floorActions != null
    LaunchedEffect(actionsOpen) {
        if (actionsOpen && state.isSignedIn) onLoadFreeChickenLegs()
    }

    // The site's own sentence is the whole value here — "鸡腿不足", "已经进行过加鸡腿操作" — so it is
    // shown verbatim, and our wording only stands in for the failures that never reached the site.
    //
    // A wall is the exception, and the reason this goes through [SiteErrorSnackbar]: Cloudflare and
    // a signed-out account send no sentence and are not cleared by pressing again, so they get the
    // control that does clear them. No 重试 — a mark is spent on one floor, and this far from the
    // tap there is nothing left to name.
    val failure = state.reactionFailure
    SiteErrorSnackbar(
        error = failure?.error,
        snackbarHostState = snackbarHostState,
        onShown = onReactionFailureShown,
        detail = failure?.detail,
        onVerify = onVerify,
        onSignIn = onSignIn,
    )

    // Same treatment for the star, kept separate so a refused collection and a refused mark cannot
    // clear each other's message.
    val collectFailure = state.collectFailure
    SiteErrorSnackbar(
        error = collectFailure?.error,
        snackbarHostState = snackbarHostState,
        onShown = onCollectFailureShown,
        detail = collectFailure?.detail,
        onVerify = onVerify,
        onSignIn = onSignIn,
        onRetry = onCollect,
    )

    // Shown, then consumed — the order `SiteErrorSnackbar` uses, so clearing the message cannot
    // cancel the effect that is showing it.
    val trackTracked = stringResource(Res.string.post_tracked)
    val trackFull = stringResource(Res.string.post_track_full)
    LaunchedEffect(state.trackMessage) {
        val message = state.trackMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(if (message == TrackMessage.TRACKED) trackTracked else trackFull)
        onTrackMessageShown()
    }

    if (showPageSheet) {
        ThreadPageJumpSheet(
            state = state,
            currentPage = scrollState.visiblePageState.value,
            onDismiss = { showPageSheet = false },
            onGoToPage = scrollState::goToPage,
            onGoToLatest = scrollState::goToLatest,
            onResumeReading = onResumeReading,
            onJumpToFloor = onJumpToFloor,
        )
    }
}

@Composable
private fun ToolbarScrollHost(
    expanded: () -> Boolean,
    onExpand: () -> Unit,
    onCollapse: () -> Unit,
    content: @Composable (Modifier) -> Unit,
) {
    content(
        Modifier.floatingToolbarVerticalNestedScroll(
            expanded = expanded(),
            onExpand = onExpand,
            onCollapse = onCollapse,
        ),
    )
}

@Composable
private fun DetailBottomActions(
    toolbarExpanded: () -> Boolean,
    page: () -> Int,
    totalPages: Int,
    onPrevious: (Int) -> Unit,
    onNext: (Int) -> Unit,
    onPageClick: () -> Unit,
    onReply: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val expanded = toolbarExpanded()
    val currentPage = page()
    Column(
        modifier = modifier.padding(Spacing.lg),
        horizontalAlignment = Alignment.End,
        // 4dp, not 8: the rail's bottom key already carries 4dp of touch-target slack under its
        // paint, and the two together are the 8dp the design puts between the rail and the FAB.
        verticalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        PageJumpRail(
            expanded = expanded,
            page = currentPage,
            totalPages = totalPages,
            onPrevious = { onPrevious(currentPage) },
            onNext = { onNext(currentPage) },
            onPageClick = onPageClick,
        )
        // The screen's own FAB rather than the toolbar's: 回复 is the one action here that must stay
        // where the thumb last left it, and Material's toolbar rounds its FAB up to 80dp the moment
        // the bar collapses. Shrinking to an icon is the whole of the change it makes now.
        PlazaExtendedFab(
            text = stringResource(Res.string.post_reply_action),
            icon = PlazaIcons.Reply,
            onClick = onReply,
            expanded = expanded,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DetailTopBar(
    title: String,
    showTitle: () -> Boolean,
    /** Jumps to the opening post, for the reads that start on a page without one. Null when there is nothing to jump to. */
    onTitleClick: (() -> Unit)?,
    postUrl: String,
    onBack: () -> Unit,
    onOpenInBrowser: () -> Unit,
    onRefresh: () -> Unit,
    showBackButton: Boolean,
    /** Null hides 追踪新回复: this build has nowhere to keep the list. */
    tracked: Boolean? = null,
    onToggleTrack: () -> Unit = {},
) {
    var menuOpen by remember { mutableStateOf(false) }
    val shareText = rememberShareText()
    val copy = rememberClipboardCopy()
    val openOriginalPostLabel = stringResource(Res.string.post_open_original)
    val linkCopied = stringResource(Res.string.post_link_copied)
    val shareLabel = stringResource(Res.string.action_share)

    TopAppBar(
        title = {
            // Clickable only while the bar is actually showing the title: the collapsed bar is where
            // a reader deep in someone else's page 7 meets the title at all, and an invisible tap
            // target over an empty bar is worse than no affordance.
            val visible = showTitle()
            val jump = onTitleClick?.takeIf { visible }
            Text(
                text = if (visible) title else "",
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = if (jump != null) {
                    Modifier.clickable(onClick = jump).semantics {
                        contentDescription = openOriginalPostLabel
                    }
                } else {
                    Modifier
                },
            )
        },
        navigationIcon = {
            if (showBackButton) {
                IconButton(onClick = onBack) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(Res.string.action_back),
                        modifier = Modifier.size(TopBarIconSize),
                    )
                }
            }
        },
        actions = {
            IconButton(onClick = onOpenInBrowser) {
                Icon(
                    PlazaIcons.OpenInNew,
                    contentDescription = stringResource(Res.string.action_open_in_browser),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(TopBarIconSize),
                )
            }
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(
                        Icons.Default.MoreVert,
                        contentDescription = stringResource(Res.string.action_more),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(TopBarIconSize),
                    )
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    // The menu twin of pull-to-refresh, for the reader who is thirty floors down and
                    // not about to scroll back up to pull.
                    DropdownMenuItem(
                        text = { Text(stringResource(Res.string.action_refresh)) },
                        onClick = {
                            menuOpen = false
                            onRefresh()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(Res.string.action_copy_link)) },
                        onClick = {
                            copy("post", postUrl, linkCopied)
                            menuOpen = false
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(shareLabel) },
                        onClick = {
                            menuOpen = false
                            shareText("$title\n$postUrl", shareLabel)
                        },
                    )
                    tracked?.let { on ->
                        DropdownMenuItem(
                            text = {
                                Text(stringResource(if (on) Res.string.post_untrack_thread else Res.string.post_track_thread))
                            },
                            onClick = {
                                menuOpen = false
                                onToggleTrack()
                            },
                        )
                    }
                }
            }
        },
        // Flush with the page: the bar is part of the grey the cards sit on, not a band of its own.
        colors =
        TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background,
            scrolledContainerColor = MaterialTheme.colorScheme.background,
        ),
        // A step under Material's 64dp, as 2b draws it: the bar holds three icons and, once the title
        // has scrolled away, one line of it. The buttons keep their 48dp targets.
        expandedHeight = TopBarHeight,
    )
}

private val TopBarHeight = 48.dp

private val TopBarIconSize = 20.dp

/**
 * The room to keep below the thread until the floating controls have been measured — one frame.
 *
 * The retracted rail's own arithmetic: the group's 16dp of bottom padding, the FAB, the 4dp gap
 * above it, and the single page key the rail keeps when its arrows are away, plus a line of air. An
 * underestimate on the frame it is used for is invisible; the measurement replaces it before
 * anything is scrolled.
 */
private val ThreadBottomBarRoom =
    Spacing.lg + PlazaFabHeight + Spacing.xs + Sizes.minTouchTarget + Spacing.sm

// -------------------------------------------------------------------------------------------------

private fun previewContent(
    floor: String,
    author: String,
    text: String,
    op: Boolean = false,
    quote: Pair<String, String>? = null,
) = PostContent(
    commentId = floor.hashCode().toLong(),
    floor = floor,
    authorName = author,
    authorUid = 1,
    avatarUrl = null,
    isOriginalPoster = op,
    badges = emptyList(),
    createdAtText = "47分钟前",
    createdAtTitle = null,
    categoryTitle = "日常",
    nodes =
    listOf(
        RichNode.Paragraph(
            buildList {
                quote?.let { (name, target) ->
                    add(InlineNode.QuoteRef(name = name, floor = target, url = "/post-1$target"))
                }
                add(InlineNode.Text(text))
            },
        ),
    ),
)

internal val previewState =
    PostDetailUiState(
        title = "为啥nodequality复制格式非常慢，是电脑问题还是怎么回事",
        body =
        previewContent(
            floor = "#0",
            author = "花田错不错",
            text = "nodequality出来的结果，复制格式，后台等了半个小时都没复制好，因为一直没有显示文件下载。",
            op = true,
        ),
        comments =
        listOf(
            previewContent("#1", "jkjoy", "服务器原因吧"),
            previewContent("#2", "linda", "你自己的问题，自查"),
            previewContent("#3", "zhh123", "你试试前台等"),
            previewContent(
                "#4",
                "花田错不错",
                " 只等了几分钟，等不及就后台了",
                op = true,
                quote = "zhh123" to "#3",
            ),
        ),
    )

@Preview(showBackground = true, widthDp = 360, heightDp = 800, name = "Post detail")
@Composable
private fun PostDetailPreview() {
    PlazaTheme {
        PostDetailScreen(
            state = previewState,
            postUrl = "https://www.nodeseek.com/post-1-1",
            onBack = {},
            onOpenBrowser = {},
            onVerify = {},
            onImageClick = {},
            onRetry = {},
            onLoadMore = {},
        )
    }
}

@Preview(showBackground = true, widthDp = 360, heightDp = 800, name = "Post detail · dark")
@Composable
private fun PostDetailDarkPreview() {
    PlazaTheme(darkTheme = true) {
        PostDetailScreen(
            state = previewState,
            postUrl = "https://www.nodeseek.com/post-1-1",
            onBack = {},
            onOpenBrowser = {},
            onVerify = {},
            onImageClick = {},
            onRetry = {},
            onLoadMore = {},
        )
    }
}

@Suppress("UnusedPrivateMember")
@Preview(showBackground = true, widthDp = 360, heightDp = 800, name = "Post detail · skeleton")
@Composable
private fun PostDetailSkeletonPreview() {
    PlazaTheme { UnopenedThreadSkeleton() }
}

@Suppress("UnusedPrivateMember")
@Preview(showBackground = true, widthDp = 360, heightDp = 400, name = "Post detail · loading spinner")
@Composable
private fun LoadingStatePreview() {
    PlazaTheme { LoadingState() }
}
