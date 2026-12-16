package io.github.nodyssey.data

import io.github.nodyssey.data.local.NodeSeekDatabase
import io.github.nodyssey.data.local.RichContentJson
import io.github.nodyssey.data.local.toEntity
import io.github.nodyssey.data.local.toSnapshot
import io.github.nodyssey.data.session.SessionState
import io.github.nodyssey.model.TitleKeywordKind
import io.github.plaza.core.net.SiteError
import io.github.plaza.core.net.SiteException
import io.github.plaza.core.richtext.InlineNode
import io.github.plaza.core.richtext.RichNode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** How a thread accumulates across comment pages, and what a re-fetch is allowed to overwrite. */
@RunWith(RobolectricTestRunner::class)
class PostDetailCacheTest {
    private lateinit var database: NodeSeekDatabase
    private val remote = FakePostRemoteDataSource()
    private val clock = MutableClock()
    private lateinit var repository: OfflineFirstPostRepository

    @Before
    fun setUp() {
        database = inMemoryDatabase()
        repository = OfflineFirstPostRepository(database, remote, clock)
    }

    @Test
    fun `an authenticated page finishing after sign out cannot repopulate Room`() = runTest {
        repository.reconcileSession(true, 7)
        assertPendingPageDiscarded { repository.clearSessionData() }
    }

    @Test
    fun `a pending guest page cannot become fresh again after login`() = runTest {
        repository.prepareSession(SessionState(), initial = true)
        assertPendingPageDiscarded {
            repository.prepareSession(SessionState(isSignedIn = true, fingerprint = 7, generation = 1), initial = false)
        }
    }

    private suspend fun CoroutineScope.assertPendingPageDiscarded(transition: suspend () -> Unit) {
        val gate = CompletableDeferred<Unit>()
        remote.gate = gate
        val request = async(start = CoroutineStart.UNDISPATCHED) {
            try {
                repository.refreshThread(42, 1)
                null
            } catch (failure: SiteException) {
                failure.error
            }
        }
        assertEquals(listOf(42L to 1), remote.detailRequests)
        transition()
        gate.complete(Unit)
        assertEquals(SiteError.SessionUnrecognised, request.await())
        assertNull(repository.thread(42).first())
    }

    @Test
    fun `a second screen observing the same login cannot expire the page just refreshed`() = runTest {
        repository.prepareSession(SessionState(), initial = true)
        repository.refreshThread(42, 1)
        val signedIn = SessionState(isSignedIn = true, fingerprint = 7, generation = 1)
        repository.prepareSession(signedIn, initial = false)
        assertFalse(repository.isThreadFresh(42))
        repository.refreshThread(42, 1)
        repository.prepareSession(signedIn, initial = false)
        assertTrue(repository.isThreadFresh(42))
    }

    @After
    fun tearDown() {
        database.close()
    }

    /**
     * The bug this exists to prevent: NodeSeek renders the opening post on page 1 only, so a naive
     * append would store `body = null` over the post the user is reading.
     */
    @Test
    fun `appending page two keeps the opening post`() =
        runTest {
            remote.detailResult = { postId, page ->
                FakePostRemoteDataSource.detail(
                    postId = postId,
                    page = page,
                    body = if (page == 1) FakePostRemoteDataSource.content("the original post") else null,
                    commentCount = 2,
                    totalPages = 3,
                )
            }

            repository.refreshThread(postId = 42, page = 1)
            repository.extendThread(postId = 42, page = 2)

            val thread = requireNotNull(repository.thread(42).first())
            val bodyText = (requireNotNull(thread.body).nodes.first() as RichNode.CodeBlock).code
            assertEquals("the original post", bodyText)
            assertEquals(4, thread.comments.size)
            assertEquals(2, thread.lastLoadedPage)
        }

