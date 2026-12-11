package io.github.nodyssey.ui.postlist

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.paging.PagingData
import androidx.paging.cachedIn
import io.github.nodyssey.data.Board
import io.github.nodyssey.data.CategoryRepository
import io.github.nodyssey.data.FeedPost
import io.github.nodyssey.data.FeedRemoteMediator
import io.github.nodyssey.data.PostRepository
import io.github.nodyssey.data.session.SessionRepository
import io.github.nodyssey.data.session.SessionState
import io.github.nodyssey.data.settings.SettingsRepository
import io.github.nodyssey.data.settings.homeBoardArrangement
import io.github.nodyssey.data.settings.visibleHomeBoards
import io.github.nodyssey.di.AppContainer
import io.github.nodyssey.model.FeedSort
import io.github.plaza.core.net.SiteError
import io.github.plaza.core.net.SiteException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * State holder for the topic list.
 *
 * It holds no posts. Rows arrive from Room as a [PagingData] stream, and loading and error state come
 * from Paging's own `LoadState`, so there is exactly one copy of the list and it is the database's.
 *
 * That deletes a class of bug this ViewModel used to defend against by hand: there is no in-flight
 * page to double-start, and no late response from the previous board to leak into the new one,
 * because switching boards replaces the stream instead of mutating a list.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PostListViewModel(
    private val repository: PostRepository,
    private val categoryRepository: CategoryRepository,
    private val settingsRepository: SettingsRepository,
    session: StateFlow<SessionState> = MutableStateFlow(SessionState()),
    /**
     * Who is signed in, for the avatar at the end of the home bar. Only observed: the profile is
     * fetched by 我的, and until it has been the bar shows the signed-out placeholder rather than
     * spending a request of its own on a 40dp picture.
     */
    account: Flow<HomeAccount?> = flowOf(null),
) : ViewModel() {
    private val _uiState = MutableStateFlow(PostListUiState())
    val uiState: StateFlow<PostListUiState> = _uiState.asStateFlow()

    /**
     * Bumped once the caches have been marked stale after a session change.
     *
     * It is a separate flow from [SessionRepository.state] precisely so the ordering is visible: the
     * pager must not be rebuilt until the invalidation has committed, or the mediator answers
     * `SKIP_INITIAL_REFRESH` and the user who just signed in keeps reading the signed-out list.
     */
    // Negative until the persisted cache provenance has been reconciled with the current cookie jar.
    // This prevents a signed-out cold start from briefly exposing rows fetched while signed in.
    private val feedGeneration = MutableStateFlow(-1)

    /**
     * False until the stored 排序 has been read back.
     *
     * Same reason [feedGeneration] starts negative: the two orders are two different feeds, so
     * opening a pager before the answer is in would paint — and fetch — 新评论 on every cold start,
     * only to throw it away a frame later when DataStore says 新帖子.
     */
    private val sortRestored = MutableStateFlow(false)

    /**
     * One stream per board, built on demand and kept for as long as the screen lives.
     *
     * 首页 draws its boards as pages the reader swipes between, so two of them are on screen at once
     * during the gesture and each needs rows of its own. A board's stream deliberately does not
     * mention [PostListUiState.categorySlug]: the neighbour keeps paging while it is half on screen,
     * and settling on it must not rebuild the stream that has just finished loading.
     *
     * `cachedIn` keeps the loaded pages alive across configuration changes, across navigating into a
     * post and back, and now across swiping to the next board and back — the rows are the database's
     * either way, so what is cached here is the window and the scroll position that goes with it.
     *
     * Read and written from the composition only, which is why a plain map is enough.
     */
    private val feeds = mutableMapOf<String?, Flow<PagingData<FeedPost>>>()

    fun feed(slug: String?): Flow<PagingData<FeedPost>> =
        feeds.getOrPut(slug) {
            combine(
                uiState.map { FeedKey(slug, it.sort, it.startPageOf(slug), 0) },
                feedGeneration,
                sortRestored,
            ) { key, generation, restored ->
                key.copy(sessionGeneration = if (restored) generation else -1)
            }
                .filter { it.sessionGeneration >= 0 }
                .distinctUntilChanged()
                .flatMapLatest { key -> repository.feed(key.categorySlug, key.sort, key.startPage) }
                .cachedIn(viewModelScope)
        }

    init {
        account
            .distinctUntilChanged()
            .onEach { value -> _uiState.update { it.copy(account = value) } }
            .launchIn(viewModelScope)
        /*
         * Boards are owned by the repository; the ViewModel mirrors them into UiState but never
         * becomes their source of truth. Two independent preferences then narrow that list, in this
         * order, because they mean different things:
         *
         *  1. The account's 首页版块 switches remove a board outright — it is not on the strip at all,
         *     in either half, and only 账号设置 can bring it back.
         *  2. The strip's own arrangement reorders what is left and parks some of it at the tail,
         *     where it stays visible and one tap from coming back.
         *
         * 综合 survives both: it is the front page rather than a board, so it is split off first and
         * prepended, always first and never parked.
         *
         * Losing the board the user is currently reading — to either mechanism — would leave a
         * selection with no pill, so it falls back to the front page.
         */
        combine(
            categoryRepository.boards,
            settingsRepository.settings
                .map { Triple(it.hiddenHomeBoards, it.homeBoardOrder, it.disabledHomeBoards) }
                .distinctUntilChanged(),
        ) { boards, (hiddenBoards, order, parkedSlugs) ->
            val (frontPage, real) = boards.partition { it.slug == null }
            homeBoardArrangement(visibleHomeBoards(real, hiddenBoards), order, parkedSlugs)
                .let { it.copy(enabled = frontPage + it.enabled) }
        }.onEach { arrangement ->
            _uiState.update { state ->
                val stillSelectable = arrangement.enabled.any { it.slug == state.categorySlug }
                state.copy(
                    boards = arrangement.enabled,
                    parkedBoards = arrangement.parked,
                    categorySlug = if (stillSelectable) state.categorySlug else null,
                )
            }
        }.launchIn(viewModelScope)

        settingsRepository.settings
            .map { it.feedSort }
            .distinctUntilChanged()
            .onEach { sort ->
                // A stored order lands the same way a tapped one does: it selects a different feed,
                // so whatever page 翻页栏 had travelled to does not carry over to it.
                _uiState.update { state ->
                    if (state.sort == sort) {
                        state
                    } else {
                        state.copy(sort = sort, startPages = emptyMap())
                    }
                }
                sortRestored.value = true
            }.launchIn(viewModelScope)

        settingsRepository.settings
            .map { it.homePageBar }
            .distinctUntilChanged()
            .onEach { enabled ->
                // Turning the bar off also gives up the page it had travelled to: with no control on
                // screen there is no way back from page 40, and a feed silently stuck there is worse
                // than the one the switch was turned off to get.
                _uiState.update { state ->
                    state.copy(
                        pageBarEnabled = enabled,
                        startPages = if (enabled) state.startPages else emptyMap(),
                    )
                }
            }.launchIn(viewModelScope)

        uiState
            .map { it.categorySlug to it.sort }
            .distinctUntilChanged()
            .flatMapLatest { (slug, sort) -> repository.feedTotalPages(slug, sort) }
            .onEach { total -> _uiState.update { it.copy(totalPages = total) } }
            .launchIn(viewModelScope)

        // Reconcile the first cookie snapshot before opening a Pager. Later generations either
        // invalidate authenticated data or clear it when the user becomes signed out.
        session
            .distinctUntilChangedBy { it.generation }
            .onEach { sessionState ->
                val isInitial = feedGeneration.value < 0
                val cleared =
                    repository.reconcileSession(
                        isSignedIn = sessionState.isSignedIn,
                        fingerprint = sessionState.fingerprint,
                    )
                if (!isInitial && sessionState.isSignedIn && !cleared) {
                    repository.invalidateCaches()
                }
                feedGeneration.update { generation ->
                    when {
                        generation < 0 -> 0
                        cleared || !isInitial -> generation + 1
                        else -> generation
                    }
                }
            }.launchIn(viewModelScope)

        viewModelScope.launch { categoryRepository.refreshIfNeeded() }
    }

    /**
     * Which board the strip and 翻页栏 are about. It no longer decides which rows are on screen —
     * every board has its own stream — so this moves the selection and nothing else.
     *
     * The page a board was left on stays with that board rather than being reset here: swiping away
     * and back is now an ordinary gesture, and it would be a strange one that threw away the page
     * the reader had travelled to.
     */
    fun selectCategory(slug: String?) {
        if (_uiState.value.categorySlug == slug) return
        _uiState.update { it.copy(categorySlug = slug) }
    }

    /**
     * Sort order is a stored preference, not session state.
     *
     * It used to be the latter, on the reading that switching order is a "look at this differently
     * for a minute" action. Readers say otherwise: the one who prefers 新帖子 was re-picking it on
     * every launch. So the write goes to DataStore and the collector above is what moves the state —
     * one source of truth, and the cold start reads the same field the menu wrote.
     */
    fun selectSort(sort: FeedSort) {
        if (_uiState.value.sort == sort) return
        viewModelScope.launch { settingsRepository.setFeedSort(sort) }
    }

    /**
     * Sends 首页 to a page it is not currently holding.
     *
     * The screen calls this only when the target is genuinely absent — a page already in the loaded
     * window is a scroll, not a fetch, and going through here would throw away everything after it
     * for no reason. What lands is a new window starting at [page]: the site pages forwards only, so
     * arriving at page 40 means holding page 40 onwards and nothing before it.
     */
    fun goToPage(page: Int) {
        val target = page.coerceIn(FeedRemoteMediator.FIRST_PAGE, _uiState.value.totalPages.coerceAtLeast(1))
        val slug = _uiState.value.categorySlug
        if (_uiState.value.startPageOf(slug) == target) return
        _uiState.update { it.copy(startPages = it.startPages + (slug to target)) }
    }

    /**
     * Where [page] starts among the rows 首页 is already holding, or null when it holds none of it.
     *
     * This is the question [goToPage] is the answer to only half the time. The reader who has scrolled
     * through five pages has all five in the database, and stepping back to the fourth should be a
     * scroll — but the pager keeps one window of rows in memory and re-makes it on every write, so
     * asking the list would say "not loaded" about a page the reader was looking at a moment ago and
     * fetch it again.
     */
    suspend fun rowIndexOfPage(page: Int): Int? =
        repository.feedRowIndexOfPage(_uiState.value.categorySlug, _uiState.value.sort, page)

    /**
     * Commits an edit made on the strip itself: the new left-to-right order, and which boards are
     * parked at the tail.
     *
     * The strip sends whole lists rather than "moved X to 3" or "parked Y" because a drag is already
     * a whole-list operation by the time the finger lifts, and a parked board is also a move. One
     * write per gesture, and the flow above turns it back into two halves.
     *
     * 综合 is filtered out on the way in. It is not a board, so it has no slug to rank, and the strip
     * pins it in front regardless.
     */
    fun saveBoardArrangement(
        order: List<String>,
        parked: Set<String>,
    ) {
        viewModelScope.launch { settingsRepository.setHomeBoardArrangement(order, parked) }
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory =
            viewModelFactory {
                initializer {
                    PostListViewModel(
                        container.postRepository,
                        container.categoryRepository,
                        container.settingsRepository,
                        container.sessionRepository.state,
                        container.sessionRepository.state
                            .distinctUntilChangedBy { it.generation }
                            .flatMapLatest { session ->
                                if (session.isSignedIn) {
                                    container.profileRepository
                                        .observeProfile(session.fingerprint)
                                        .map { profile -> profile?.let { HomeAccount(it.name, it.avatarUrl) } }
                                } else {
                                    flowOf(null)
                                }
                            },
                    )
                }
            }
    }
}

