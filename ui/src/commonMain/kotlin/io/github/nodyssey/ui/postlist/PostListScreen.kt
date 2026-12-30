package io.github.nodyssey.ui.postlist

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.packInts
import androidx.compose.ui.util.unpackInt1
import androidx.compose.ui.util.unpackInt2
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.LoadState
import androidx.paging.PagingData
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemContentType
import androidx.paging.compose.itemKey
import io.github.nodyssey.core.ActiveSite
import io.github.nodyssey.core.NodeSeekSite
import io.github.nodyssey.core.Site
import io.github.nodyssey.data.Board
import io.github.nodyssey.data.FeedPost
import io.github.nodyssey.data.OfflineFirstPostRepository
import io.github.nodyssey.model.FeedSort
import io.github.nodyssey.model.PostSummary
import io.github.nodyssey.ui.common.BoardTag
import io.github.nodyssey.ui.common.CollapsingHeader
import io.github.nodyssey.ui.common.EmptyFeedState
import io.github.nodyssey.ui.common.FeedSortOrder
import io.github.nodyssey.ui.common.JumpDestination
import io.github.nodyssey.ui.common.LocalThreadTransition
import io.github.nodyssey.ui.common.NavigationBarScrollConnection
import io.github.nodyssey.ui.common.NavigationDirectionThreshold
import io.github.nodyssey.ui.common.PageJumpRail
import io.github.nodyssey.ui.common.PageJumpSheet
import io.github.nodyssey.ui.common.PostBadges
import io.github.nodyssey.ui.common.PostReplyStat
import io.github.nodyssey.ui.common.SelectableMenuItem
import io.github.nodyssey.ui.common.SiteErrorState
import io.github.nodyssey.ui.common.SortMenuItem
import io.github.nodyssey.ui.common.UserNoteTag
import io.github.nodyssey.ui.common.collectPagesAtRest
import io.github.nodyssey.ui.common.compactCount
import io.github.nodyssey.ui.common.postCardTitleStyle
import io.github.nodyssey.ui.common.rememberChallengeAction
import io.github.nodyssey.ui.common.settleOn
import io.github.nodyssey.ui.common.sharedThreadAuthor
import io.github.nodyssey.ui.common.sharedThreadAvatar
import io.github.nodyssey.ui.common.sharedThreadBoard
import io.github.nodyssey.ui.common.sharedThreadTitle
import io.github.nodyssey.ui.common.shortMessage
import io.github.nodyssey.ui.common.siteErrorRecovery
import io.github.nodyssey.ui.common.snackbarDuration
import io.github.nodyssey.ui.common.webViewUrl
import io.github.nodyssey.ui.common.withoutBottom
import io.github.nodyssey.ui.resources.Res
import io.github.nodyssey.ui.resources.action_create_post
import io.github.nodyssey.ui.resources.action_sort
import io.github.nodyssey.ui.resources.action_switch_site
import io.github.nodyssey.ui.resources.feed_page_size_note
import io.github.nodyssey.ui.resources.home_search_hint
import io.github.nodyssey.ui.resources.page_jump_newest
import io.github.nodyssey.ui.resources.post_badge_pinned
import io.github.nodyssey.ui.resources.post_last_reply_by
import io.github.nodyssey.ui.resources.post_view_count
import io.github.nodyssey.ui.resources.site_switch_next_launch
import io.github.nodyssey.ui.resources.site_switch_separate_sessions
import io.github.nodyssey.ui.resources.site_switch_signed_in_as
import io.github.nodyssey.ui.resources.tab_profile
import io.github.nodyssey.ui.settings.rememberSiteSwitch
import io.github.nodyssey.ui.settings.siteSwitchRestartsApp
import io.github.nodyssey.ui.theme.CardPostFrame
import io.github.nodyssey.ui.theme.LocalThemePack
import io.github.nodyssey.ui.theme.PostFrame
import io.github.plaza.core.TimeFormat
import io.github.plaza.core.net.SiteError
import io.github.plaza.designsys.component.AppendSpinner
import io.github.plaza.designsys.component.AvatarShape
import io.github.plaza.designsys.component.LayerCardGap
import io.github.plaza.designsys.component.LayerPageGutter
import io.github.plaza.designsys.component.MetaStat
import io.github.plaza.designsys.component.PlazaExtendedFab
import io.github.plaza.designsys.component.PlazaFabHeight
import io.github.plaza.designsys.component.PlazaIcons
import io.github.plaza.designsys.component.PrefetchAvatars
import io.github.plaza.designsys.component.SkeletonBar
import io.github.plaza.designsys.component.UserAvatar
import io.github.plaza.designsys.theme.LocalPlazaLayers
import io.github.plaza.designsys.theme.PlazaTheme
import io.github.plaza.designsys.theme.Sizes
import io.github.plaza.designsys.theme.Spacing
import io.github.plaza.designsys.theme.cardBorder
import io.github.plaza.designsys.theme.cardBorderStroke
import io.github.plaza.designsys.theme.cardShadow
import io.github.plaza.designsys.theme.readableWidth
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.stringResource

/**
 * Stateful entry point. It only wires the ViewModel to the stateless [PostListScreen] below, which is
 * what keeps the screen previewable and testable without a running app.
 */
@Composable
fun PostListRoute(
    viewModel: PostListViewModel,
    feedStates: HomeFeedStates,
    onPostClick: (FeedPost) -> Unit,
    onCreatePost: () -> Unit,
    onSearch: () -> Unit,
    onSignIn: () -> Unit,
    onVerify: (String) -> Unit,
    modifier: Modifier = Modifier,
    onAccountClick: () -> Unit = {},
    onNavigationBarHiddenChanged: (Boolean) -> Unit = {},
    reselectRequests: Int = 0,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    PostListScreen(
        state = state,
        // One stream per board, so the page sliding in beside the selected one has rows of its own.
        postsFor = { slug -> viewModel.feed(slug).collectAsLazyPagingItems() },
        feedStates = feedStates,
        onPostClick = onPostClick,
        onCreatePost = onCreatePost,
        onSearch = onSearch,
        onAccountClick = onAccountClick,
        onBoardClick = viewModel::selectCategory,
        onArrangementChange = viewModel::saveBoardArrangement,
        onSortChange = viewModel::selectSort,
        onGoToPage = viewModel::goToPage,
        onFindPageRow = viewModel::rowIndexOfPage,
        onSignInClick = onSignIn,
        // Straight through: the address to open comes off the failure itself now. It used to be
        // rebuilt here as "the list page the request used", which is right in principle and was
        // wrong in fact — for 综合 that URL is `/`, the one path NodeSeek does not challenge, so
        // 去验证 opened an ordinary home page and no pass was ever issued.
        onRecoverInBrowser = onVerify,
        modifier = modifier,
        onNavigationBarHiddenChanged = onNavigationBarHiddenChanged,
        reselectRequests = reselectRequests,
    )
}

