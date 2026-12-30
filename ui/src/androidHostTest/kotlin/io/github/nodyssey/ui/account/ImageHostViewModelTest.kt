package io.github.nodyssey.ui.account

import io.github.nodyssey.data.imagehost.ConfigProblem
import io.github.nodyssey.data.imagehost.CustomHostFields
import io.github.nodyssey.data.imagehost.HostedImage
import io.github.nodyssey.data.imagehost.ImageHostConfig
import io.github.nodyssey.data.imagehost.ImageHostEncryptionException
import io.github.nodyssey.data.imagehost.ImageHostError
import io.github.nodyssey.data.imagehost.ImageHostException
import io.github.nodyssey.data.imagehost.ImageHostProvider
import io.github.nodyssey.data.imagehost.ImageHostRepository
import io.github.nodyssey.data.imagehost.ImageHostUpload
import io.github.nodyssey.ui.resources.Res
import io.github.nodyssey.ui.resources.imagehost_key_not_stored
import io.github.nodyssey.ui.resources.imagehost_storage_error
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

private const val KEY = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
private const val OTHER_KEY = "1|lskytokenthatisnothexadecimal"

@OptIn(ExperimentalCoroutinesApi::class)
class ImageHostViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val repository = FakeImageHostRepository()

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `with nothing connected the screen says so instead of showing an empty gallery`() = runTest(dispatcher) {
        val viewModel = ImageHostViewModel(repository)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertFalse(state.connected)
        assertEquals(ImageHostError.NotConfigured, state.imagesError)
        assertEquals(0, repository.imagesCalls)
    }

    /**
     * The credential is the one string on this screen that would let somebody else upload under the
     * account, so it never goes back into the field or the state — only a fingerprint of it does.
     */
    @Test
    fun `a saved credential is never echoed back, only masked`() = runTest(dispatcher) {
        val viewModel = ImageHostViewModel(repository)
        advanceUntilIdle()

        viewModel.updateToken(KEY)
        viewModel.save()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state.connected)
        assertEquals("", state.tokenInput)
        assertEquals("0123……cdef", state.credentialMask)
        assertFalse("the full key must not be reachable from state", state.toString().contains(KEY))
    }

    @Test
    fun `something that is not a NodeImage key is refused before any request`() = runTest(dispatcher) {
        val viewModel = ImageHostViewModel(repository)
        advanceUntilIdle()

        viewModel.updateToken("粘贴错了")
        viewModel.save()
        advanceUntilIdle()

        assertEquals(ConfigProblem.IMPLAUSIBLE_TOKEN, viewModel.uiState.value.problem)
        assertTrue(repository.saved.isEmpty())
    }

    /**
     * Switching hosts must not carry one host's credential to another, and must not make the user
     * re-paste the one they had. Each host's fields are its own.
     */
    @Test
    fun `each host keeps its own credential across a switch`() = runTest(dispatcher) {
        repository.store(
            ImageHostConfig(ImageHostProvider.LSKY_PRO, siteUrl = "https://img.example.com", token = OTHER_KEY),
        )
        val viewModel = ImageHostViewModel(repository)
        advanceUntilIdle()

        viewModel.updateToken(KEY)
        viewModel.save()
        advanceUntilIdle()
        assertEquals("0123……cdef", viewModel.uiState.value.credentialMask)

        viewModel.selectProvider(ImageHostProvider.LSKY_PRO)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(ImageHostProvider.LSKY_PRO, state.provider)
        assertEquals("https://img.example.com", state.siteUrlInput)
        assertEquals("", state.tokenInput)
        assertEquals("1|ls……imal", state.credentialMask)

        viewModel.selectProvider(ImageHostProvider.NODE_IMAGE)
        advanceUntilIdle()
        assertEquals("0123……cdef", viewModel.uiState.value.credentialMask)
    }

    @Test
    fun `changing origin cannot send the saved key to another server`() = runTest(dispatcher) {
        repository.store(ImageHostConfig(ImageHostProvider.LSKY_PRO, "https://old.example.com", OTHER_KEY))
        repository.select(ImageHostProvider.LSKY_PRO)
        val viewModel = ImageHostViewModel(repository)
        advanceUntilIdle()
        val calls = repository.imagesCalls
        for (url in listOf("https://new.example.com", "http://old.example.com", "https://old.example.com:8443")) {
            viewModel.updateSiteUrl(url)
            viewModel.save()
            advanceUntilIdle()
            assertEquals(ConfigProblem.MISSING_TOKEN, viewModel.uiState.value.problem)
        }
        assertTrue(repository.saved.isEmpty())
        assertEquals(calls, repository.imagesCalls)
    }

    @Test
    fun `custom credentials are cleared when switching servers`() = runTest(dispatcher) {
        val fields = CustomHostFields(headerValue = "secret", formFields = "token=old")
        repository.store(ImageHostConfig(ImageHostProvider.CUSTOM, "https://old.example.com", custom = fields))
        repository.select(ImageHostProvider.CUSTOM)
        val viewModel = ImageHostViewModel(repository)
        advanceUntilIdle()
        viewModel.updateSiteUrl("https://old.example.com/path")
        assertEquals(fields, viewModel.uiState.value.custom)
        viewModel.updateSiteUrl("https://new.example.com/upload")
        assertEquals("", viewModel.uiState.value.custom.headerValue)
        viewModel.updateCustom { it.copy(headerValue = "new secret") }
        viewModel.updateSiteUrl("https://third.example.com/upload")
        viewModel.save()
        advanceUntilIdle()
        assertEquals("", repository.saved.single().custom.headerValue)
        assertEquals("", repository.saved.single().custom.formFields)
    }

    @Test
    fun `a same origin path change keeps the saved key`() = runTest(dispatcher) {
        repository.store(
            ImageHostConfig(ImageHostProvider.LSKY_PRO, siteUrl = "https://old.example.com", token = OTHER_KEY),
        )
        repository.select(ImageHostProvider.LSKY_PRO)
        val viewModel = ImageHostViewModel(repository)
        advanceUntilIdle()

        viewModel.updateSiteUrl("https://OLD.example.com:443/api")
        viewModel.save()
        advanceUntilIdle()

        assertEquals(OTHER_KEY, repository.saved.last().token)
        assertEquals("https://OLD.example.com:443/api", repository.saved.last().siteUrl)
    }

    /**
     * Two of the six publish an upload endpoint and nothing else. An empty gallery would read as
     * "the host lost your images", and the recovery for that is nothing like the real one.
     */
    @Test
    fun `a host with no listing endpoint says so rather than showing nothing`() = runTest(dispatcher) {
        repository.store(ImageHostConfig(ImageHostProvider.IMGBB, token = "imgbbkey"))
        repository.select(ImageHostProvider.IMGBB)
        val viewModel = ImageHostViewModel(repository)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.connected)
        assertEquals(ImageHostError.Unsupported, viewModel.uiState.value.imagesError)
        assertEquals("a host with no list must not be asked for one", 0, repository.imagesCalls)
    }

    @Test
    fun `connecting loads what is already on the host`() = runTest(dispatcher) {
        repository.images = listOf(item("abc"), item("def"))
        val viewModel = ImageHostViewModel(repository)
        advanceUntilIdle()

        viewModel.updateToken(KEY)
        viewModel.save()
        advanceUntilIdle()

        assertEquals(2, viewModel.uiState.value.images.size)
    }

    /** Deleting is irreversible, so it goes through a confirmation and nothing happens without one. */
    @Test
    fun `delete is confirmed before it happens and removes the row after`() = runTest(dispatcher) {
        repository.store(ImageHostConfig(ImageHostProvider.NODE_IMAGE, token = KEY))
        repository.images = listOf(item("abc"), item("def"))
        val viewModel = ImageHostViewModel(repository)
        advanceUntilIdle()

        viewModel.requestDelete(item("abc"))
        advanceUntilIdle()
        assertEquals("abc", viewModel.uiState.value.deleting?.id)
        assertTrue("nothing may be deleted on request alone", repository.deleted.isEmpty())

        viewModel.confirmDelete()
        advanceUntilIdle()

        assertEquals(listOf("abc"), repository.deleted)
        assertEquals(listOf("def"), viewModel.uiState.value.images.map { it.id })
    }

    @Test
    fun `a rejected key is reported as a key problem, not an empty gallery`() = runTest(dispatcher) {
        repository.store(ImageHostConfig(ImageHostProvider.NODE_IMAGE, token = KEY))
        repository.failure = ImageHostException(ImageHostError.InvalidKey)
        val viewModel = ImageHostViewModel(repository)
        advanceUntilIdle()

        assertEquals(ImageHostError.InvalidKey, viewModel.uiState.value.imagesError)
    }

    @Test
    fun `disconnecting forgets the credential and stops offering the gallery`() = runTest(dispatcher) {
        repository.store(ImageHostConfig(ImageHostProvider.NODE_IMAGE, token = KEY))
        val viewModel = ImageHostViewModel(repository)
        advanceUntilIdle()

        viewModel.requestDisconnect()
        viewModel.confirmDisconnect()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertFalse(state.connected)
        assertNull(state.credentialMask)
        assertEquals(ImageHostError.NotConfigured, state.imagesError)
    }

    /**
     * The one host whose credential may legitimately be empty is also the one whose 断开 could not
     * work: clearing only the secret left an address, field names and a path — a configuration that
     * is still complete, so the next visit said 已连接 and every attachment still went to that
     * server. There was no other way to remove it either, because an empty address is refused by
     * the validator before it can be saved over the old one.
     */
    @Test
    fun `disconnecting a custom host removes the whole configuration, fields on screen included`() =
        runTest(dispatcher) {
            repository.store(
                ImageHostConfig(
                    provider = ImageHostProvider.CUSTOM,
                    siteUrl = "https://img.example.com/api/upload",
                    custom = CustomHostFields(fileField = "smfile", headerValue = "secret", urlPath = "data.url"),
                ),
            )
            repository.select(ImageHostProvider.CUSTOM)
            val viewModel = ImageHostViewModel(repository)
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.connected)

            viewModel.requestDisconnect()
            viewModel.confirmDisconnect()
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertFalse(state.connected)
            assertEquals("", state.siteUrlInput)
            assertEquals(CustomHostFields(), state.custom)
            assertEquals(ImageHostProvider.CUSTOM, repository.disconnected)
        }

    /**
     * A credential is stored through the platform's key store, and a device that refuses to encrypt
     * stores nothing rather than the credential in the clear. Announcing 已保存 over that is how a
     * refused write becomes a save button that appears to do nothing: the fingerprint on screen is
     * of a credential that never landed, and the next visit says 未连接 with an empty field.
     */
    @Test
    fun `a credential the key store refused is reported rather than announced as saved`() = runTest(dispatcher) {
        repository.keyStoreRefuses = true
        val viewModel = ImageHostViewModel(repository)
        advanceUntilIdle()

        viewModel.updateToken(KEY)
        viewModel.save()
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertFalse("a credential that was not stored is not a connection", state.connected)
        assertNull(state.credentialMask)
        assertEquals(AccountMessage.Info(Res.string.imagehost_key_not_stored), state.message)
    }

    @Test
    fun `failed replacement preserves the connected credential and allows retry`() = runTest(dispatcher) {
        repository.store(ImageHostConfig(ImageHostProvider.NODE_IMAGE, token = KEY))
        val viewModel = ImageHostViewModel(repository)
        advanceUntilIdle()
        repository.keyStoreRefuses = true
        val replacement = KEY.reversed()
        viewModel.updateToken(replacement)
        viewModel.save()
        advanceUntilIdle()
        val state = viewModel.uiState.value
        assertTrue(state.connected)
        assertEquals("0123……cdef", state.credentialMask)
        assertEquals(replacement, state.tokenInput)
        assertEquals(AccountMessage.Info(Res.string.imagehost_key_not_stored), state.message)
        repository.keyStoreRefuses = false
        viewModel.save()
        advanceUntilIdle()
        assertEquals(replacement, repository.saved.last().token)
        assertEquals("", viewModel.uiState.value.tokenInput)
    }

    @Test
    fun `a suspended save preserves new edits and prevents overlapping gallery mutations`() = runTest(dispatcher) {
        repository.select(ImageHostProvider.LSKY_PRO)
        repository.store(ImageHostConfig(ImageHostProvider.LSKY_PRO, "https://old.example.com", KEY))
        repository.images = listOf(item("old"))
        val viewModel = ImageHostViewModel(repository)
        advanceUntilIdle()
        val gate = CompletableDeferred<Unit>()
        repository.saveGate = gate
        viewModel.updateSiteUrl("https://new.example.com")
        viewModel.updateToken(OTHER_KEY)
        viewModel.save()
        runCurrent()
        viewModel.updateSiteUrl("https://next.example.com")
        viewModel.updateToken(KEY)
        viewModel.save()
        viewModel.requestDelete(item("old"))
        viewModel.confirmDelete()
        viewModel.requestDisconnect()
        viewModel.confirmDisconnect()
        runCurrent()
        assertTrue(repository.deleted.isEmpty())
        assertTrue(viewModel.uiState.value.connected)
        repository.failure = ImageHostException(ImageHostError.Network)
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(OTHER_KEY, repository.saved.single().token)
        val state = viewModel.uiState.value
        assertEquals(KEY, state.tokenInput)
        assertEquals("https://next.example.com", state.siteUrlInput)
        assertTrue(state.images.isEmpty())
        assertFalse(state.isSaving)
    }

    @Test
    fun `a late save from a previous host does not overwrite the newly selected host or its token`() =
        runTest(dispatcher) {
            repository.store(
                ImageHostConfig(ImageHostProvider.LSKY_PRO, siteUrl = "https://img.example.com", token = OTHER_KEY),
            )
            val viewModel = ImageHostViewModel(repository)
            advanceUntilIdle()

            val saveGate = CompletableDeferred<Unit>()
            repository.saveGate = saveGate

            viewModel.updateToken(KEY)
            viewModel.save()
            runCurrent()

            // Switch hosts while the first save is still suspended.
            viewModel.selectProvider(ImageHostProvider.LSKY_PRO)
            advanceUntilIdle()
            assertEquals(ImageHostProvider.LSKY_PRO, viewModel.uiState.value.provider)

            // Now let the stale NodeImage save complete.
            repository.saveGate = null
            saveGate.complete(Unit)
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertEquals(ImageHostProvider.LSKY_PRO, state.provider)
            assertEquals("https://img.example.com", state.siteUrlInput)
            assertEquals("1|ls……imal", state.credentialMask)
            assertTrue(state.connected)
            assertNull(state.message)

            // Saving an address edit on Lsky Pro with a blank token must still use Lsky Pro's stored token.
            viewModel.updateSiteUrl("https://img.example.com/new")
            viewModel.save()
            advanceUntilIdle()
            assertEquals(ImageHostProvider.LSKY_PRO, repository.saved.last().provider)
            assertEquals(OTHER_KEY, repository.saved.last().token)
        }

    @Test
    fun `a late disconnect from a previous host does not clear the newly selected host`() =
        runTest(dispatcher) {
            repository.store(
                ImageHostConfig(
                    provider = ImageHostProvider.CUSTOM,
                    siteUrl = "https://custom.example.com/upload",
                    custom = CustomHostFields(fileField = "file", headerValue = "secret", urlPath = "data.url"),
                ),
            )
            repository.store(
                ImageHostConfig(ImageHostProvider.LSKY_PRO, siteUrl = "https://img.example.com", token = OTHER_KEY),
            )
            repository.imagesByProvider[ImageHostProvider.LSKY_PRO] = listOf(item("lsky-1"))
            repository.select(ImageHostProvider.CUSTOM)
            val viewModel = ImageHostViewModel(repository)
            advanceUntilIdle()

            val disconnectGate = CompletableDeferred<Unit>()
            repository.disconnectGate = disconnectGate

            viewModel.requestDisconnect()
            viewModel.confirmDisconnect()
            runCurrent()

            viewModel.selectProvider(ImageHostProvider.LSKY_PRO)
            advanceUntilIdle()
            assertEquals(ImageHostProvider.LSKY_PRO, viewModel.uiState.value.provider)

            repository.disconnectGate = null
            disconnectGate.complete(Unit)
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertEquals(ImageHostProvider.LSKY_PRO, state.provider)
            assertTrue(state.connected)
            assertEquals("https://img.example.com", state.siteUrlInput)
            assertEquals("1|ls……imal", state.credentialMask)
            assertEquals(listOf("lsky-1"), state.images.map { it.id })
            assertNull(state.imagesError)
            assertNull(state.message)

            // Confirm storedToken for Lsky Pro was not cleared by the stale disconnect.
            viewModel.updateSiteUrl("https://img.example.com/path")
            viewModel.save()
            advanceUntilIdle()
            assertEquals(OTHER_KEY, repository.saved.last().token)
        }

    @Test
    fun `a late refresh from a previous host does not overwrite the newly selected host gallery`() =
        runTest(dispatcher) {
            repository.store(ImageHostConfig(ImageHostProvider.NODE_IMAGE, token = KEY))
            repository.store(
                ImageHostConfig(ImageHostProvider.LSKY_PRO, siteUrl = "https://img.example.com", token = OTHER_KEY),
            )
            repository.imagesByProvider[ImageHostProvider.NODE_IMAGE] = listOf(item("node-1"))
            repository.imagesByProvider[ImageHostProvider.LSKY_PRO] = listOf(item("lsky-1"))

            val firstRefreshGate = CompletableDeferred<Unit>()
            repository.imagesGates[ImageHostProvider.NODE_IMAGE] = firstRefreshGate

            val viewModel = ImageHostViewModel(repository)
            runCurrent()
            assertTrue(viewModel.uiState.value.isLoadingImages)

            viewModel.selectProvider(ImageHostProvider.LSKY_PRO)
            advanceUntilIdle()
            assertEquals(listOf("lsky-1"), viewModel.uiState.value.images.map { it.id })

            firstRefreshGate.complete(Unit)
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertEquals(ImageHostProvider.LSKY_PRO, state.provider)
            assertEquals(listOf("lsky-1"), state.images.map { it.id })
            assertFalse(state.isLoadingImages)
            assertNull(state.imagesError)
        }

    @Test
    fun `failed settings writes retain the connection and allow retry`() = runTest(dispatcher) {
        val viewModel = ImageHostViewModel(repository)
        advanceUntilIdle()
        repository.writeFailure = IOException("disk full")
        viewModel.updateToken(KEY)
        viewModel.save()
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.isSaving)
        assertEquals(KEY, viewModel.uiState.value.tokenInput)
        assertEquals(AccountMessage.Info(Res.string.imagehost_storage_error), viewModel.uiState.value.message)

        repository.writeFailure = null
        viewModel.save()
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.connected)
        repository.writeFailure = IOException("disk full")
        viewModel.requestDisconnect()
        viewModel.confirmDisconnect()
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.isSaving)
        assertTrue(viewModel.uiState.value.connected)
        viewModel.selectProvider(ImageHostProvider.SMMS)
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.isLoading)
        assertEquals(ImageHostProvider.NODE_IMAGE, viewModel.uiState.value.provider)
        repository.writeFailure = null
        viewModel.selectProvider(ImageHostProvider.SMMS)
        advanceUntilIdle()
        assertEquals(ImageHostProvider.SMMS, viewModel.uiState.value.provider)
    }

    @Test
    fun `refresh and settings writes cannot race a pending deletion`() = runTest(dispatcher) {
        repository.store(ImageHostConfig(ImageHostProvider.NODE_IMAGE, token = KEY))
        repository.images = listOf(item("delete"), item("keep"))
        val viewModel = ImageHostViewModel(repository)
        advanceUntilIdle()
        val gate = CompletableDeferred<Unit>()
        repository.deleteGate = gate
        viewModel.requestDelete(item("delete"))
        viewModel.confirmDelete()
        runCurrent()
        viewModel.save()
        viewModel.requestDisconnect()
        viewModel.confirmDisconnect()
        runCurrent()
        assertTrue(repository.saved.isEmpty())
        assertNull(repository.disconnected)
        val refreshGate = CompletableDeferred<Unit>()
        repository.imagesGates[ImageHostProvider.NODE_IMAGE] = refreshGate
        viewModel.refresh()
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        refreshGate.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf(item("keep")), viewModel.uiState.value.images)
        assertFalse(viewModel.uiState.value.isLoadingImages)
    }

    @Test
    fun `a late delete from a previous host does not mutate or announce on the newly selected host`() =
        runTest(dispatcher) {
            repository.store(ImageHostConfig(ImageHostProvider.NODE_IMAGE, token = KEY))
            repository.store(
                ImageHostConfig(ImageHostProvider.LSKY_PRO, siteUrl = "https://img.example.com", token = OTHER_KEY),
            )
            repository.imagesByProvider[ImageHostProvider.NODE_IMAGE] = listOf(item("shared"), item("node-only"))
            repository.imagesByProvider[ImageHostProvider.LSKY_PRO] = listOf(item("shared"))

            val viewModel = ImageHostViewModel(repository)
            advanceUntilIdle()

            val deleteGate = CompletableDeferred<Unit>()
            repository.deleteGate = deleteGate

            viewModel.requestDelete(item("shared"))
            viewModel.confirmDelete()
            runCurrent()

            viewModel.selectProvider(ImageHostProvider.LSKY_PRO)
            advanceUntilIdle()
            assertEquals(listOf("shared"), viewModel.uiState.value.images.map { it.id })

            repository.deleteGate = null
            deleteGate.complete(Unit)
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertEquals(ImageHostProvider.LSKY_PRO, state.provider)
            assertEquals(listOf("shared"), state.images.map { it.id })
            assertNull(state.message)
        }

    @Test
    fun `rapid provider switches only apply the final selection when config loads out of order`() =
        runTest(dispatcher) {
            repository.store(
                ImageHostConfig(ImageHostProvider.LSKY_PRO, siteUrl = "https://img.example.com", token = OTHER_KEY),
            )
            repository.store(ImageHostConfig(ImageHostProvider.IMGBB, token = "imgbbsecretkey"))
            val viewModel = ImageHostViewModel(repository)
            advanceUntilIdle()

            val lskyConfigGate = CompletableDeferred<Unit>()
            repository.configGates[ImageHostProvider.LSKY_PRO] = lskyConfigGate

            viewModel.selectProvider(ImageHostProvider.LSKY_PRO)
            runCurrent()
            viewModel.selectProvider(ImageHostProvider.IMGBB)
            advanceUntilIdle()

            lskyConfigGate.complete(Unit)
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertEquals(ImageHostProvider.IMGBB, state.provider)
            assertEquals("imgb……tkey", state.credentialMask)
            assertEquals(ImageHostError.Unsupported, state.imagesError)
        }

    @Test
    fun `switching back to the original host while the target host config is still loading stays on the original host`() =
        runTest(dispatcher) {
            repository.store(ImageHostConfig(ImageHostProvider.NODE_IMAGE, token = KEY))
            repository.store(
                ImageHostConfig(ImageHostProvider.LSKY_PRO, siteUrl = "https://img.example.com", token = OTHER_KEY),
            )
            val viewModel = ImageHostViewModel(repository)
            advanceUntilIdle()
            assertEquals(ImageHostProvider.NODE_IMAGE, viewModel.uiState.value.provider)

            val lskyConfigGate = CompletableDeferred<Unit>()
            repository.configGates[ImageHostProvider.LSKY_PRO] = lskyConfigGate

            // A -> B: repository.select(B) finishes quickly while load(B) is still suspended on config(B).
            viewModel.selectProvider(ImageHostProvider.LSKY_PRO)
            runCurrent()
            assertEquals(ImageHostProvider.NODE_IMAGE, viewModel.uiState.value.provider)

            // B -> A before config(B) resolves: must still re-select A instead of ignoring it as a no-op.
            viewModel.selectProvider(ImageHostProvider.NODE_IMAGE)
            advanceUntilIdle()

            lskyConfigGate.complete(Unit)
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertEquals(ImageHostProvider.NODE_IMAGE, state.provider)
            assertEquals("0123……cdef", state.credentialMask)
            assertEquals("", state.siteUrlInput)
        }

    @Test
    fun `actions during config loading cannot cancel the switch or mutate the old host`() = runTest(dispatcher) {
        repository.store(ImageHostConfig(ImageHostProvider.NODE_IMAGE, token = KEY))
        val viewModel = ImageHostViewModel(repository)
        advanceUntilIdle()
        val gate = CompletableDeferred<Unit>()
        repository.configGates[ImageHostProvider.LSKY_PRO] = gate
        viewModel.selectProvider(ImageHostProvider.LSKY_PRO)
        runCurrent()
        viewModel.updateToken(OTHER_KEY)
        viewModel.save()
        viewModel.requestDelete(item("abc"))
        viewModel.confirmDelete()
        viewModel.requestDisconnect()
        viewModel.confirmDisconnect()
        runCurrent()
        gate.complete(Unit)
        advanceUntilIdle()
        assertTrue(repository.saved.isEmpty())
        assertTrue(repository.deleted.isEmpty())
        assertEquals(ImageHostProvider.LSKY_PRO, viewModel.uiState.value.provider)
        viewModel.selectProvider(ImageHostProvider.NODE_IMAGE)
        advanceUntilIdle()
        assertEquals("0123……cdef", viewModel.uiState.value.credentialMask)
    }

    private fun item(id: String) = HostedImage(
        id = id,
        fileName = "$id.webp",
        url = "https://cdn.nodeimage.com/i/$id.webp",
        uploadTime = "2026-07-28T04:04:11Z",
        sizeBytes = 1214,
        mimeType = "image/webp",
    )
}