    @Test
    fun `comments stay in page then position order`() =
        runTest {
            remote.detailResult = { postId, page ->
                FakePostRemoteDataSource.detail(postId, page, commentCount = 2, totalPages = 3)
            }

            repository.refreshThread(postId = 42, page = 1)
            repository.extendThread(postId = 42, page = 2)
            repository.extendThread(postId = 42, page = 3)

            val texts =
                requireNotNull(repository.thread(42).first())
                    .comments
                    .map { (it.nodes.first() as RichNode.CodeBlock).code }
            assertEquals(
                listOf(
                    "page 1 comment 0",
                    "page 1 comment 1",
                    "page 2 comment 0",
                    "page 2 comment 1",
                    "page 3 comment 0",
                    "page 3 comment 1",
                ),
                texts,
            )
        }

    /** Re-reading page 1 deletes later rows, so the loaded slice has to close up behind them. */
    @Test
    fun `re-reading page one resets the loaded slice`() =
        runTest {
            remote.detailResult = { postId, page ->
                FakePostRemoteDataSource.detail(postId, page, commentCount = 1, totalPages = 5)
            }

            repository.refreshThread(postId = 42, page = 1)
            repository.extendThread(postId = 42, page = 2)
            repository.extendThread(postId = 42, page = 3)
            repository.refreshThread(postId = 42, page = 1)

            val thread = requireNotNull(repository.thread(42).first())
            assertEquals(1, thread.firstLoadedPage)
            assertEquals(1, thread.lastLoadedPage)
            assertEquals(1, thread.comments.size)
            assertTrue(thread.hasNextPage)
        }

    /**
     * A jump is a fresh read of a page far from the cached ones. Keeping page 1 alongside page 12
     * would make the list read as one scroll while skipping the hundred floors in between.
     */
    @Test
    fun `refreshing a distant page makes it the whole of the cache`() =
        runTest {
            remote.detailResult = { postId, page ->
                FakePostRemoteDataSource.detail(postId, page, commentCount = 2, totalPages = 20)
            }
            repository.refreshThread(postId = 42, page = 1)

            repository.refreshThread(postId = 42, page = 12)

            val thread = requireNotNull(repository.thread(42).first())
            assertEquals(12, thread.firstLoadedPage)
            assertEquals(12, thread.lastLoadedPage)
            assertEquals(listOf(12, 12), thread.commentPages)
            // Page 12 carries no opening post; the one already read stays readable above it.
            assertNotNull(thread.body)
        }

    /** Paging back from a jumped-to page widens the slice downwards rather than starting over. */
    @Test
    fun `extending backwards keeps the pages already loaded`() =
        runTest {
            remote.detailResult = { postId, page ->
                FakePostRemoteDataSource.detail(postId, page, commentCount = 2, totalPages = 20)
            }
            repository.refreshThread(postId = 42, page = 12)

            repository.extendThread(postId = 42, page = 11)

            val thread = requireNotNull(repository.thread(42).first())
            assertEquals(11, thread.firstLoadedPage)
            assertEquals(12, thread.lastLoadedPage)
            assertEquals(listOf(11, 11, 12, 12), thread.commentPages)
        }

    /**
     * An extend that does not adjoin the slice is not an extend. Storing it as one would leave a hole
     * in the middle of a list the reader scrolls straight through.
     */
    @Test
    fun `extending to a page with a gap before it starts a new slice`() =
        runTest {
            remote.detailResult = { postId, page ->
                FakePostRemoteDataSource.detail(postId, page, commentCount = 2, totalPages = 20)
            }
            repository.refreshThread(postId = 42, page = 1)

            repository.extendThread(postId = 42, page = 7)

            val thread = requireNotNull(repository.thread(42).first())
            assertEquals(7, thread.firstLoadedPage)
            assertEquals(7, thread.lastLoadedPage)
            assertEquals(listOf(7, 7), thread.commentPages)
        }

    @Test
    fun `clearing session data removes feeds threads and read marks but keeps boards`() =
        runTest {
            database.boardDao().replaceAll(listOf(Board("inside", "内版", null).toEntity(0)))
            repository.refreshThread(postId = 42, page = 1)
            repository.markThreadRead(42)
            val positions = RoomReadingPositionStore(database.readingPositionDao(), clock)
            positions.setReadingPosition(42, ReadingPosition(page = 3, floor = "#25"))

            repository.clearSessionData()

            assertNull(repository.thread(42).first())
            assertNull(database.readMarkDao().find(42))
            // The bookmark goes with the read mark: signing out must not leave the next account
            // 上次阅读 pointing at where the previous one stopped.
            assertNull(positions.readingPosition(42))
            assertEquals(1, database.boardDao().count())
        }

