package io.github.nodyssey.ui.postdetail

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import io.github.nodyssey.ui.common.JumpDestination
import io.github.nodyssey.ui.common.NumberEntry
import io.github.nodyssey.ui.common.PageJumpSheet
import io.github.nodyssey.ui.resources.Res
import io.github.nodyssey.ui.resources.page_jump_at_page
import io.github.nodyssey.ui.resources.page_jump_at_page_floor
import io.github.nodyssey.ui.resources.page_jump_latest
import io.github.nodyssey.ui.resources.page_jump_resume_title
import io.github.nodyssey.ui.resources.post_page_progress
import io.github.plaza.designsys.component.PlazaIcons
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.stringResource

/**
 * Scroll position, page stepping, jump-to-floor, and reading-position tracking for a thread.
 */
@Stable
internal class ThreadScrollState(
    val listState: LazyListState,
    private val scope: CoroutineScope,
    private val latestState: State<PostDetailUiState>,
    private val latestOnLoadPage: State<(Int) -> Unit>,
    private val latestOnExtendToPage: State<(Int) -> Unit>,
    private val latestOnJumpToFloor: State<(String) -> Unit>,
    private val latestShowPageSheet: State<Boolean>,
    initialTitleThreshold: Int,
    private val pageToolbarExpanded: MutableState<Boolean>,
) {
    private val collapsedTitleThreshold = mutableIntStateOf(initialTitleThreshold)
    private val pendingBottom = mutableStateOf(false)

    @Composable
    fun ScrollToLatestWhenReady() {
        val state = latestState.value
        LaunchedEffect(pendingBottom.value, state.lastLoadedPage, state.comments.size) {
            if (!pendingBottom.value || state.lastLoadedPage < state.totalPages || state.comments.isEmpty()) return@LaunchedEffect
            listState.scrollToItem(state.lastItemIndex)
            pendingBottom.value = false
        }
    }

    val showCollapsedTitleState: State<Boolean> =
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 ||
                listState.firstVisibleItemScrollOffset > collapsedTitleThreshold.intValue
        }

    // The page the reader is looking at, not the furthest page fetched. Pages already in the list
    // are navigated by scrolling; only pages outside the loaded slice involve the network.
    val visiblePageState: State<Int> =
        derivedStateOf {
            val current = latestState.value
            val commentIndex = listState.firstVisibleItemIndex - current.headerItemCount
            if (commentIndex < 0) {
                current.firstLoadedPage
            } else {
                current.commentPages.getOrNull(commentIndex)
                    ?: current.commentPages.lastOrNull()
                    ?: current.firstLoadedPage
            }
        }

    /*
     * The nested-scroll state drives the toolbar; only the top pins it open. The foot of the thread
     * deliberately does not: reaching the end is where the reader is *reading*, and a bar that
     * unfolds itself there is furniture arriving over the last floor rather than a control asked for.
     */
    val toolbarExpandedState: State<Boolean> =
        derivedStateOf {
            pageToolbarExpanded.value ||
                !listState.canScrollBackward ||
                latestState.value.error != null ||
                latestShowPageSheet.value
        }

    val onTitleBottom: (Int) -> Unit = { collapsedTitleThreshold.intValue = it }
    val onExpandToolbar: () -> Unit = { pageToolbarExpanded.value = true }
    val onCollapseToolbar: () -> Unit = { pageToolbarExpanded.value = false }
    val onJumpToFloor: (String) -> Unit = { floor ->
        // A quote can point anywhere in the thread, including pages nobody
        // has opened. Scroll when it is here, fetch its page when it is not.
        val index = latestState.value.indexOfFloor(floor)
        if (index != null) {
            scope.launch { listState.animateScrollToItem(index) }
        } else {
            latestOnJumpToFloor.value(floor)
        }
    }

    /** Scroll within loaded pages, extend to an adjacent page, or jump to a distant one. */
    fun goToPage(target: Int) {
        scope.launch {
            val current = latestState.value
            val index = current.firstIndexOfPage(target)
            if (index != null && target in current.firstLoadedPage..current.lastLoadedPage) {
                listState.animateScrollToItem(index)
                return@launch
            }
            val adjoins = target == current.lastLoadedPage + 1 || target == current.firstLoadedPage - 1
            if (adjoins && target in 1..current.totalPages) {
                // Asked for first, then walked to: the fetch and the scroll to the end the new floors
                // will join are the same half-second, and ordering them the other way spends the
                // animation before the request has left.
                latestOnExtendToPage.value(target)
                listState.animateScrollToItem(if (target > current.lastLoadedPage) current.lastItemIndex else 0)
                val arrived =
                    withTimeoutOrNull(PAGE_WAIT_MILLIS) {
                        snapshotFlow {
                            latestState.value.firstIndexOfPage(target)
                                ?.takeIf { target in latestState.value.firstLoadedPage..latestState.value.lastLoadedPage }
                        }.filterNotNull().first()
                    }
                if (arrived != null) {
                    listState.animateScrollToItem(arrived)
                    return@launch
                }
            }
            latestOnLoadPage.value(target)
        }
    }

    /** Wait for the last page before scrolling to its final comment. */
    fun goToLatest() {
        val current = latestState.value
        val last = current.totalPages.coerceAtLeast(1)
        if (last in current.firstLoadedPage..current.lastLoadedPage) {
            scope.launch { listState.animateScrollToItem(current.lastItemIndex) }
        } else {
            pendingBottom.value = true
            latestOnLoadPage.value(last)
        }
    }
}