/**
 * Everything that decides *which* pager the screen is showing.
 *
 * A data class rather than a `Triple` so `distinctUntilChanged` compares fields that have names, and
 * so adding a fourth reason to rebuild cannot silently reorder the destructuring.
 */
private data class FeedKey(
    val categorySlug: String?,
    val sort: FeedSort,
    /** A jump is a different pager, for the same reason a different board is: the rows are replaced. */
    val startPage: Int,
    val sessionGeneration: Int,
)

/** The signed-in account as the home bar draws it: a face, and the name its monogram falls back to. */
data class HomeAccount(
    val name: String,
    val avatarUrl: String?,
)

/**
 * Everything about the list that is *not* the list.
 *
 * Row data, loading and error state deliberately do not appear here — they belong to the paging
 * stream. Mirroring them in would recreate the second copy phase two removed.
 */
@Immutable
data class PostListUiState(
    /** Null while signed out, or until 我的 has loaded the profile once. */
    val account: HomeAccount? = null,
    val boards: List<Board> = listOf(CategoryRepository.FRONT_PAGE),
    /**
     * Boards the user parked at the tail of the strip.
     *
     * Separate from [boards] rather than a flag on them: nothing outside the strip may treat these as
     * selectable, and a list the feed can page through is exactly what [boards] is.
     */
    val parkedBoards: List<Board> = emptyList(),
    val categorySlug: String? = null,
    /**
     * 排序, mirroring [io.github.nodyssey.data.settings.UserSettings.feedSort]'s own default so the
     * menu does not show the wrong tick for the frame before DataStore answers.
     */
    val sort: FeedSort = FeedSort.LAST_REPLY,
    /**
     * 设置 › 首页翻页栏, mirroring [io.github.nodyssey.data.settings.UserSettings.homePageBar]'s own
     * default so the bar does not blink into place once DataStore answers.
     */
    val pageBarEnabled: Boolean = true,
    /**
     * Where each board's loaded window starts — absent unless 翻页栏 has sent that board somewhere.
     *
     * Part of the state rather than a field because it selects the pager: changing it is what makes
     * the mediator replace the stored rows instead of appending to them. Keyed by board because the
     * boards are pages the reader swipes between, and each of them holds its own window; a single
     * number here would send the neighbour back to page one every time the selection moved.
     */
    val startPages: Map<String?, Int> = emptyMap(),
    /** How many pages the site says this feed has, as of the last page stored. */
    val totalPages: Int = 1,
) {
    /**
     * The selected board's name, or null on the mixed front page.
     *
     * Null rather than "综合" on purpose: it feeds the "needs login" screen, and "「综合」需要登录"
     * would be a sentence about a board that does not exist.
     */
    val selectedBoardTitle: String?
        get() = categorySlug?.let { slug -> boards.firstOrNull { it.slug == slug }?.title }

    /** Where [slug]'s window starts; the first page for every board 翻页栏 has not moved. */
    fun startPageOf(slug: String?): Int = startPages[slug] ?: FeedRemoteMediator.FIRST_PAGE

    /** The selected board's page, which is the only one 翻页栏 is ever about. */
    val startPage: Int
        get() = startPageOf(categorySlug)
}

internal fun Throwable.toSiteError(): SiteError = (this as? SiteException)?.error ?: SiteError.Unknown