    /**
     * 备注, keywords and followed threads are the phone owner's, not the account's: signing out or in
     * as someone else must leave them where they were.
     */
    @Test
    fun `clearing session data keeps the reader's own notes keywords and tracked threads`() =
        runTest {
            UserNoteStore(database.userNoteDao(), clock).setNote(7, "靠谱")
            TitleKeywordStore(database.titleKeywordDao(), clock).add(TitleKeywordKind.BLOCK, "出")
            TrackedThreadStore(database.trackedThreadDao(), clock).track(42, "thread 42", commentCount = 3)

            repository.clearSessionData()

            assertEquals(mapOf(7L to "靠谱"), UserNoteStore(database.userNoteDao(), clock).notes.first())
            assertEquals(listOf("出"), database.titleKeywordDao().list(TitleKeywordKind.BLOCK).map { it.keyword })
            assertEquals(listOf(42L), database.trackedThreadDao().all().map { it.postId })
        }

    @Test
    fun `a signed out cold start clears cache previously marked authenticated`() =
        runTest {
            repository.refreshThread(postId = 42, page = 1)
            repository.reconcileSession(isSignedIn = true, fingerprint = 7)

            val cleared = repository.reconcileSession(isSignedIn = false, fingerprint = 0)

            assertTrue(cleared)
            assertNull(repository.thread(42).first())
        }

    @Test
    fun `a signed out cold start keeps cache created while signed out`() =
        runTest {
            repository.refreshThread(postId = 42, page = 1)
            repository.reconcileSession(isSignedIn = false, fingerprint = 0)

            val cleared = repository.reconcileSession(isSignedIn = false, fingerprint = 0)

            assertFalse(cleared)
            assertNotNull(repository.thread(42).first())
        }

    @Test
    fun `a different authenticated cookie jar cannot inherit the previous cache`() =
        runTest {
            repository.refreshThread(postId = 42, page = 1)
            repository.reconcileSession(isSignedIn = true, fingerprint = 7)

            val cleared = repository.reconcileSession(isSignedIn = true, fingerprint = 8)

            assertTrue(cleared)
            assertNull(repository.thread(42).first())
        }

    @Test
    fun `a thread inside the cache window counts as fresh`() =
        runTest {
            repository.refreshThread(postId = 42, page = 1)

            clock.advanceBy(OfflineFirstPostRepository.THREAD_CACHE_TTL_MILLIS - 1)
            assertTrue(repository.isThreadFresh(42))

            clock.advanceBy(2)
            assertFalse(repository.isThreadFresh(42))
        }

    /** Comments are cascade-deleted with their thread; a trim must not leave orphans behind. */
    @Test
    fun `trimming the cache removes the thread and its comments`() =
        runTest {
            remote.detailResult = { postId, page ->
                FakePostRemoteDataSource.detail(postId, page, commentCount = 2, totalPages = 1)
            }
            repository.refreshThread(postId = 1, page = 1)
            clock.advanceBy(1000)
            repository.refreshThread(postId = 2, page = 1)

            database.postDetailDao().trimTo(1)

            assertNull(database.postDetailDao().findDetail(1))
            assertNotNull(database.postDetailDao().findDetail(2))
            assertEquals(
                emptyList<Long>(),
                database
                    .postDetailDao()
                    .observeThread(1)
                    .first()
                    ?.comments
                    ?.map { it.postId }
                    .orEmpty(),
            )
        }