@Composable
internal fun rememberThreadScrollState(
    state: PostDetailUiState,
    showPageSheet: Boolean,
    onLoadMore: () -> Unit,
    onLoadPage: (Int) -> Unit,
    onExtendToPage: (Int) -> Unit,
    onJumpToFloor: (String) -> Unit,
    onScrollHandled: () -> Unit,
    onReadingPositionChange: (Int, String?) -> Unit,
): ThreadScrollState {
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val pageToolbarExpanded = rememberSaveable { mutableStateOf(true) }
    // The measured title replaces this threshold after the first layout.
    val initialTitleThreshold = with(density) { 72.dp.roundToPx() }

    val latestState = rememberUpdatedState(state)
    val latestOnLoadMore by rememberUpdatedState(onLoadMore)
    val latestOnReadingPositionChange by rememberUpdatedState(onReadingPositionChange)
    val latestOnLoadPage = rememberUpdatedState(onLoadPage)
    val latestOnExtendToPage = rememberUpdatedState(onExtendToPage)
    val latestOnJumpToFloor = rememberUpdatedState(onJumpToFloor)
    val latestShowPageSheet = rememberUpdatedState(showPageSheet)

    val scrollState =
        remember(listState, scope) {
            ThreadScrollState(
                listState = listState,
                scope = scope,
                latestState = latestState,
                latestOnLoadPage = latestOnLoadPage,
                latestOnExtendToPage = latestOnExtendToPage,
                latestOnJumpToFloor = latestOnJumpToFloor,
                latestShowPageSheet = latestShowPageSheet,
                initialTitleThreshold = initialTitleThreshold,
                pageToolbarExpanded = pageToolbarExpanded,
            )
        }

    LaunchedEffect(listState) {
        snapshotFlow {
            val layoutInfo = listState.layoutInfo
            val lastVisible = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            val nearEnd = lastVisible >= layoutInfo.totalItemsCount - 4
            nearEnd to latestState.value.comments.size
        }
            .distinctUntilChanged()
            .collect { (nearEnd, _) ->
                if (nearEnd) latestOnLoadMore()
            }
    }

    // Two gates, both against overwriting a real read's place with a visit that never happened. There
    // has to be a thread to be positioned in — an empty screen mid-fetch reports page 1 — and the
    // reader has to have got somewhere: every thread parks at its top on open, so opening one and
    // backing straight out would otherwise reset it to page 1.
    // Observed in snapshotFlow rather than read in composition so scrolling past each floor never
    // recomposes the screen.
    LaunchedEffect(listState) {
        snapshotFlow {
            val current = latestState.value
            val page = scrollState.visiblePageState.value
            val worthRecording = current.hasContent && (page > 1 || listState.canScrollBackward)
            if (!worthRecording) {
                null
            } else {
                val floor =
                    current.comments
                        .getOrNull(listState.firstVisibleItemIndex - current.headerItemCount)
                        ?.floor
                page to floor
            }
        }
            .distinctUntilChanged()
            .collect { position ->
                if (position != null) latestOnReadingPositionChange(position.first, position.second)
            }
    }

    scrollState.ScrollToLatestWhenReady()

    // Keyed on the pages themselves rather than on how many comments there are: a jump swaps one page
    // of ten floors for another page of ten floors, so a count would not change and the effect would
    // never re-run against the content it was waiting for.
    LaunchedEffect(state.pendingScroll, state.commentPages) {
        val target = state.pendingScroll ?: return@LaunchedEffect
        // The fetch has finished but the new comments may not have flowed out of Room yet; wait for
        // the emission that carries them rather than scrolling to a stale end-of-list.
        if (target.page !in state.firstLoadedPage..state.lastLoadedPage) return@LaunchedEffect
        // Holding the page and holding its floors are not the same thing, and page 1 is where they
        // come apart: an empty thread on its very first frame already reports 1..1, so a notification
        // about a floor on page 1 used to be answered against a list with nothing in it — scrolled to
        // the top, marked handled, and gone by the time the floors arrived. Waiting for a comment
        // from that page or later covers the deleted-page case too, where its own never turn up.
        if (state.commentPages.none { it >= target.page }) return@LaunchedEffect
        // The floor when the site named one and it is on the page; otherwise the page's own start.
        // A floor can be missing from the page it was computed for — it was deleted, or the thread
        // was renumbered under it — and landing on the right page beats not moving at all.
        val index = target.floor?.let { state.indexOfFloor(it) }
            ?: state.firstIndexOfPage(target.page)
            ?: (state.headerItemCount + state.comments.size - 1).coerceAtLeast(0)
        listState.scrollToItem(index)
        onScrollHandled()
    }

    return scrollState
}

