package io.github.nodyssey.data.offline

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import coil3.intercept.Interceptor
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.ImageResult
import coil3.size.Size
import io.github.nodyssey.core.ActiveSite
import io.github.nodyssey.core.Site
import io.github.nodyssey.data.FakePostRemoteDataSource
import io.github.nodyssey.data.MutableClock
import io.github.nodyssey.data.OfflineSettings
import io.github.nodyssey.data.RoomCollectedPostMetaStore
import io.github.nodyssey.data.inMemoryDatabase
import io.github.nodyssey.data.local.NodeSeekDatabase
import io.github.nodyssey.data.local.OfflineImageEntity
import io.github.nodyssey.data.local.OfflineStatus
import io.github.nodyssey.data.local.OfflineThreadEntity
import io.github.nodyssey.data.local.createNodeSeekDatabase
import io.github.nodyssey.data.local.databaseFileName
import io.github.nodyssey.data.testPreferenceStore
import io.github.plaza.core.AppDispatchers
import io.github.plaza.core.richtext.RichNode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.nio.file.Files

/**
 * Regression tests for per-site offline image isolation and one-time legacy migration.
 */
@RunWith(RobolectricTestRunner::class)
class OfflineSiteIsolationTest {
    private lateinit var filesDir: File
    private lateinit var nodeSeekDb: NodeSeekDatabase
    private lateinit var deepFloodDb: NodeSeekDatabase
    private val clock = MutableClock()

    @Before
    fun setUp() {
        filesDir = Files.createTempDirectory("offline-site-isolation").toFile().apply { deleteOnExit() }
        nodeSeekDb = inMemoryDatabase()
        deepFloodDb = inMemoryDatabase()
    }

    @After
    fun tearDown() {
        ActiveSite.install(Site.DEFAULT)
        nodeSeekDb.close()
        deepFloodDb.close()
        filesDir.deleteRecursively()
    }

    @Test
    fun `nodeseek and deepflood resolve separate offline directories`() {
        val nodeSeek = AndroidOfflineFileStore.of(filesDir, Site.NODESEEK)
        val deepFlood = AndroidOfflineFileStore.of(filesDir, Site.DEEPFLOOD)

        assertEquals(File(filesDir, "offline-nodeseek"), nodeSeek.root)
        assertEquals(File(filesDir, "offline-deepflood"), deepFlood.root)

        ActiveSite.install(Site.NODESEEK)
        assertSame(nodeSeek, AndroidOfflineFileStore.of(filesDir))

        ActiveSite.install(Site.DEEPFLOOD)
        assertSame(deepFlood, AndroidOfflineFileStore.of(filesDir))
    }

