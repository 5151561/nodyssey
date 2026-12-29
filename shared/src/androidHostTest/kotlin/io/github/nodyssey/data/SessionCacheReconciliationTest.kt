package io.github.nodyssey.data

import io.github.nodyssey.core.NodeSeekSite
import io.github.nodyssey.data.local.CacheSessionEntity
import io.github.nodyssey.data.local.NodeSeekDatabase
import io.github.nodyssey.data.local.toEntity
import io.github.nodyssey.data.session.FakeSessionCookieStore
import io.github.nodyssey.data.session.SessionRepository
import io.github.plaza.core.net.SessionCookies
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Cross-layer regression tests wiring [SessionCookies] -> [SessionRepository] ->
 * [OfflineFirstPostRepository] against Room.
 *
 * Cloudflare's `cf_clearance` rotates independently of the NodeSeek account session. Renewing it
 * must advance session/clearance generations, retire in-flight reads, and expire cached freshness
 * without wiping the signed-in account's reading records, collected metadata, or cached threads;
 * changing accounts, signing out, or losing confirmation of the previous account must still clear
 * them.
 */
@RunWith(RobolectricTestRunner::class)
class SessionCacheReconciliationTest {
    private lateinit var database: NodeSeekDatabase
    private lateinit var cookieStore: FakeSessionCookieStore
    private lateinit var session: SessionRepository
    private lateinit var readingPositions: RoomReadingPositionStore
    private lateinit var collectedMeta: RoomCollectedPostMetaStore
    private lateinit var repository: OfflineFirstPostRepository
    private val remote = FakePostRemoteDataSource()
    private val clock = MutableClock()