@OptIn(ExperimentalCoroutinesApi::class)
private class FakeImageHostRepository : ImageHostRepository {
    private val configs = MutableStateFlow(emptyMap<ImageHostProvider, ImageHostConfig>())
    private val chosen = MutableStateFlow(ImageHostProvider.NODE_IMAGE)

    var images: List<HostedImage> = emptyList()
    val imagesByProvider = mutableMapOf<ImageHostProvider, List<HostedImage>>()
    var failure: ImageHostException? = null

    /** Optional suspension points for exercising interleaved provider switches. */
    var saveGate: CompletableDeferred<Unit>? = null
    var disconnectGate: CompletableDeferred<Unit>? = null
    var disconnected: ImageHostProvider? = null
    var deleteGate: CompletableDeferred<Unit>? = null
    val imagesGates = mutableMapOf<ImageHostProvider, CompletableDeferred<Unit>>()
    val configGates = mutableMapOf<ImageHostProvider, CompletableDeferred<Unit>>()

    /** A device whose Keystore turns every write down. See [save]. */
    var keyStoreRefuses = false
    var writeFailure: IOException? = null
    val deleted = mutableListOf<String>()
    val saved = mutableListOf<ImageHostConfig>()
    var imagesCalls = 0

    /** Seeds a host as if it had been configured on a previous visit. */
    fun store(config: ImageHostConfig) {
        configs.value = configs.value + (config.provider to config)
    }