    /**
     * A table cached before its cells carried inline content still decodes.
     *
     * The converter lets a decode failure out into the DAO, so a row this build could not read would
     * be a crash on opening a thread that was cached by the previous one — not a lost cache entry.
     */
    @Test
    fun `reads a table cached as plain strings`() {
        val stored = """{"type":"table","rows":[["节点","延迟"],["东京","48ms"]]}"""

        val table = RichContentJson.format.decodeFromString<RichNode>(stored) as RichNode.Table

        assertEquals(
            listOf(
                listOf(listOf(InlineNode.Text("节点")), listOf(InlineNode.Text("延迟"))),
                listOf(listOf(InlineNode.Text("东京")), listOf(InlineNode.Text("48ms"))),
            ),
            table.content,
        )
    }

    /**
     * Every discriminator a cached body can carry, decoded from JSON written by hand.
     *
     * Not a round trip: a round trip passes whatever the current code encodes back into the current
     * code, so it stays green through a rename that makes every row already on disk unreadable. These
     * sixteen strings are the actual contract with the cache, and the AST moving between modules —
     * which it did, out of `:app` and into `:core` — must not touch one of them.
     *
     * `alt` is spelled out because it is nullable *without* a default, so it is written on every row
     * and required on read. Leaving it out of this fixture is what proved that.
     */
    @Test
    fun `every node discriminator still decodes`() {
        val stored =
            """
            [
              {"type":"p","inlines":[{"type":"t","text":"x"},{"type":"a","text":"y","url":"https://example.invalid"},
                {"type":"sticker","url":"https://example.invalid/s.png","alt":null},
                {"type":"iimg","url":"https://example.invalid/c.png","alt":null},
                {"type":"qref","name":"n","floor":"#3","url":"https://example.invalid/p-1"},{"type":"br"}]},
              {"type":"h","level":2,"inlines":[]},
              {"type":"img","url":"https://example.invalid/i.png","alt":null},
              {"type":"vote","voteId":2871},
              {"type":"code","code":"ls","language":"sh"},
              {"type":"quote","children":[]},
              {"type":"tabs","tabs":[{"title":"t","children":[]}]},
              {"type":"fold","title":"t","children":[]},
              {"type":"list","ordered":true,"items":[]},
              {"type":"table"},
              {"type":"hr"}
            ]
            """.trimIndent()

        val nodes = RichContentJson.format.decodeFromString<List<RichNode>>(stored)

        assertEquals(
            listOf(
                RichNode.Paragraph::class,
                RichNode.Heading::class,
                RichNode.BlockImage::class,
                RichNode.VotePlaceholder::class,
                RichNode.CodeBlock::class,
                RichNode.Quote::class,
                RichNode.Tabs::class,
                RichNode.Fold::class,
                RichNode.ListBlock::class,
                RichNode.Table::class,
                RichNode.Divider::class,
            ),
            nodes.map { it::class },
        )
        assertEquals(
            listOf(
                InlineNode.Text::class,
                InlineNode.Link::class,
                InlineNode.Sticker::class,
                InlineNode.Image::class,
                InlineNode.QuoteRef::class,
                InlineNode.LineBreak::class,
            ),
            (nodes.first() as RichNode.Paragraph).inlines.map { it::class },
        )
    }

    /** Rich content survives a round trip through JSON, including the sealed-node discriminators. */
    @Test
    fun `stored rich content round trips`() =
        runTest {
            val nodes =
                listOf(
                    RichNode.Heading(level = 2, inlines = emptyList()),
                    RichNode.CodeBlock("println(1)", language = "kotlin"),
                    RichNode.Divider,
                    RichNode.Table(
                        cells =
                        listOf(
                            listOf(
                                listOf(InlineNode.Text("a")),
                                listOf(InlineNode.Link(text = "b", url = "https://example.com")),
                            ),
                        ),
                    ),
                )
            remote.detailResult = { postId, page ->
                FakePostRemoteDataSource.detail(
                    postId = postId,
                    page = page,
                    body = FakePostRemoteDataSource.content("x").copy(nodes = nodes),
                    commentCount = 0,
                )
            }

            repository.refreshThread(postId = 42, page = 1)

            val stored = requireNotNull(database.postDetailDao().observeThread(42).first()).toSnapshot()
            assertEquals(nodes, requireNotNull(stored.body).nodes)
        }
}