    @Before
    fun setUp() {
        database = inMemoryDatabase()
        cookieStore = FakeSessionCookieStore()
        session = SessionRepository(SessionCookies(NodeSeekSite.CONFIG, cookieStore))
        readingPositions = RoomReadingPositionStore(database.readingPositionDao(), clock)
        collectedMeta = RoomCollectedPostMetaStore(database.collectedPostMetaDao(), clock)
        repository = createRepository()
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun createRepository() =
        OfflineFirstPostRepository(
            database = database,
            remote = remote,
            clock = clock,
            collectedMeta = collectedMeta,
            reads = session.reads,
        )

    private fun setCookie(raw: String) = cookieStore.setCookie(NodeSeekSite.BASE_URL, raw)

    private suspend fun seedAuthenticatedUserState(postId: Long = 42L) {
        val summary = FakePostRemoteDataSource.summary(slug = null, page = 1, commentCount = 5).copy(postId = postId)
        database.feedDao().upsertPosts(listOf(summary.toEntity(clock.nowMillis())))
        repository.refreshThread(postId = postId, page = 1)
        repository.markThreadRead(postId)
        readingPositions.setReadingPosition(postId, ReadingPosition(page = 3, floor = "#25"))
        collectedMeta.remember(
            CollectedPostMeta(
                postId = postId,
                title = "thread $postId",
                authorName = "author",
                categoryTitle = "技术",
            ),
        )
    }

    @Test
    fun `upgrade recognizes the old clearance hash once and survives the next cold start`() = runTest {
        setCookie("session=account-a")
        setCookie("cf_clearance=abc")
        val current = session.sync()
        seedAuthenticatedUserState()
        val oldHash = "cf_clearance=abc;session=account-a".hashCode()
        database.cacheSessionDao().upsert(CacheSessionEntity(0, true, oldHash, 0))
        repository.prepareSession(current, initial = true)
        assertEquals(CacheSessionEntity(authenticated = true, fingerprint = current.fingerprint), database.cacheSessionDao().find())
        setCookie("cf_clearance=xyz")
        createRepository().prepareSession(session.sync(), initial = true)
        assertNotNull(database.readMarkDao().find(42L))
        assertEquals(ReadingPosition(page = 3, floor = "#25"), readingPositions.readingPosition(42L))
    }

    @Test
    fun `upgrade also recognizes an unversioned fingerprint that already excludes clearance`() = runTest {
        setCookie("session=account-a")
        setCookie("cf_clearance=abc")
        seedAuthenticatedUserState()
        val hash = "session=account-a".hashCode()
        database.cacheSessionDao().upsert(CacheSessionEntity(0, true, hash, 0))
        repository.prepareSession(session.sync(), initial = true)
        assertNotNull(database.readMarkDao().find(42L))
        assertEquals(CacheSessionEntity(authenticated = true, fingerprint = hash), database.cacheSessionDao().find())
    }

    @Test
    fun `versioned cache never accepts the clearance-inclusive fallback`() = runTest {
        setCookie("session=account-a")
        setCookie("cf_clearance=abc")
        seedAuthenticatedUserState()
        database.cacheSessionDao().upsert(CacheSessionEntity(0, true, "cf_clearance=abc;session=account-a".hashCode()))
        repository.prepareSession(session.sync(), initial = true)
        assertNull(database.readMarkDao().find(42L))
    }

    @Test
    fun `renewing cf_clearance for the same signed-in account preserves reading records and cached data while expiring freshness`() =
        runTest {
            setCookie("session=account-a")
            setCookie("cf_clearance=clearance-1")
            val signedIn = session.sync()
            repository.prepareSession(signedIn, initial = true)
            seedAuthenticatedUserState(postId = 42L)
            assertTrue(repository.isThreadFresh(42L))

            val readsBefore = session.reads.current()
            setCookie("cf_clearance=clearance-2")
            val renewed = session.sync()
            repository.prepareSession(renewed, initial = false)

            assertEquals(signedIn.fingerprint, renewed.fingerprint)
            assertEquals(signedIn.generation + 1, renewed.generation)
            assertEquals(renewed.generation, renewed.clearanceGeneration)
            assertTrue("clearance renewal should notify ForumReads", session.reads.current() !== readsBefore)

            assertNotNull(repository.thread(42L).first())
            assertNotNull(database.feedDao().findPost(42L))
            assertNotNull(database.readMarkDao().find(42L))
            assertEquals(ReadingPosition(page = 3, floor = "#25"), readingPositions.readingPosition(42L))
            assertEquals("thread 42", collectedMeta.observe().first()[42L]?.title)
            assertFalse("clearance renewal should expire cached freshness for refresh", repository.isThreadFresh(42L))
        }

    @Test
    fun `acquiring cf_clearance after signing in preserves reading records and cached data`() =
        runTest {
            setCookie("session=account-a")
            val signedIn = session.sync()
            assertFalse(signedIn.hasClearance)
            repository.prepareSession(signedIn, initial = true)
            seedAuthenticatedUserState(postId = 42L)

            val readsBefore = session.reads.current()
            setCookie("cf_clearance=clearance-first")
            val cleared = session.sync()
            repository.prepareSession(cleared, initial = false)

            assertTrue(cleared.hasClearance)
            assertEquals(signedIn.fingerprint, cleared.fingerprint)
            assertEquals(signedIn.generation + 1, cleared.generation)
            assertEquals(cleared.generation, cleared.clearanceGeneration)
            assertTrue(session.reads.current() !== readsBefore)

            assertNotNull(repository.thread(42L).first())
            assertNotNull(database.readMarkDao().find(42L))
            assertEquals(ReadingPosition(page = 3, floor = "#25"), readingPositions.readingPosition(42L))
            assertEquals("thread 42", collectedMeta.observe().first()[42L]?.title)
            assertFalse(repository.isThreadFresh(42L))
        }

    @Test
    fun `switching the account cookie clears reading records collected metadata and cached data`() =
        runTest {
            setCookie("session=account-a")
            setCookie("cf_clearance=clearance-1")
            val accountA = session.sync()
            repository.prepareSession(accountA, initial = true)
            seedAuthenticatedUserState(postId = 42L)

            setCookie("session=account-b")
            val accountB = session.sync()
            repository.prepareSession(accountB, initial = false)

            assertNotEquals(accountA.fingerprint, accountB.fingerprint)
            assertEquals(accountA.generation + 1, accountB.generation)
            assertEquals(accountA.clearanceGeneration, accountB.clearanceGeneration)

            assertNull(repository.thread(42L).first())
            assertNull(database.feedDao().findPost(42L))
            assertNull(database.readMarkDao().find(42L))
            assertNull(readingPositions.readingPosition(42L))
            assertTrue(collectedMeta.observe().first().isEmpty())
        }

    @Test
    fun `signing out clears reading records collected metadata and cached data`() =
        runTest {
            setCookie("session=account-a")
            setCookie("cf_clearance=clearance-1")
            val signedIn = session.sync()
            repository.prepareSession(signedIn, initial = true)
            seedAuthenticatedUserState(postId = 42L)

            setCookie("session=")
            val signedOut = session.sync()
            repository.prepareSession(signedOut, initial = false)

            assertFalse(signedOut.isSignedIn)
            assertEquals(signedIn.generation + 1, signedOut.generation)

            assertNull(repository.thread(42L).first())
            assertNull(database.feedDao().findPost(42L))
            assertNull(database.readMarkDao().find(42L))
            assertNull(readingPositions.readingPosition(42L))
            assertTrue(collectedMeta.observe().first().isEmpty())
        }

    @Test
    fun `losing confirmation of the previous account clears cached data on cold start`() =
        runTest {
            setCookie("session=account-a")
            setCookie("cf_clearance=clearance-1")
            val current = session.sync()
            seedAuthenticatedUserState(postId = 42L)
            database.cacheSessionDao().upsert(
                CacheSessionEntity(
                    authenticated = true,
                    fingerprint = current.fingerprint xor 0x1234,
                    fingerprintVersion = 0,
                ),
            )

            val freshRepository = createRepository()
            freshRepository.prepareSession(current, initial = true)

            assertNull(freshRepository.thread(42L).first())
            assertNull(database.feedDao().findPost(42L))
            assertNull(database.readMarkDao().find(42L))
            assertNull(readingPositions.readingPosition(42L))
            assertTrue(collectedMeta.observe().first().isEmpty())
            assertEquals(
                CacheSessionEntity(authenticated = true, fingerprint = current.fingerprint),
                database.cacheSessionDao().find(),
            )
        }
}