    @Test
    fun `sweeping or clearing one site never deletes the other site's offline images`() =
        runTest {
            val sharedUrl = "https://img.example/shared.png"
            val nodeSeekOnlyUrl = "https://img.example/ns-only.png"
            val deepFloodOnlyUrl = "https://img.example/df-only.png"

            val nodeSeekFiles = AndroidOfflineFileStore.of(filesDir, Site.NODESEEK)
            val deepFloodFiles = AndroidOfflineFileStore.of(filesDir, Site.DEEPFLOOD)

            val nodeSeekRemote =
                FakePostRemoteDataSource().apply {
                    detailResult = { postId, page ->
                        threadWithImages(postId, page, sharedUrl, nodeSeekOnlyUrl)
                    }
                }
            val deepFloodRemote =
                FakePostRemoteDataSource().apply {
                    detailResult = { postId, page ->
                        threadWithImages(postId, page, sharedUrl, deepFloodOnlyUrl)
                    }
                }

            val nodeSeekLibrary =
                library(nodeSeekDb, nodeSeekRemote, nodeSeekFiles, testPreferenceStore(backgroundScope))
            val deepFloodLibrary =
                library(deepFloodDb, deepFloodRemote, deepFloodFiles, testPreferenceStore(backgroundScope))

            clock.nowMillis = DAY
            nodeSeekLibrary.download(listOf(10L))
            nodeSeekLibrary.drainQueue()
            deepFloodLibrary.download(listOf(10L))
            deepFloodLibrary.drainQueue()

            assertNotNull(nodeSeekFiles.fileOf(sharedUrl))
            assertNotNull(nodeSeekFiles.fileOf(nodeSeekOnlyUrl))
            assertNotNull(deepFloodFiles.fileOf(sharedUrl))
            assertNotNull(deepFloodFiles.fileOf(deepFloodOnlyUrl))

            // Expiring and sweeping DeepFlood must leave NodeSeek's files untouched.
            deepFloodLibrary.updateSettings(OfflineSettings(retentionDays = 7))
            clock.nowMillis = DAY * 20
            deepFloodLibrary.sweepExpired()

            assertNull(deepFloodFiles.fileOf(sharedUrl))
            assertNull(deepFloodFiles.fileOf(deepFloodOnlyUrl))
            assertNotNull(nodeSeekFiles.fileOf(sharedUrl))
            assertNotNull(nodeSeekFiles.fileOf(nodeSeekOnlyUrl))

            // Re-download DeepFlood, then clear DeepFlood: NodeSeek remains untouched.
            deepFloodLibrary.download(listOf(10L))
            deepFloodLibrary.drainQueue()
            assertNotNull(deepFloodFiles.fileOf(sharedUrl))

            deepFloodLibrary.clearAll()

            assertNull(deepFloodFiles.fileOf(sharedUrl))
            assertNull(deepFloodFiles.fileOf(deepFloodOnlyUrl))
            assertNotNull(nodeSeekFiles.fileOf(sharedUrl))
            assertNotNull(nodeSeekFiles.fileOf(nodeSeekOnlyUrl))

            // Re-download DeepFlood, then clear NodeSeek: DeepFlood remains untouched.
            deepFloodLibrary.download(listOf(10L))
            deepFloodLibrary.drainQueue()
            nodeSeekLibrary.clearAll()

            assertNull(nodeSeekFiles.fileOf(sharedUrl))
            assertNull(nodeSeekFiles.fileOf(nodeSeekOnlyUrl))
            assertNotNull(deepFloodFiles.fileOf(sharedUrl))
            assertNotNull(deepFloodFiles.fileOf(deepFloodOnlyUrl))
        }

    @Test
    fun `pre-existing deepflood images in legacy offline directory are copied without deleting nodeseek copies`() =
        runTest {
            val sharedUrl = "https://img.example/shared.png"
            val deepFloodOnlyUrl = "https://img.example/df-only.png"
            val nodeSeekOnlyUrl = "https://img.example/ns-only.png"
            val sharedBytes = "shared-image".encodeToByteArray()
            val deepFloodBytes = "df-image".encodeToByteArray()
            val nodeSeekBytes = "ns-image".encodeToByteArray()

            // Simulate pre-isolation state: all images sit in legacy `filesDir/offline/images`.
            val legacyStore = AndroidOfflineFileStore(File(filesDir, "offline"))
            val sharedName = legacyStore.nameOf(sharedUrl)
            val deepFloodName = legacyStore.nameOf(deepFloodOnlyUrl)
            val nodeSeekName = legacyStore.nameOf(nodeSeekOnlyUrl)
            legacyStore.write(sharedName, sharedBytes)
            legacyStore.write(deepFloodName, deepFloodBytes)
            legacyStore.write(nodeSeekName, nodeSeekBytes)

            // DeepFlood's DB already references `sharedUrl` and `deepFloodOnlyUrl`.
            seedStoredThreadWithImages(
                db = deepFloodDb,
                postId = 42L,
                images =
                listOf(
                    OfflineImageEntity(42L, sharedUrl, sharedName, sharedBytes.size.toLong()),
                    OfflineImageEntity(42L, deepFloodOnlyUrl, deepFloodName, deepFloodBytes.size.toLong()),
                ),
            )

            val deepFloodFiles = AndroidOfflineFileStore.of(filesDir, Site.DEEPFLOOD)
            val deepFloodLibrary =
                library(deepFloodDb, FakePostRemoteDataSource(), deepFloodFiles, testPreferenceStore(backgroundScope))

            val migration = requireNotNull(deepFloodFiles.legacyImages)
            assertTrue(migration.pending)
            assertNull(deepFloodFiles.fileOf(sharedUrl))

            // Reading a stored DeepFlood page triggers migration before images are loaded.
            assertNotNull(deepFloodLibrary.storedPage(42L, 1))

            val migratedShared = requireNotNull(deepFloodFiles.fileOf(sharedUrl))
            val migratedDfOnly = requireNotNull(deepFloodFiles.fileOf(deepFloodOnlyUrl))
            assertEquals(File(filesDir, "offline-deepflood/images/$sharedName"), migratedShared)
            assertEquals(File(filesDir, "offline-deepflood/images/$deepFloodName"), migratedDfOnly)
            assertArrayEquals(sharedBytes, migratedShared.readBytes())
            assertArrayEquals(deepFloodBytes, migratedDfOnly.readBytes())

            // NodeSeek-only image was NOT copied into DeepFlood's directory.
            assertNull(deepFloodFiles.fileOf(nodeSeekOnlyUrl))
            assertFalse(File(filesDir, "offline-deepflood/images/$nodeSeekName").exists())

            // Legacy copies remain intact for NodeSeek.
            assertNotNull(legacyStore.fileOf(sharedUrl))
            assertNotNull(legacyStore.fileOf(deepFloodOnlyUrl))
            assertNotNull(legacyStore.fileOf(nodeSeekOnlyUrl))
            assertArrayEquals(sharedBytes, legacyStore.fileOf(sharedUrl)!!.readBytes())

            // Migration is marked complete and persisted across store instances.
            assertFalse(migration.pending)
            val restartedStore =
                AndroidOfflineFileStore(
                    root = File(filesDir, "offline-deepflood"),
                    legacyRoot = File(filesDir, "offline"),
                )
            assertFalse(restartedStore.legacyImages!!.pending)
        }