@Composable
internal fun ThreadPageJumpSheet(
    state: PostDetailUiState,
    currentPage: Int,
    onDismiss: () -> Unit,
    onGoToPage: (Int) -> Unit,
    onGoToLatest: () -> Unit,
    onResumeReading: () -> Unit,
    onJumpToFloor: (String) -> Unit,
) {
    val loadedFloors = state.comments.size + if (state.body != null) 1 else 0
    // "上次阅读" is the place a previous visit left behind when there is one, and otherwise the
    // far end of this session's own reading. Both are "where I had got to"; only the first
    // survives closing the thread, and a thread opened for the first time has neither until it
    // has been scrolled.
    val resume = state.resumePosition
    PageJumpSheet(
        page = currentPage,
        totalPages = state.totalPages,
        note = stringResource(Res.string.post_page_progress, loadedFloors),
        onDismiss = onDismiss,
        onGo = { target ->
            onDismiss()
            onGoToPage(target.coerceIn(1, state.totalPages.coerceAtLeast(1)))
        },
        // Clamped so a place left in a thread that has since lost pages still resolves to a
        // chip that goes somewhere — the ViewModel lands it on the last page for the same reason.
        resume =
        (resume?.page ?: state.lastLoadedPage)
            .coerceIn(1, state.totalPages.coerceAtLeast(1))
            .takeIf { it != currentPage }
            ?.let { target ->
                JumpDestination(
                    label = stringResource(Res.string.page_jump_resume_title),
                    detail =
                    resume?.floor?.let { stringResource(Res.string.page_jump_at_page_floor, target, it) }
                        ?: stringResource(Res.string.page_jump_at_page, target),
                    icon = PlazaIcons.Bookmark,
                    onGo = {
                        onDismiss()
                        if (resume != null) onResumeReading() else onGoToPage(state.lastLoadedPage)
                    },
                )
            },
        // The thread's newest is the foot of its last page, which is not where 最后一页 lands.
        newest =
        JumpDestination(
            label = stringResource(Res.string.page_jump_latest),
            detail = stringResource(Res.string.page_jump_at_page, state.totalPages.coerceAtLeast(1)),
            icon = PlazaIcons.VerticalAlignBottom,
            onGo = {
                onDismiss()
                onGoToLatest()
            },
        ),
        numberEntry = NumberEntry.Floor,
        // The floor's page is arithmetic the site fixes — see NodeSeekSite.COMMENTS_PER_PAGE —
        // and [onJumpToFloor] already fetches that page and lands on the floor, which is the same
        // trip a notification about it makes.
        onGoToFloor = { floor ->
            onDismiss()
            onJumpToFloor("#$floor")
        },
    )
}

/**
 * How long a page step waits at the end of the list for the page it asked for.
 *
 * Long, for the reason the feed's own wait is long: giving up means a jump that replaces the window,
 * and the append spinner is saying what is happening the whole time.
 */
private const val PAGE_WAIT_MILLIS = 15_000L

/**
 * Items in [ThreadList] before the first comment: the comments header, and the opening post's card
 * when there is a body. One less than before the title moved into that card, in both cases — the
 * count for a bodyless thread is exactly as it was relative to the items the list draws.
 */
internal val PostDetailUiState.headerItemCount: Int
    get() = 1 + (if (body != null) 1 else 0)

/** The last row of the list — the newest floor when the last page is loaded. */
internal val PostDetailUiState.lastItemIndex: Int
    get() = (headerItemCount + comments.size - 1).coerceAtLeast(0)

/** Mirrors [ThreadList]'s item order so a quote reference can scroll to the floor it points at. */
internal fun PostDetailUiState.indexOfFloor(floor: String): Int? {
    val position = comments.indexOfFirst { it.floor == floor }
    if (position < 0) return null
    return headerItemCount + position
}

/**
 * The list index where [page] starts, or null when no loaded comment belongs to it yet. `>=` rather
 * than `==` so a page whose comments were all deleted resolves to the next page instead of nowhere.
 *
 * The slice's first page resolves to the first comment rather than to the top of the list: the title
 * and the opening post sit above every page, and a reader who asked for page 12 asked for its floors,
 * not for the post they have already read. Page 1 keeps the whole top, which is where it begins.
 */
internal fun PostDetailUiState.firstIndexOfPage(page: Int): Int? {
    if (page <= firstLoadedPage) return if (firstLoadedPage > 1) headerItemCount else 0
    val position = commentPages.indexOfFirst { it >= page }
    if (position < 0) return null
    return headerItemCount + position
}