/**
 * Stateless list.
 *
 * Rows arrive as [LazyPagingItems], so appending, retrying and the end-of-list condition are Paging's
 * concern rather than hand-written bookkeeping. Previews stay possible because a [PagingData] can be
 * built from a plain list.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PostListScreen(
    state: PostListUiState,
    /**
     * One board's rows.
     *
     * A function rather than a list because the pager decides how many boards are on screen: the
     * selected one always, and the one coming in beside it for as long as a swipe is in flight.
     */
    postsFor: @Composable (String?) -> LazyPagingItems<FeedPost>,
    onPostClick: (FeedPost) -> Unit,
    onBoardClick: (String?) -> Unit,
    onSortChange: (FeedSort) -> Unit,
    onSignInClick: () -> Unit,
    onRecoverInBrowser: (String) -> Unit,
    modifier: Modifier = Modifier,
    /**
     * Reloads the feed from a page it is not currently holding. Only 首页翻页栏 calls it, and only
     * when the target is genuinely absent — a page already in the window is scrolled to instead.
     */
    onGoToPage: (Int) -> Unit = {},
    /**
     * Where a page starts among the rows already stored, or null when none of it is. Answered by the
     * database rather than by [postsFor], which holds one window and calls everything outside it
     * absent.
     */
    onFindPageRow: suspend (Int) -> Int? = { null },
    /** Where each board was last left off; see [HomeFeedStates] for who owns it and why. */
    feedStates: HomeFeedStates = rememberSaveable(saver = HomeFeedStates.Saver) { HomeFeedStates() },
    /** Commits an edit made on the board strip itself: the pill order, and which boards are parked. */
    onArrangementChange: (order: List<String>, parked: Set<String>) -> Unit = { _, _ -> },
    onCreatePost: () -> Unit = {},
    /** Opens 搜索 on top of this list, from the app bar's own action. */
    onSearch: () -> Unit = {},
    /** The account avatar at the end of the bar: 我的. */
    onAccountClick: () -> Unit = {},
    /** Keeps the host navigation bar hidden until the user deliberately scrolls toward the list start. */
    onNavigationBarHiddenChanged: (Boolean) -> Unit = {},
    /**
     * How many times the host has reported a tap on the already-selected 首页 tab. Any increase
     * reloads the feed and returns to its first row; the count itself means nothing, which is what
     * lets two taps in a row read as two requests without the host having to clear a flag afterwards.
     */
    reselectRequests: Int = 0,
) {
    /*
     * 左右滑动切换板块.
     *
     * The boards are pages of one pager, in the order the strip draws them, so a board arrives with
     * the finger rather than after it: the neighbour is composed and paging while the gesture is
     * still in flight, and a swipe that changes its mind halfway simply slides back.
     *
     * The pager is also what decides the gesture, and it is worth being explicit that this is *not*
     * hand-rolled: a `LazyColumn` inside claims a drag that crosses its own slop vertically first,
     * and from that moment the pager sees every change as consumed and cannot start. Scrolling and
     * paging therefore cannot both happen in one gesture, whichever way the thumb curves afterwards.
     */
    val boards = state.boards
    val selectedIndex = boards.indexOfFirst { it.slug == state.categorySlug }.coerceAtLeast(0)
    val pagerState = rememberPagerState(initialPage = selectedIndex) { boards.size }

    /*
     * The selected board's rows and its place in them: what the chrome around the pager is about —
     * 翻页栏, the stale-refresh snackbar, the 首页 tab's own "back to the top".
     *
     * The list state is the very object the selected page draws with; the rows are a second reader
     * of the same cached stream, and deliberately so. A page keeps the one presenter it was composed
     * with for as long as it exists, rather than being handed this one whenever the selection lands
     * on it: swapping a presenter under a live `LazyColumn` empties it for a frame, and an empty
     * list is a list whose scroll position has been clamped to the top. This copy reads the same
     * pages out of the same cache — `cachedIn` seeds a new presenter with them — and asks the
     * network for nothing; see [PostListViewModel.feed].
     */
    val posts = postsFor(state.categorySlug)
    val listState = feedStates.listState(state.categorySlug, state.sort)

    /*
     * The swipe reports its answer once, when the gesture comes to rest. Everything before that is a
     * gesture still being made, and a board selected halfway through one would reload the strip, the
     * page count and 翻页栏 under a finger that had not decided anything yet.
     *
     * Read through [rememberUpdatedState] rather than keyed on the boards: the strip commits a
     * reorder while the finger is still down, and restarting this collector would re-answer a
     * settled page whose index now names a different board.
     */
    val currentBoards by rememberUpdatedState(boards)
    val currentSlug by rememberUpdatedState(state.categorySlug)
    val currentOnBoardClick by rememberUpdatedState(onBoardClick)
    LaunchedEffect(pagerState) {
        pagerState.collectPagesAtRest { page ->
            // Coming to rest where the selection already is says nothing — that is every first
            // composition, and every page this effect was the one to move.
            currentBoards.getOrNull(page)?.takeIf { it.slug != currentSlug }?.let {
                currentOnBoardClick(it.slug)
            }
        }
    }

    /*
     * The other direction: a pill tapped, a board that stopped being selectable, a selection restored
     * with the screen. Only a step to the immediate neighbour is animated — a tap on a distant pill
     * would otherwise fly through every board between the two, fetching each on the way past.
     */
    LaunchedEffect(selectedIndex) { pagerState.settleOn(selectedIndex) }

    val directionThresholdPx = with(LocalDensity.current) { NavigationDirectionThreshold.toPx() }
    val currentOnNavigationBarHiddenChanged by
        rememberUpdatedState(onNavigationBarHiddenChanged)
    val navigationBarHiddenState = remember { mutableStateOf(false) }
    val navigationBarScrollConnection =
        remember(directionThresholdPx) {
            NavigationBarScrollConnection(directionThresholdPx) { hidden ->
                navigationBarHiddenState.value = hidden
                currentOnNavigationBarHiddenChanged(hidden)
            }
        }

    /*
     * The 排序 / 搜索 row rides the scroll; the board strip under it does not.
     *
     * Only the app bar is given a scroll behaviour, so the strip — which is navigation, and the one
     * thing a reader reaches for mid-feed — stays put while 排序 and 搜索 fold away. `enterAlways`
     * rather than the navigation bar's sticky threshold: the bar is what those two live in, and a
     * short drag back up has to be enough to reach them.
     */
    val topBarScrollBehavior = TopAppBarDefaults.enterAlwaysScrollBehavior()

    /**
     * Unfolds the app bar without a gesture, for the jumps that put the list back at its first row.
     *
     * The bar collapses only against scroll deltas it has consumed, so a programmatic scroll leaves it
     * folded at the top of the feed — the one place there is nothing left to scroll back up through.
     */
    fun revealTopBar() {
        topBarScrollBehavior.state.heightOffset = 0f
        topBarScrollBehavior.state.contentOffset = 0f
    }

    /*
     * Arriving somewhere the reader did not scroll to unfolds the app bar, and a jump also throws the
     * offset away.
     *
     * Two arrivals qualify. A new 排序 is a different feed drawn on a fresh set of list states, so
     * every board starts at its top. A jump is 翻页栏 sending *this* board somewhere: the rows are
     * replaced under the very list state that is holding an offset into the old ones. Both land the
     * reader at the head of a list without a gesture, and the bar folds only against deltas it has
     * consumed — a programmatic arrival produces none, so it would sit folded over a list with
     * nothing left to scroll back up through.
     *
     * A board is not one of those. It keeps its own place in its own list, so switching to one is an
     * arrival at exactly where that board was left — the app bar the reader had folded away included.
     * Unfolding it there made every swipe throw the bar back out over the rows.
     *
     * Remembered across leaving the composition, because opening a thread takes this screen out of it
     * and a plain `LaunchedEffect` would otherwise re-run on the way back and throw away the offset
     * the list had just restored.
     */
    var lastSlug by rememberSaveable { mutableStateOf(state.categorySlug.orEmpty()) }
    var lastSort by rememberSaveable { mutableStateOf(state.sort.name) }
    var lastStartPage by rememberSaveable { mutableIntStateOf(state.startPage) }
    LaunchedEffect(state.categorySlug, state.sort, state.startPage) {
        val slug = state.categorySlug.orEmpty()
        val sortChanged = state.sort.name != lastSort
        // A jump moves the board the reader is on; a different board arrives with a page of its own.
        val jumped = !sortChanged && slug == lastSlug && state.startPage != lastStartPage
        lastSlug = slug
        lastSort = state.sort.name
        lastStartPage = state.startPage
        if (!sortChanged && !jumped) return@LaunchedEffect
        revealTopBar()
        if (jumped) listState.scrollToItem(0)
    }

    // The host must not stay stuck bar-less if this screen leaves the composition.
    DisposableEffect(Unit) { onDispose { currentOnNavigationBarHiddenChanged(false) } }

    /*
     * Back to the start of the feed. Only the 首页 tab asks for this now — the wordmark that used to
     * be the second way in is gone with the rest of the title.
     *
     * The bar is revealed first and without waiting for the animation, because the request did not
     * come from a user scroll and the direction connection would otherwise leave the list sitting at
     * its top with no bar — the one position from which nothing can be reached.
     */
    val scope = rememberCoroutineScope()
    suspend fun scrollToTop() {
        navigationBarScrollConnection.reveal()
        revealTopBar()
        // Animating hundreds of rows past would take seconds and show nothing. Jumping to the last
        // screenful first costs the same gesture a fixed, short animation however deep the user is.
        if (listState.firstVisibleItemIndex > SCROLL_TO_TOP_ANIMATED_ITEMS) {
            listState.scrollToItem(SCROLL_TO_TOP_ANIMATED_ITEMS)
        }
        listState.animateScrollToItem(0)
    }
    /*
     * Which request has already been answered, remembered exactly as the board identity above is and
     * for the same reason: opening a thread takes this screen out of the composition, so a plain
     * `LaunchedEffect` on the count alone would run again on the way back and throw away the offset
     * the list had just restored. A tap that happened before the thread was opened is not a request
     * to scroll after returning from it.
     */
    var answeredRequest by rememberSaveable { mutableIntStateOf(reselectRequests) }
    LaunchedEffect(reselectRequests) {
        if (reselectRequests != answeredRequest) {
            answeredRequest = reselectRequests
            /*
             * Reload first, then travel. `refresh` returns at once and only flips the load state, so
             * the pull-to-refresh spinner is already turning while the list animates back — asking
             * for it after the animation would leave the tap looking unanswered for its whole length.
             */
            posts.refresh()
            scrollToTop()
        }
    }

    val refreshState = posts.loadState.refresh

    /*
     * A refresh that failed onto rows already on screen.
     *
     * The full-screen error below deliberately does not take this case — losing the cached feed over
     * a failed reload is worse than keeping it. But saying nothing at all leaves the reader pulling a
     * list that simply does not move, with no way to tell a quiet network from a quiet forum. It cost
     * a debugging session (2026-08-20: 私人 DNS 设成主机名, that DoT server unreachable, so every
     * refresh threw `UnknownHostException` and the screen looked merely stale).
     *
     * Keyed on the message: a refresh starting clears it to null, which cancels the snackbar the way
     * a new attempt should, and the next failure re-raises it even when it says the same thing.
     *
     * The button is [siteErrorRecovery]'s, not a hardcoded 重试. This strip is the *only* thing a
     * reader with a cached feed is shown — the full-screen state below takes over when there is
     * nothing cached — so 重试 on a Cloudflare wall left them pressing a button that earns the same
     * wall every time, with the web view that would clear it on a screen they never reached.
     */
    val snackbarHostState = remember { SnackbarHostState() }
    val staleRefreshError =
        (refreshState as? LoadState.Error)
            ?.takeIf { posts.itemCount > 0 }
            ?.error
            ?.toSiteError()
            ?: (posts.loadState.append as? LoadState.Error)?.error?.toSiteError() as? SiteError.Cloudflare
    if (staleRefreshError is SiteError.Cloudflare) {
        rememberChallengeAction(staleRefreshError, onRecoverInBrowser, retry = null)
    }
    val staleRefreshMessage = staleRefreshError?.shortMessage()
    val staleRefreshAction =
        staleRefreshError?.let { error ->
            siteErrorRecovery(
                error = error,
                onVerify = onRecoverInBrowser,
                onSignIn = onSignInClick,
                onRetry = posts::refresh,
            )
        }
    LaunchedEffect(staleRefreshMessage) {
        val error = staleRefreshError ?: return@LaunchedEffect
        val message = staleRefreshMessage ?: return@LaunchedEffect
        val result =
            snackbarHostState.showSnackbar(
                message = message,
                actionLabel = staleRefreshAction?.label,
                duration = snackbarDuration(error),
            )
        if (result == SnackbarResult.ActionPerformed) staleRefreshAction?.onClick?.invoke()
    }

    /*
     * 首页翻页栏 — off unless 设置 asks for it, and hidden while there is only one page to be on.
     *
     * It does not replace the scroll: pages still append as the reader reaches the foot, exactly as
     * they did before. What it adds is a way to *arrive* — the same pairing the comment thread and
     * 管理记录 use, and the reason the control is shared with them rather than written again here.
     */
    var showPageSheet by remember { mutableStateOf(false) }
    val showPageBar = state.pageBarEnabled && state.totalPages > 1 && posts.itemCount > 0
    // Only the row actually clicked / returning from a thread needs the four shared-element
    // modifiers; attaching them to every scrolling row registers ~40 active SharedBounds nodes
    // per screenful and adds heavy lookahead/layout overhead during fast flings.
    var transitionPostId by rememberSaveable { mutableStateOf<Long?>(null) }
    val threadTransition = LocalThreadTransition.current
    // Release the four shared-element nodes once the return flight has settled and the reader
    // resumes scrolling, so no residual SharedBounds/SharedElement nodes stay mounted in the feed.
    LaunchedEffect(listState, threadTransition, transitionPostId) {
        if (transitionPostId == null) return@LaunchedEffect
        snapshotFlow { listState.isScrollInProgress && threadTransition?.isTransitionActive != true }
            .first { it }
        transitionPostId = null
    }

    /*
     * The page the reader is looking at, which on an appending list is not the page most recently
     * fetched. Held rather than derived because a row can be a placeholder: outside the loaded window
     * there is no page to read off, and the last real answer beats a guess.
     */
    val visiblePageState = remember { mutableIntStateOf(state.startPage) }
    LaunchedEffect(posts, listState, state.startPage) {
        // A jump names its destination before the rows arrive, which is the one moment the reader is
        // watching the bar for confirmation that the tap landed.
        visiblePageState.intValue = state.startPage
        snapshotFlow { packInts(listState.firstVisibleItemIndex, posts.itemCount) }
            .collect { packed ->
                val index = unpackInt1(packed)
                val count = unpackInt2(packed)
                if (index >= count) return@collect
                // Rows from before the jump are still on screen while the replacement loads. The
                // window can never begin before the page it was sent to, so anything earlier than
                // that is a leftover rather than an answer.
                posts.peek(index)?.page?.takeIf { it >= state.startPage }?.let { visiblePageState.intValue = it }
            }
    }

    /**
     * 上一页 / 下一页 on a list that is one continuous scroll: the step is a scroll wherever it can be,
     * and only a page the feed has no way to reach by reading on is fetched as a new window.
     *
     * Three cases, in the order they are tried:
     *
     * The feed already holds the page — scroll to it. The row is very often a placeholder, and that
     * is the point: with placeholders on, a row the reader scrolled past keeps its index whether or
     * not Paging is still holding it in memory, and arriving there is what makes Paging fetch that
     * window back. Asking [LazyPagingItems] instead — which is what this did — asks whether the page
     * is in *memory*, and one step away it never is, so every step reloaded the feed from the network.
     *
     * The page right after the ones it holds — that is not somewhere to travel to, it is the rest of
     * this scroll. Reaching the foot is what asks the feed for it, exactly as scrolling there by hand
     * would, and when its rows land we carry on into them. Fetching it as a new window instead would
     * throw away every page above it to arrive at the one place the reader could have simply scrolled.
     *
     * Anything else — a jump, and a jump is what it gets.
     */
    fun goToPage(target: Int) {
        scope.launch {
            onFindPageRow(target)?.takeIf { it < posts.itemCount }?.let { index ->
                listState.animateScrollToItem(index)
                return@launch
            }
            // Contiguity is enough to tell "read on" from "jump": the stored pages run without gaps,
            // so a target whose predecessor is stored can only be the one past the end. Going the
            // other way never lands here — a stored predecessor would mean a stored target.
            val readsOn = posts.itemCount > 0 && target > FIRST_PAGE && onFindPageRow(target - 1) != null
            if (readsOn) {
                listState.animateScrollToItem(posts.itemCount - 1)
                val arrived =
                    withTimeoutOrNull(APPEND_WAIT_MILLIS) {
                        // itemCount is the row count Room reports, so it changes exactly when the
                        // appended page lands — one query per arrival rather than a poll.
                        snapshotFlow { posts.itemCount }.mapNotNull { onFindPageRow(target) }.first()
                    }
                if (arrived != null) {
                    listState.animateScrollToItem(arrived)
                    return@launch
                }
            }
            onGoToPage(target)
        }
    }

    Scaffold(
        modifier = modifier,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            Column {
                HomeHeader(
                    sort = state.sort,
                    onSortChange = onSortChange,
                    onSearch = onSearch,
                    account = state.account,
                    onAccountClick = onAccountClick,
                    scrollBehavior = topBarScrollBehavior,
                )
                BoardStripHost(
                    pagerState = pagerState,
                    boards = state.boards,
                    parkedBoards = state.parkedBoards,
                    selectedSlug = state.categorySlug,
                    onBoardClick = onBoardClick,
                    onArrangementChange = onArrangementChange,
                )
            }
        },
        floatingActionButton = {
            // With 翻页栏 on, 发帖 moves *into* the toolbar's own FAB slot rather than standing beside
            // it — two floating things in the same corner is what Material's slot exists to prevent,
            // and it is the arrangement the thread already ships with its 回复 button.
            if (!showPageBar) {
                // Follow the same sticky direction state as the navigation bar. Stopping cannot
                // briefly flip this value, so the built-in extended-FAB animation gets one stable
                // target.
                PlazaExtendedFab(
                    text = stringResource(Res.string.action_create_post),
                    icon = Icons.Default.Edit,
                    onClick = onCreatePost,
                    expanded = !navigationBarHiddenState.value,
                )
            }
        },
    ) { padding ->
        // The list runs on under the bottom bar and takes the bar's height as content padding — see
        // [withoutBottom].
        val bottomInset = padding.calculateBottomPadding()
        Box(
            Modifier
                .padding(padding.withoutBottom())
                .fillMaxSize(),
        ) {
            HorizontalPager(
                state = pagerState,
                // Keyed by board, so parking one or dragging it up the strip moves its page with it
                // rather than handing its rows to whichever board inherited the index.
                key = { index -> boards.getOrNull(index)?.slug ?: FRONT_PAGE_KEY },
                modifier = Modifier.fillMaxSize(),
            ) { index ->
                val board = boards.getOrNull(index) ?: return@HorizontalPager
                BoardFeed(
                    board = board,
                    selected = board.slug == state.categorySlug,
                    posts = postsFor(board.slug),
                    listState = feedStates.listState(board.slug, state.sort),
                    transitionPostId = transitionPostId,
                    onPostClick = { post ->
                        transitionPostId = post.summary.postId
                        onPostClick(post)
                    },
                    onSignInClick = onSignInClick,
                    onRecoverInBrowser = onRecoverInBrowser,
                    onBrowseElsewhere = { onBoardClick(null) },
                    navigationBarScrollConnection = navigationBarScrollConnection,
                    topBarScrollBehavior = topBarScrollBehavior,
                    bottomInset = bottomInset,
                )
            }

            if (showPageBar) {
                FeedPageBar(
                    // The same sticky direction state the FAB follows, rather than a second nested
                    // scroll connection of the toolbar's own: two of them reading the same gesture
                    // would disagree at the threshold and the bar would collapse out of step with
                    // the navigation bar it sits above.
                    expanded = { !navigationBarHiddenState.value || showPageSheet },
                    page = { visiblePageState.intValue },
                    totalPages = state.totalPages,
                    onPrevious = { goToPage((visiblePageState.intValue - 1).coerceAtLeast(1)) },
                    onNext = { goToPage((visiblePageState.intValue + 1).coerceAtMost(state.totalPages)) },
                    onPageClick = { showPageSheet = true },
                    onCreatePost = onCreatePost,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(bottom = bottomInset),
                )
            }
        }
    }

    if (showPageSheet) {
        val visiblePage = visiblePageState.intValue
        PageJumpSheet(
            page = visiblePage,
            totalPages = state.totalPages,
            // The site's own page size rather than a count of what is loaded: on a feed the reader
            // scrolls through, "已载入 N 个帖子" is a number that only ever goes up and says nothing
            // about where any page is.
            note = stringResource(Res.string.feed_page_size_note, OfflineFirstPostRepository.NETWORK_PAGE_SIZE),
            // No 上次浏览 here, unlike the thread: the feed keeps no place across visits, and this
            // session's furthest page is not one — nothing records it, and inventing one from the
            // scroll would offer the page the reader is already on.
            newest =
            JumpDestination(
                label = stringResource(Res.string.page_jump_newest),
                icon = PlazaIcons.VerticalAlignTop,
                onGo = {
                    showPageSheet = false
                    goToPage(1)
                },
            ).takeIf { visiblePage > 1 },
            onDismiss = { showPageSheet = false },
            onGo = { target ->
                showPageSheet = false
                goToPage(target.coerceIn(1, state.totalPages.coerceAtLeast(1)))
            },
        )
    }
}