    @Test
    fun `single site upgrade reclaims legacy images only after confirming the other database is absent`() = runTest {
        val legacy = AndroidOfflineFileStore(File(filesDir, "offline"))
        val url = "https://img.example/only.png"
        val name = legacy.nameOf(url)
        val bytes = "only".encodeToByteArray()
        legacy.write(name, bytes)
        val node = AndroidOfflineFileStore.of(filesDir, Site.NODESEEK)
        node.legacyImages!!.migrate(listOf(name))
        var opened = false
        suspend fun checkInactive(listFiles: () -> Collection<String>) {
            migrateInactiveOfflineImages(
                active = Site.NODESEEK,
                filesFor = { AndroidOfflineFileStore.of(filesDir, it) },
                databaseFiles = listFiles,
                openDatabase = {
                    opened = true
                    deepFloodDb
                },
            )
        }
        checkInactive { error("directory unavailable") }
        assertTrue(File(filesDir, "offline/images/$name").isFile)
        checkInactive { listOf("nodeseek.db") }
        assertFalse(opened)
        assertFalse(File(filesDir, "offline/images").exists())
        assertArrayEquals(bytes, requireNotNull(node.fileOf(url)).readBytes())
    }

    @Test
    fun `background migration reads the inactive site database without changing the active site`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        ActiveSite.install(Site.NODESEEK)
        val legacy = AndroidOfflineFileStore(File(filesDir, "offline"))
        val url = "https://img.example/deep.png"
        val name = legacy.nameOf(url)
        val bytes = "deep".encodeToByteArray()
        legacy.write(name, bytes)
        val db = createNodeSeekDatabase(context, Site.DEEPFLOOD)
        try {
            seedStoredThreadWithImages(db, 7L, listOf(OfflineImageEntity(7L, url, name, bytes.size.toLong())))
        } finally {
            db.close()
        }
        assertTrue(context.getDatabasePath(databaseFileName(Site.DEEPFLOOD)).isFile)
        AndroidOfflineFileStore.of(filesDir, Site.NODESEEK).legacyImages!!.migrate(emptyList())
        migrateInactiveOfflineImages(
            active = ActiveSite.current,
            filesFor = { AndroidOfflineFileStore.of(filesDir, it) },
            databaseFiles = { context.databaseList().asList() },
            openDatabase = { createNodeSeekDatabase(context, it) },
        )
        val deep = AndroidOfflineFileStore.of(filesDir, Site.DEEPFLOOD)
        assertArrayEquals(bytes, requireNotNull(deep.fileOf(url)).readBytes())
        assertFalse(File(filesDir, "offline/images").exists())
        assertEquals(Site.NODESEEK, ActiveSite.current)
    }

    @Test
    fun `clearing nodeseek before deepflood opens preserves shared images until both migrations finish`() = runTest {
        val legacy = AndroidOfflineFileStore(File(filesDir, "offline"))
        val url = "https://img.example/shared.png"
        val name = legacy.nameOf(url)
        val bytes = "shared".encodeToByteArray()
        legacy.write(name, bytes)
        for (db in listOf(nodeSeekDb, deepFloodDb)) {
            seedStoredThreadWithImages(db, 7L, listOf(OfflineImageEntity(7L, url, name, bytes.size.toLong())))
        }
        val node = AndroidOfflineFileStore.of(filesDir, Site.NODESEEK)
        val first = library(nodeSeekDb, FakePostRemoteDataSource(), node, testPreferenceStore(backgroundScope))
        first.ensureLegacyMigrated()
        assertArrayEquals(bytes, requireNotNull(node.fileOf(url)).readBytes())
        first.clearAll()
        assertNull(node.fileOf(url))
        assertTrue(File(filesDir, "offline/images/$name").isFile)

        val deep = AndroidOfflineFileStore.of(filesDir, Site.DEEPFLOOD)
        library(deepFloodDb, FakePostRemoteDataSource(), deep, testPreferenceStore(backgroundScope)).ensureLegacyMigrated()
        assertArrayEquals(bytes, requireNotNull(deep.fileOf(url)).readBytes())
        assertFalse(File(filesDir, "offline/images").exists())
    }

    @Test
    fun `failed image copy retries after restart before the shared directory is reclaimed`() {
        val legacy = AndroidOfflineFileStore(File(filesDir, "offline"))
        val url = "https://img.example/retry.png"
        val name = legacy.nameOf(url)
        val bytes = "retry".encodeToByteArray()
        legacy.write(name, bytes)
        AndroidOfflineFileStore.of(filesDir, Site.DEEPFLOOD).legacyImages!!.migrate(emptyList())
        val node = AndroidOfflineFileStore.of(filesDir, Site.NODESEEK)
        val blocked = File(node.root, "images/$name")
        assertTrue(blocked.mkdirs())
        val migration = requireNotNull(node.legacyImages)
        migration.migrate(listOf(name))
        assertTrue(migration.pending)
        assertTrue(File(filesDir, "offline/images/$name").isFile)

        assertTrue(blocked.delete())
        val restarted = AndroidOfflineFileStore(node.root, legacy.root)
        restarted.legacyImages!!.migrate(listOf(name))
        assertArrayEquals(bytes, requireNotNull(restarted.fileOf(url)).readBytes())
        assertFalse(File(filesDir, "offline/images").exists())
    }

    @Test
    fun `an unrelated image skips migration and a failed copy backs off before retrying`() = runTest {
        val files = AndroidOfflineFileStore.of(filesDir, Site.DEEPFLOOD)
        val legacy = AndroidOfflineFileStore(File(filesDir, "offline"))
        val url = "https://img.example/owned.png"
        val name = legacy.nameOf(url)
        legacy.write(name, byteArrayOf(7))
        seedStoredThreadWithImages(deepFloodDb, 7L, listOf(OfflineImageEntity(7L, url, name, 1L)))
        val library = library(deepFloodDb, FakePostRemoteDataSource(), files, testPreferenceStore(backgroundScope))
        val interceptor = OfflineImageInterceptor(files) { library.ensureLegacyMigrated() }
        val context = ApplicationProvider.getApplicationContext<Context>()
        suspend fun load(image: String): Any? {
            val chain = RecordingChain(ImageRequest.Builder(context).data(image).build())
            interceptor.intercept(chain)
            return chain.forwardedRequest?.data
        }

        val avatar = "https://img.example/avatar.png"
        assertEquals(avatar, load(avatar))
        val migration = requireNotNull(files.legacyImages)
        assertTrue(migration.pending)
        val target = File(files.root, "images/$name")
        assertTrue(target.mkdirs())
        assertEquals(url, load(url))
        assertTrue(target.delete())
        assertEquals(url, load(url))
        assertTrue(migration.pending)
        clock.advanceBy(60_000L)
        assertEquals(target, load(url))
        assertArrayEquals(byteArrayOf(7), target.readBytes())
    }

    @Test
    fun `offline image interceptor migrates legacy deepflood image on first read`() =
        runTest {
            val url = "https://img.example/df-cached.png"
            val bytes = "cached-df-bytes".encodeToByteArray()

            val legacyStore = AndroidOfflineFileStore(File(filesDir, "offline"))
            val fileName = legacyStore.nameOf(url)
            legacyStore.write(fileName, bytes)

            seedStoredThreadWithImages(
                db = deepFloodDb,
                postId = 7L,
                images = listOf(OfflineImageEntity(7L, url, fileName, bytes.size.toLong())),
            )

            val deepFloodFiles = AndroidOfflineFileStore.of(filesDir, Site.DEEPFLOOD)
            val deepFloodLibrary =
                library(deepFloodDb, FakePostRemoteDataSource(), deepFloodFiles, testPreferenceStore(backgroundScope))

            val interceptor =
                OfflineImageInterceptor(
                    files = deepFloodFiles,
                    ensureMigrated = { deepFloodLibrary.ensureLegacyMigrated() },
                )
            val context = ApplicationProvider.getApplicationContext<Context>()
            val chain = RecordingChain(ImageRequest.Builder(context).data(url).build())

            interceptor.intercept(chain)

            val forwarded = requireNotNull(chain.forwardedRequest)
            assertEquals(File(filesDir, "offline-deepflood/images/$fileName"), forwarded.data)
            assertEquals(url, forwarded.memoryCacheKey)
            // Legacy file was copied, not moved.
            assertTrue(File(filesDir, "offline/images/$fileName").isFile)
        }

    private suspend fun seedStoredThreadWithImages(
        db: NodeSeekDatabase,
        postId: Long,
        images: List<OfflineImageEntity>,
    ) {
        val dao = db.offlineDao()
        dao.upsert(
            OfflineThreadEntity(
                postId = postId,
                title = "thread $postId",
                body = FakePostRemoteDataSource.content("body"),
                totalPages = 1,
                storedCommentCount = 0,
                remoteCommentCount = 0,
                status = OfflineStatus.DOWNLOADED,
                progress = null,
                failure = null,
                textBytes = 10,
                queuedAtMillis = 1L,
                downloadedAtMillis = 2L,
            ),
        )
        dao.upsertImages(images)
    }

    private fun threadWithImages(
        postId: Long,
        page: Int,
        vararg urls: String,
    ) = FakePostRemoteDataSource
        .detail(postId, page, commentCount = 0, totalPages = 1)
        .copy(
            body =
            FakePostRemoteDataSource
                .content("with pictures")
                .copy(nodes = urls.map { RichNode.BlockImage(it, alt = null) }),
        )

    private fun library(
        db: NodeSeekDatabase,
        remote: FakePostRemoteDataSource,
        files: AndroidOfflineFileStore,
        store: DataStore<Preferences>,
    ) = RoomOfflineLibrary(
        dao = db.offlineDao(),
        remote = remote,
        files = files,
        images = FixedImageSource(),
        collectedMeta = RoomCollectedPostMetaStore(db.collectedPostMetaDao(), clock),
        settingsStore = OfflineSettingsStore(store),
        scheduler = NoOpScheduler,
        clock = clock,
        dispatchers = AppDispatchers(io = Dispatchers.Unconfined, default = Dispatchers.Unconfined),
        requestSpacingMillis = 0,
    )

    private class RecordingChain(
        override val request: ImageRequest,
    ) : Interceptor.Chain {
        override val size: Size = Size.ORIGINAL
        var forwardedRequest: ImageRequest? = null

        override fun withRequest(request: ImageRequest): Interceptor.Chain =
            RecordingChain(request).also { forwardedRequest = request }

        override fun withSize(size: Size): Interceptor.Chain = this

        override suspend fun proceed(): ImageResult {
            forwardedRequest = request
            return ErrorResult(null, request, RuntimeException("terminal"))
        }
    }

    private object NoOpScheduler : OfflineWorkScheduler {
        override fun startDrain(
            wifiOnly: Boolean,
            restart: Boolean,
        ) = Unit

        override fun ensureMaintenance() = Unit
    }

    private class FixedImageSource : OfflineImageSource {
        override suspend fun fetch(
            url: String,
            maxBytes: Long,
        ): ByteArray = "bytes:$url".encodeToByteArray()
    }

    private companion object {
        const val DAY = 24L * 60 * 60 * 1000
    }
}