    override val selected: Flow<ImageHostProvider> = chosen

    override fun config(provider: ImageHostProvider): Flow<ImageHostConfig> = flow {
        configGates[provider]?.await()
        configs.map { it[provider] ?: ImageHostConfig(provider) }.collect { emit(it) }
    }

    override val current: Flow<ImageHostConfig> = chosen.flatMapLatest { config(it) }

    override suspend fun select(provider: ImageHostProvider) {
        writeFailure?.let { throw it }
        chosen.value = provider
    }

    override suspend fun save(config: ImageHostConfig) {
        writeFailure?.let { throw it }
        saveGate?.await()
        saved += config
        if (keyStoreRefuses) throw ImageHostEncryptionException()
        store(config)
    }

    override suspend fun disconnect(provider: ImageHostProvider) {
        writeFailure?.let { throw it }
        disconnectGate?.await()
        disconnected = provider
    }

    override suspend fun upload(
        upload: ImageHostUpload,
        onProgress: (Float) -> Unit,
    ): HostedImage = throw UnsupportedOperationException("not used by this screen")

    override suspend fun images(expected: ImageHostConfig?): List<HostedImage> {
        imagesCalls++
        val provider = expected?.provider ?: chosen.value
        imagesGates[provider]?.await()
        failure?.let { throw it }
        return imagesByProvider[provider] ?: images
    }

    override suspend fun delete(expected: ImageHostConfig, image: HostedImage) {
        deleteGate?.await()
        failure?.let { throw it }
        deleted += image.id
    }
}