/**
 * One board, as one page of the pager: its rows, or whatever it has instead of them.
 *
 * Every state a feed can be in lives here rather than around the pager, because they are all about
 * one board — a board that is still loading, one that answered with a Cloudflare wall, one that is
 * empty — and the neighbour on screen beside it may be in a different one.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BoardFeed(
    selected: Boolean,
    board: Board,
    posts: LazyPagingItems<FeedPost>,
    listState: LazyListState,
    transitionPostId: Long?,
    onPostClick: (FeedPost) -> Unit,
    onSignInClick: () -> Unit,
    onRecoverInBrowser: (String) -> Unit,
    onBrowseElsewhere: () -> Unit,
    navigationBarScrollConnection: NavigationBarScrollConnection,
    topBarScrollBehavior: TopAppBarScrollBehavior,
    /** The bottom bar's height, which the list scrolls under rather than stopping at. */
    bottomInset: Dp,
) {
    val refreshState = posts.loadState.refresh
    val appendState = posts.loadState.append
    val showSkeleton = posts.itemCount == 0 && refreshState is LoadState.Loading
    // 综合 is the front page rather than a board, so it is the one place "read something else"
    // cannot point at.
    val elsewhere = onBrowseElsewhere.takeIf { board.slug != null }

    // Crossfade rather than a hard swap: a skeleton that snaps to content flashes, and the
    // structure underneath is identical anyway, so there is nothing to animate but opacity.
    Crossfade(targetState = showSkeleton, label = "feed-skeleton") { skeleton ->
        when {
            skeleton -> FeedSkeleton()

            // An error only takes over the screen when there is nothing cached to show. With
            // rows on screen the failure is not worth losing the content over.
            posts.itemCount == 0 && refreshState is LoadState.Error -> {
                val error = refreshState.error.toSiteError()
                SiteErrorState(
                    reloadsOnSessionChange = true,
                    autoVerify = selected,
                    error = error,
                    onRetry = posts::refresh,
                    // Both recoveries open a browser, but not the same page: a challenge is
                    // cleared on the list URL, a locked board on the sign-in page.
                    //
                    // 去验证 is named rather than left to fall back on [onOpenBrowser]. They
                    // happen to be the same closure here, and the fallback is what let other
                    // screens hand a challenge to a plain reading web view without anything
                    // saying so.
                    onOpenBrowser = { onRecoverInBrowser(error.webViewUrl(NodeSeekSite.BASE_URL)) },
                    onVerify = onRecoverInBrowser,
                    onSignIn = onSignInClick,
                    boardTitle = board.title.takeIf { board.slug != null },
                    onBrowseElsewhere = elsewhere,
                )
            }

            posts.itemCount == 0 && refreshState is LoadState.NotLoading ->
                EmptyFeedState(onBrowseElsewhere = elsewhere)

            else -> {
                // The rows carry their author's face, and one HTML page hands over fifty
                // addresses at once — but not fifty pictures. Without this the reader
                // scrolls onto a row and then waits for it; see [PrefetchAvatars].
                //
                // `peek` rather than `get`: asking for a row this far ahead must not be
                // read as the reader arriving there and pull the next page in early.
                PrefetchAvatars(
                    listState = listState,
                    itemCount = posts.itemCount,
                    size = CardAvatarSize,
                    urlAt = { index -> posts.peek(index)?.summary?.avatarUrl },
                )
                val feedFrame = LocalThemePack.current.feedFrame
                PullToRefreshBox(
                    isRefreshing = refreshState is LoadState.Loading,
                    onRefresh = posts::refresh,
                ) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxHeight()
                            // The direction detector goes outside the app bar's connection so
                            // it reads the raw gesture. Nested first, the app bar would eat
                            // the first 64dp of every downward scroll into its own collapse
                            // and the navigation bar would only start hiding afterwards.
                            .nestedScroll(navigationBarScrollConnection)
                            .nestedScroll(topBarScrollBehavior.nestedScrollConnection)
                            .readableWidth(),
                        // Room under the last card for the FAB, so the foot of the feed can be read
                        // without the button sitting on it.
                        contentPadding = PaddingValues(
                            start = LayerPageGutter,
                            end = LayerPageGutter,
                            top = Spacing.xs,
                            bottom = FeedBottomClearance + bottomInset,
                        ),
                        verticalArrangement = Arrangement.spacedBy(LayerCardGap),
                    ) {
                        items(
                            count = posts.itemCount,
                            key = posts.itemKey { it.summary.postId },
                            contentType = posts.itemContentType { if (it.summary.isPinned) "pinned" else "post" },
                        ) { index ->
                            // Null is a counted row outside the loaded window, not a missing
                            // one. Skipping it would collapse the space it is holding and
                            // undo the stable indices placeholders were turned on for.
                            when (val post = posts[index]) {
                                null -> FeedRowPlaceholder(frame = feedFrame)

                                else ->
                                    PostRow(
                                        post = post,
                                        onClick = { onPostClick(post) },
                                        sharedWithThread = post.summary.postId == transitionPostId,
                                        frame = feedFrame,
                                    )
                            }
                        }
                        if (appendState is LoadState.Loading) {
                            item(key = "append-spinner", contentType = "append-spinner") { AppendSpinner() }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BoardStripHost(
    pagerState: PagerState,
    boards: List<Board>,
    parkedBoards: List<Board>,
    selectedSlug: String?,
    onBoardClick: (String?) -> Unit,
    onArrangementChange: (order: List<String>, parked: Set<String>) -> Unit,
) {
    // The pill follows the finger: the page the pager is heading for, which moves on
    // once a drag has gone a short way towards it (the pager's positional threshold,
    // not halfway) and is the destination at once for a tap. The selection itself
    // only lands when the swipe settles — see above — and the strip waiting for it
    // lit the new pill a beat after the page had arrived. 综合 is a page whose slug
    // is null, so only a page that does not exist falls back to the selection.
    val targetPage = pagerState.targetPage
    val highlightedSlug = if (targetPage in boards.indices) boards[targetPage].slug else selectedSlug
    BoardStrip(
        boards = boards,
        parkedBoards = parkedBoards,
        selectedSlug = selectedSlug,
        highlightedSlug = highlightedSlug,
        onBoardClick = onBoardClick,
        onArrangementChange = onArrangementChange,
    )
}

/**
 * 首页翻页栏: the page keys stacked over 发帖, in the corner the thumb is already in.
 *
 * The rail itself is [PageJumpRail], shared with the comment thread and 管理记录 so the wording and
 * the shortcuts cannot drift between the three screens that have it. 发帖 leaves the `Scaffold`'s
 * FAB slot while this is on and joins the stack instead — two floating things side by side in one
 * corner is what that slot exists to prevent, and the thread has shipped the stacked pair for as
 * long as it has had a rail.
 */
@Composable
private fun FeedPageBar(
    expanded: () -> Boolean,
    page: () -> Int,
    totalPages: Int,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onPageClick: () -> Unit,
    onCreatePost: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isExpanded = expanded()
    val currentPage = page()
    Column(
        modifier = modifier.padding(Spacing.lg),
        horizontalAlignment = Alignment.End,
        // The thread's measurement, for the thread's reason: the rail's bottom key carries 4dp of
        // touch-target slack under its paint, so 4dp here draws as the design's 8dp.
        verticalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        PageJumpRail(
            expanded = isExpanded,
            page = currentPage,
            totalPages = totalPages,
            onPrevious = onPrevious,
            onNext = onNext,
            onPageClick = onPageClick,
        )
        PlazaExtendedFab(
            text = stringResource(Res.string.action_create_post),
            icon = Icons.Default.Edit,
            onClick = onCreatePost,
            expanded = isExpanded,
        )
    }
}

/** Clears the FAB and its 16dp margin, with a little of the page showing under it. */
private val FeedBottomClearance = PlazaFabHeight + Spacing.lg + Spacing.md

/** How much of the feed a "back to the top" actually animates past; anything beyond it is a jump. */
private const val SCROLL_TO_TOP_ANIMATED_ITEMS = 12

/** The first of the site's pages, and the one 上一页 can never step below. */
private const val FIRST_PAGE = 1

/**
 * How long 下一页 waits at the foot for the page it asked the feed to append.
 *
 * Generous on purpose: it is a request over a network the reader may be on a train with, and the
 * cost of giving up early is a window reload that throws away everything above. Giving up at all is
 * only for the load that failed outright — the append shows its own spinner and its own retry
 * meanwhile, so nothing about the wait is invisible.
 */
private const val APPEND_WAIT_MILLIS = 15_000L

/**
 * The home header: 站点 and the account on the first line, 搜索 and 排序 on the second.
 *
 * Both lines fold away together as the feed advances and come back on any scroll toward the top —
 * `enterAlways`, the same as the navigation bar — while the board strip under them stays pinned,
 * since it is navigation and the one thing a reader reaches for mid-feed.
 *
 * A [CollapsingHeader] rather than a `TopAppBar`: Material's bars take one title and a row of icon
 * actions, and the second line here is a search field, which no bar slot holds. The scroll behaviour
 * is still Material's, and [CollapsingHeader] keeps the half of the contract `TopAppBar` would have
 * kept — publishing the collapse limit from its measure pass. Publishing it from anywhere the header
 * does not recompose leaves the limit at `-Float.MAX_VALUE`, and `enterAlways` then swallows every
 * vertical drag before the feed sees it.
 *
 * 搜索 is a field-shaped button rather than a field: tapping it opens the search screen, where the
 * real `SearchBar` lives with its tabs and history. Typing here would have to duplicate all of that.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HomeHeader(
    sort: FeedSort,
    onSortChange: (FeedSort) -> Unit,
    onSearch: () -> Unit,
    account: HomeAccount?,
    onAccountClick: () -> Unit,
    scrollBehavior: TopAppBarScrollBehavior,
) {
    CollapsingHeader(
        scrollBehavior = scrollBehavior,
        modifier = Modifier.windowInsetsPadding(TopAppBarDefaults.windowInsets),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                // The site button's own 8dp inset puts the wordmark on the 16dp margin; the account's
                // 48dp target is drawn 6dp off the edge, which lands its 28dp face on the same 16dp.
                .padding(start = Spacing.sm, end = AccountEndInset),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SiteSwitcher(account = account, modifier = Modifier.weight(1f))
            AccountButton(account = account, onClick = onAccountClick)
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.md),
            horizontalArrangement = Arrangement.spacedBy(HeaderControlGap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SearchPill(onClick = onSearch, modifier = Modifier.weight(1f))
            SortButton(sort = sort, onSortChange = onSortChange)
        }
    }
}

/** The signed-in face, or an outlined person when there is none to show; either way the way into 我的. */
@Composable
private fun AccountButton(
    account: HomeAccount?,
    onClick: () -> Unit,
) {
    val label = stringResource(Res.string.tab_profile)
    Box(
        modifier = Modifier
            .size(Sizes.minTouchTarget)
            .clip(AccountAvatarShape)
            .clickable(onClickLabel = label, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        if (account != null) {
            UserAvatar(url = account.avatarUrl, name = account.name, size = AccountAvatarSize, shape = AccountAvatarShape)
        } else {
            Box(
                modifier = Modifier
                    .size(AccountAvatarSize)
                    .cardShadow(AccountAvatarShape, LocalPlazaLayers.current.shadows)
                    .clip(AccountAvatarShape)
                    .background(LocalPlazaLayers.current.raised)
                    // The search pill's outline, for the same reason: on 墨水屏 it is the only edge.
                    .cardBorder(LocalPlazaLayers.current, AccountAvatarShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Outlined.Person, contentDescription = null, modifier = Modifier.size(HeaderIconSize))
            }
        }
    }
}

/** 28dp: the account's face at the end of the bar, drawn inside its 48dp target. */
private val AccountAvatarSize = 28.dp

private val AccountAvatarShape = RoundedCornerShape(8.dp)

/** Where the account's 48dp target stops short of the edge — see the header row that uses it. */
private val AccountEndInset = 6.dp

/** Between the search pill and 排序. */
private val HeaderControlGap = 6.dp

/** The search pill and 排序 beside it, a step under a 48dp control; Compose still hit-tests them at 48. */
private val HeaderControlHeight = 40.dp

/** The glyphs in the header's controls, a step under Material's 24dp. */
private val HeaderIconSize = 18.dp

/** The search field's shape, as a button into the search screen. */
@Composable
private fun SearchPill(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val layers = LocalPlazaLayers.current
    val shape = MaterialTheme.shapes.medium
    Surface(
        onClick = onClick,
        shape = shape,
        color = layers.raised,
        border = layers.cardBorderStroke,
        modifier = modifier
            .height(HeaderControlHeight)
            .cardShadow(shape, layers.shadows),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = Spacing.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            Icon(
                Icons.Default.Search,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(HeaderIconSize),
            )
            Text(
                text = stringResource(Res.string.home_search_hint),
                // The hint is chrome, sized with the pill rather than with the reading size.
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Normal),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 排序, as a square-cornered button beside the search pill with its menu anchored under it. */
@Composable
private fun SortButton(
    sort: FeedSort,
    onSortChange: (FeedSort) -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val layers = LocalPlazaLayers.current
    val shape = MaterialTheme.shapes.medium
    Box {
        FilledIconButton(
            onClick = { menuOpen = true },
            shape = shape,
            modifier = Modifier
                .size(HeaderControlHeight)
                .cardShadow(shape, layers.shadows)
                // As the search pill beside it: on 墨水屏 the raised tone is the page's paper.
                .cardBorder(layers, shape),
            colors =
            IconButtonDefaults.filledIconButtonColors(
                containerColor = layers.raised,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ),
        ) {
            Icon(
                imageVector = PlazaIcons.SwapVert,
                contentDescription = stringResource(Res.string.action_sort),
                modifier = Modifier.size(HeaderIconSize),
            )
        }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            FeedSortOrder.forEach { order ->
                SortMenuItem(order, sort) {
                    onSortChange(it)
                    menuOpen = false
                }
            }
        }
    }
}

/**
 * 站点: which forum the feed below came from, and the way to the other one.
 *
 * A text button rather than a title, because it is one. The site's own wordmark rather than a
 * translated label — NodeSeek and DeepFlood are what the sites call themselves in every language the
 * app ships.
 *
 * The menu is anchored to the button and centred with it. Both entries are always listed, the
 * current one ticked, which is the same shape 排序 uses two slots to the left; a reader who opens it
 * to check where they are should not have to change anything to find out.
 *
 * Switching restarts the app on Android — see [rememberSiteSwitch] for why nothing cheaper is
 * correct — and on a platform where it cannot, the menu says so instead of letting the reader
 * discover that nothing happened.
 */
@Composable
private fun SiteSwitcher(
    account: HomeAccount?,
    modifier: Modifier = Modifier,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val active = ActiveSite.current
    val switchSite = rememberSiteSwitch()

    Box(modifier) {
        TextButton(onClick = { menuOpen = true }, contentPadding = PaddingValues(horizontal = Spacing.sm)) {
            Text(
                text = active.displayName,
                style = MaterialTheme.typography.titleLarge.copy(
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                ),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
            )
            Icon(
                imageVector = Icons.Default.KeyboardArrowDown,
                // The button already reads out the site's name; the arrow only says it opens.
                contentDescription = stringResource(Res.string.action_switch_site),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 2.dp).size(HeaderIconSize),
            )
        }
        DropdownMenu(
            expanded = menuOpen,
            onDismissRequest = { menuOpen = false },
            shape = MaterialTheme.shapes.largeIncreased,
            containerColor = LocalPlazaLayers.current.card,
            modifier = Modifier.widthIn(min = 280.dp),
        ) {
            Site.entries.forEachIndexed { index, site ->
                val isCurrent = site == active
                SelectableMenuItem(
                    selected = isCurrent,
                    index = index,
                    count = Site.entries.size,
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    site.displayName,
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                )
                                Text(
                                    site.domain,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            // Who is signed in, for the site that can say: the other one's cookies are
                            // not read until it is switched to, so its line stays silent rather than
                            // guessing.
                            if (isCurrent && account != null) {
                                Text(
                                    text = stringResource(Res.string.site_switch_signed_in_as, account.name),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            // 下次启动生效 under the name it applies to rather than as a note
                            // elsewhere on the screen: the sentence is only true of this entry, and
                            // only on a platform that cannot restart itself.
                            if (!isCurrent && !siteSwitchRestartsApp) {
                                Text(
                                    text = stringResource(Res.string.site_switch_next_launch),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    },
                    onClick = {
                        menuOpen = false
                        switchSite(site)
                    },
                    leadingIcon = { SiteMonogram(site, index) },
                    modifier = Modifier.heightIn(min = 64.dp),
                )
            }
            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = Spacing.xs),
            )
            Text(
                text = stringResource(Res.string.site_switch_separate_sessions),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .widthIn(max = 280.dp)
                    .padding(start = 18.dp, end = 18.dp, top = Spacing.xs, bottom = Spacing.sm),
            )
        }
    }
}

/** A site's initial on a tonal tile — the two sites told apart by colour family, first by primary. */
@Composable
private fun SiteMonogram(
    site: Site,
    index: Int,
) {
    val scheme = MaterialTheme.colorScheme
    val (container, content) =
        if (index % 2 == 0) {
            scheme.primaryContainer to scheme.onPrimaryContainer
        } else {
            scheme.tertiaryContainer to scheme.onTertiaryContainer
        }
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(MaterialTheme.shapes.medium)
            .background(container),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = site.displayName.take(1),
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            color = content,
        )
    }
}

/** The site's host as a reader would type it: no scheme, no `www.`. */
private val Site.domain: String
    get() = origin.substringAfter("://").removePrefix("www.")

/**
 * One topic, as a card on the page (Lean 2a).
 *
 * Three lines, each with one job: who and where (a small avatar, the author and the board on one
 * line), what (the title, the only thing with real weight), and whether it is worth opening again
 * (the replies and how many are new, who answered last and when, the views). A read thread keeps
 * its card and dims its title, which is the whole of the mark — dimming reads faster than a badge.
 *
 * The only time the site's list carries is the last reply's, so it sits at the foot beside the name
 * of whoever left it rather than beside the author — on a thread nobody has answered, the site names
 * the author there and the time is when it was posted.
 *
 * A pinned thread is not a card: it is a one-line strip above the feed ([PinnedRow]), because a
 * notice everyone has read belongs to the page rather than to the stream of new posts.
 */
@Composable
internal fun PostRow(
    post: FeedPost,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    /**
     * Off on 推荐阅读, where every row carries the badge and so it distinguishes nothing — the screen's
     * own title already says what the whole list is.
     */
    showAwardBadge: Boolean = true,
    /**
     * Whether this row's title, avatar, author and board tag are the same objects as the thread's,
     * and should travel there rather than cut — see [LocalThreadTransition].
     *
     * On for 首页 alone, which is the only list that hands the thread everything it would need to
     * draw them. A row that flew its contents into a thread arriving by the ordinary slide would
     * look worse than one that did not fly at all, and two lists claiming one post at the same
     * moment is a state the shared-element machinery has no answer for.
     */
    sharedWithThread: Boolean = false,
    frame: PostFrame = CardPostFrame,
) {
    val summary = post.summary
    if (summary.isPinned) {
        PinnedRow(summary.title, onClick, modifier)
        return
    }
    val labelSmall = MaterialTheme.typography.labelSmall
    val authorStyle = remember(labelSmall) { labelSmall.copy(fontWeight = FontWeight.SemiBold) }
    frame.Content(
        modifier = modifier,
        onClick = onClick,
        avatar = {
            UserAvatar(
                url = summary.avatarUrl,
                name = summary.authorName,
                size = CardAvatarSize,
                modifier = Modifier.thenIf(sharedWithThread) { Modifier.sharedThreadAvatar(summary.postId) },
            )
        },
        byline = {
            // Its own row taking all the room the badges leave, so a long name gives way before the
            // board tag does and the badges stay against the end.
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = summary.authorName,
                    style = authorStyle,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .thenIf(sharedWithThread) { Modifier.sharedThreadAuthor(summary.postId) },
                )
                UserNoteTag(summary.authorUid, Modifier.weight(1f, fill = false))
                BoardTag(
                    title = summary.categoryTitle,
                    slug = summary.categorySlug,
                    modifier = Modifier.thenIf(sharedWithThread) { Modifier.sharedThreadBoard(summary.postId) },
                )
            }
            PostBadges(summary, showAward = showAwardBadge)
        },
        title = {
            Text(
                text = summary.title,
                style = postCardTitleStyle(),
                color = if (post.isRead) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.thenIf(sharedWithThread) { Modifier.sharedThreadTitle(summary.postId) },
            )
        },
        stats = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                PostReplyStat(post)
                // All the room between the counts, so the name is cut only when it has to be.
                LastReply(summary, Modifier.weight(1f))
                summary.viewCount?.let {
                    MetaStat(
                        icon = PlazaIcons.Visibility,
                        value = compactCount(it),
                        contentDescription = stringResource(Res.string.post_view_count, it),
                    )
                }
            }
        },
    )
}

/** Who answered last and when, as the site's list says it — the time alone on a row cached before v15. */
@Composable
private fun LastReply(
    summary: PostSummary,
    modifier: Modifier = Modifier,
) {
    // Drawn without its "ago", which beside a clock glyph says nothing; spoken with it, since
    // TalkBack has no glyph to read "5min" against.
    val time = summary.lastActiveText
    if (time == null) {
        Box(modifier)
        return
    }
    val shown = remember(time) { TimeFormat.withoutAgo(time) }
    val name = summary.lastCommenterName
    val spoken = if (name != null) stringResource(Res.string.post_last_reply_by, name, time) else time
    // Each half wears its own glyph, the way the counts beside them do; the name gives way first
    // so the time is never the part that gets cut.
    Row(
        modifier = modifier.clearAndSetSemantics { contentDescription = spoken },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (name != null) {
            MetaStat(
                icon = Icons.Outlined.Person,
                value = name,
                contentDescription = null,
                modifier = Modifier.weight(1f, fill = false),
            )
        }
        MetaStat(icon = PlazaIcons.Schedule, value = shown, contentDescription = null)
    }
}

/**
 * A pinned notice: one line on a tonal strip, above the cards rather than among them.
 *
 * Material's clickable `Surface` stands every surface in a 48dp touch slot, and a 36dp strip was
 * drawn centred in one: 6dp of nothing above and below each strip, so two pinned notices sat 18dp
 * apart where the cards under them sit 6. The slot is switched off here — the strip is the full
 * width of the page, which is target enough — so the gap between strips is the list's own.
 */
@Composable
private fun PinnedRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) = CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.fillMaxWidth().heightIn(min = 36.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = Spacing.md, vertical = Spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            Icon(
                imageVector = PlazaIcons.PushPin,
                contentDescription = stringResource(Res.string.post_badge_pinned),
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

/** 20dp: the avatar at the head of a feed card, on the one line it shares with the name and the board. */
private val CardAvatarSize = 20.dp

/**
 * Applies [modifier] only when [condition] holds.
 *
 * A helper because the four shared-element modifiers below are all conditional on the same flag, and
 * spelling out `if (flag) Modifier.x() else Modifier` four times buried the row's layout under the
 * animation's bookkeeping. Composable-aware, which is why it is a lambda and not a value.
 */
@Composable
private inline fun Modifier.thenIf(
    condition: Boolean,
    modifier: @Composable () -> Modifier,
): Modifier = if (condition) then(modifier()) else this

/**
 * First-load placeholder, laid out row for row like the real list.
 *
 * A spinner tells the user to wait; a skeleton with the right shape tells them what is coming and
 * measurably feels faster for a list whose structure never varies.
 */
private val SKELETON_TITLE_WIDTHS = floatArrayOf(0.88f, 0.68f, 0.94f, 0.75f, 0.84f)
private val SKELETON_META_WIDTHS = floatArrayOf(0.52f, 0.44f, 0.57f, 0.40f, 0.49f)

@Composable
private fun FeedSkeleton(modifier: Modifier = Modifier) {
    Column(
        modifier
            .fillMaxSize()
            .padding(horizontal = LayerPageGutter, vertical = Spacing.xs),
        verticalArrangement = Arrangement.spacedBy(LayerCardGap),
    ) {
        SKELETON_TITLE_WIDTHS.forEachIndexed { index, width ->
            FeedRowPlaceholder(titleFraction = width, metaFraction = SKELETON_META_WIDTHS[index])
        }
    }
}

/**
 * One card's worth of skeleton, used both by the first-load [FeedSkeleton] and for a paging
 * placeholder — a row the database has counted but has not handed to the window yet.
 *
 * The two have to be the same shape as [PostRow]'s card. A placeholder that measured differently
 * from the card replacing it would move everything below it the moment the real row arrived, which
 * is the same jump the placeholders exist to prevent.
 */
@Composable
internal fun FeedRowPlaceholder(
    titleFraction: Float = 0.82f,
    metaFraction: Float = 0.48f,
    frame: PostFrame = LocalThemePack.current.feedFrame,
) {
    frame.Content(
        avatar = {
            Box(
                Modifier
                    .size(CardAvatarSize)
                    .clip(AvatarShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            )
        },
        byline = { SkeletonBar(fraction = metaFraction, height = 11.dp) },
        title = {
            // Each bar centred in a line of the title's own height, so the card stands exactly as tall as
            // the two-line card that replaces it.
            val titleLine = with(LocalDensity.current) { postCardTitleStyle().lineHeight.toDp() }
            Box(Modifier.height(titleLine), contentAlignment = Alignment.CenterStart) {
                SkeletonBar(fraction = 1f, height = 15.dp)
            }
            Box(Modifier.height(titleLine), contentAlignment = Alignment.CenterStart) {
                SkeletonBar(fraction = titleFraction, height = 15.dp)
            }
        },
        stats = {
            SkeletonBar(fraction = 0.5f, height = 12.dp, modifier = Modifier.padding(vertical = 2.dp))
        },
    )
}

// -------------------------------------------------------------------------------------------------
// Previews use the real scraped rows from the design doc rather than lorem ipsum: the layout has to
// survive a 40-character Chinese title next to a two-character one, and made-up copy never proves it.
// -------------------------------------------------------------------------------------------------

internal val previewState =
    PostListUiState(
        boards =
        listOf(
            Board(null, "综合", null),
            Board("daily", "日常", null),
            Board("tech", "技术", null),
            Board("info", "情报", null),
            Board("review", "测评", null),
            Board("trade", "交易", null),
            Board("dev", "Dev", null),
            Board("inside", "内版", null, adminOnly = true),
        ),
    )

private fun summary(
    id: Long,
    title: String,
    author: String,
    board: String,
    slug: String,
    replies: Int?,
    views: Int?,
    time: String,
    pinned: Boolean = false,
    locked: Boolean = false,
) = PostSummary(
    postId = id,
    title = title,
    authorName = author,
    authorUid = id,
    avatarUrl = null,
    categoryTitle = board,
    categorySlug = slug,
    viewCount = views,
    commentCount = replies,
    lastActiveText = time,
    lastActiveTitle = null,
    isPinned = pinned,
    isLocked = locked,
)

internal fun previewFeed(): Flow<PagingData<FeedPost>> =
    flowOf(
        PagingData.from(
            listOf(
                FeedPost(
                    summary(
                        0, "【公告】NodeSeek 社区规则与常见问题", "admin", "综合", "front",
                        null, null, "", pinned = true,
                    ),
                    isRead = false,
                    newCommentCount = 0,
                ),
                FeedPost(
                    summary(
                        1,
                        "iLatency公测，一个新的社区内Ping站，邀你共建",
                        "酒神",
                        "Dev",
                        "dev",
                        340,
                        30594,
                        "28分钟前",
                    ),
                    isRead = false,
                    newCommentCount = 0,
                ),
                FeedPost(
                    summary(
                        2,
                        "移动说回馈老用户，十一年宽带合约，一次性交3年宽带费，后续8年不缴费，还送一部手机",
                        "宝宝困困",
                        "日常",
                        "daily",
                        53,
                        1551,
                        "11秒前",
                    ),
                    isRead = false,
                    newCommentCount = 0,
                ),
                // Read, with replies since — the state the read-mark table exists to render.
                FeedPost(
                    summary(3, "为什么codex 还没重置呢?", "bigxiang", "日常", "daily", 6, 89, "30秒前"),
                    isRead = true,
                    newCommentCount = 4,
                ),
                FeedPost(
                    summary(
                        4,
                        "【出】剩余价值包push出JP.TKY.TRI.Basic",
                        "demain",
                        "交易",
                        "trade",
                        6,
                        124,
                        "20秒前",
                    ),
                    isRead = false,
                    newCommentCount = 0,
                ),
                FeedPost(
                    summary(5, "收北京腾讯云无忧235", "jswcph", "交易", "trade", 0, 2, "3秒前"),
                    isRead = false,
                    newCommentCount = 0,
                ),
                FeedPost(
                    summary(6, "暗黑模式下热榜显示不清(样式)", "wh1te", "Dev", "dev", 1, 21, "28秒前"),
                    isRead = true,
                    newCommentCount = 0,
                ),
                FeedPost(
                    summary(
                        7, "可恶，咋我就是原价订阅啊", "深蓝色的天", "日常", "daily",
                        11, 379, "11秒前", locked = true,
                    ),
                    isRead = false,
                    newCommentCount = 0,
                ),
                FeedPost(
                    summary(8, "曝光某商家跑路", "anon", "曝光", "expose", 22, 900, "1分钟前"),
                    isRead = false,
                    newCommentCount = 0,
                ),
            ),
        ),
    )

@Preview(showBackground = true, widthDp = 360, heightDp = 800, name = "Post list")
@Composable
private fun PostListScreenPreview() {
    PlazaTheme {
        PostListScreen(
            state = previewState,
            postsFor = { previewFeed().collectAsLazyPagingItems() },
            onPostClick = {},
            onBoardClick = {},
            onSortChange = {},
            onSignInClick = {},
            onRecoverInBrowser = {},
        )
    }
}

// The review's F-13: every preview in the repository was 360dp, so a regression that only exists
// on a tablet-width window had nowhere to be seen before a device test. This is the list at the
// width where it shares the window with a detail pane.
@Preview(showBackground = true, widthDp = 840, heightDp = 800, name = "Post list · 840dp")
@Composable
private fun PostListScreenWidePreview() {
    PlazaTheme {
        PostListScreen(
            state = previewState,
            postsFor = { previewFeed().collectAsLazyPagingItems() },
            onPostClick = {},
            onBoardClick = {},
            onSortChange = {},
            onSignInClick = {},
            onRecoverInBrowser = {},
        )
    }
}

@Preview(showBackground = true, widthDp = 360, heightDp = 800, name = "Post list · dark")
@Composable
private fun PostListScreenDarkPreview() {
    PlazaTheme(darkTheme = true) {
        PostListScreen(
            state = previewState,
            postsFor = { previewFeed().collectAsLazyPagingItems() },
            onPostClick = {},
            onBoardClick = {},
            onSortChange = {},
            onSignInClick = {},
            onRecoverInBrowser = {},
        )
    }
}

@Preview(showBackground = true, widthDp = 360, heightDp = 800, name = "Post list · skeleton")
@Composable
private fun PostListSkeletonPreview() {
    PlazaTheme { FeedSkeleton() }
}
