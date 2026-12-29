package io.github.nodyssey.core.net

import io.github.nodyssey.core.NodeSeekSite
import io.github.nodyssey.core.html.Fixtures
import io.github.nodyssey.data.NetworkPostDataSource
import io.github.nodyssey.data.diagnostics.PostReadDiagnostics
import io.github.nodyssey.model.FeedSort
import io.github.plaza.core.AppDispatchers
import io.github.plaza.core.net.HttpRequest
import io.github.plaza.core.net.RecordingTransport
import io.github.plaza.core.net.SiteError
import io.github.plaza.core.net.SiteException
import io.github.plaza.core.net.SiteHtmlClient
import io.github.plaza.core.net.httpResponse
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ForumTransportTest {
    private val request = HttpRequest(NodeSeekSite.BASE_URL + "/search?q=abc")
    private val gateway = httpResponse("busy", code = 503)
    private val ok = httpResponse("ok")
    private val reads = ForumReads()

    private fun TestScope.transport(inner: RecordingTransport): ForumTransport {
        val dispatcher = StandardTestDispatcher(testScheduler)
        return ForumTransport(inner, reads, AppDispatchers(dispatcher, dispatcher)) {
            1_700_000_000_000L + testScheduler.currentTime
        }
    }

    @Test
    fun `first search starts immediately and each retry respects the search interval`() = runTest {
        val inner = RecordingTransport(gateway, gateway, ok)
        val client = transport(inner)
        val answer = async { client.execute(request) }
        runCurrent()
        assertEquals(1, inner.requests.size)
        assertEquals(ok, answer.await())
        assertEquals(4_000L, testScheduler.currentTime)
    }

    @Test
    fun `cancelling one reader leaves the other on the same retry and does not cache the answer`() = runTest {
        val inner = RecordingTransport(gateway, ok, gateway, ok)
        val client = transport(inner)
        val first = async { client.execute(request) }
        val other = async { client.execute(request) }
        runCurrent()
        first.cancel()
        assertEquals(ok, other.await())
        assertEquals(2, inner.requests.size)
        client.execute(request)
        assertEquals(4, inner.requests.size)
    }

    @Test
    fun `a refresh after marking read cannot join a count request started before the write`() = runTest {
        val counts = HttpRequest(NodeSeekSite.BASE_URL + NodeSeekJsonClient.PATH_UNREAD_COUNT)
        val inner = RecordingTransport(gateway, ok, httpResponse("fresh"), httpResponse("retry"))
        val client = transport(inner)
        val old = async { client.execute(counts) }
        runCurrent()
        client.execute(HttpRequest(NodeSeekSite.BASE_URL + "/api/notification/markViewed", method = "POST"))
        assertEquals("fresh", client.execute(counts).body)
        assertEquals("retry", old.await().body)
    }

    @Test
    fun `the last cancellation stops retry and cleanup blocks reads until the jar is cleared`() = runTest {
        val inner = RecordingTransport(gateway, ok)
        val client = transport(inner)
        val reader = async { client.execute(request) }
        runCurrent()
        reader.cancel()
        advanceUntilIdle()
        assertTrue(reader.isCancelled)
        assertEquals(1, inner.requests.size)
        reads.duringSignOut {
            reads.onSessionChanged()
            val error = assertFailsWith<SiteException> { client.execute(request) }
            assertEquals(SiteError.SessionUnrecognised, error.error)
        }
        assertEquals(ok, client.execute(request))
        assertEquals(2, inner.requests.size)
    }

    @Test
    fun `a session change cancels the old retry without joining it on the next account`() = runTest {
        val inner = RecordingTransport(gateway, ok)
        val client = transport(inner)
        val old = async { assertFailsWith<SiteException> { client.execute(request) }.error }
        runCurrent()
        reads.onSessionChanged()
        assertEquals(ok, client.execute(request))
        assertEquals(SiteError.SessionUnrecognised, old.await())
        assertEquals(2, inner.requests.size)
    }

    @Test
    fun `only a search redirected to the guest search provider prompts sign in`() = runTest {
        val redirect = httpResponse("", url = "https://www.google.com/search?q=smart")
        val inner = RecordingTransport(redirect, redirect, httpResponse("", url = request.url))
        val dispatcher = StandardTestDispatcher(testScheduler)
        val html = SiteHtmlClient(transport(inner), AppDispatchers(dispatcher, dispatcher), NodeSeekSite.CONFIG)
        val search = NodeSeekSite.postSearchPath("smart", sort = FeedSort.POST_TIME)

        assertEquals(SiteError.LoginRequired, assertFailsWith<SiteException> { html.getHtml(search) }.error)
        assertEquals(SiteError.Unparsable, assertFailsWith<SiteException> { html.getHtml("/") }.error)
        assertEquals(SiteError.Unparsable, assertFailsWith<SiteException> { html.getHtml(search) }.error)
    }

    @Test
    fun `a redirect to page one cannot fill the second page of a feed or thread`() = runTest {
        val inner = RecordingTransport(
            httpResponse(Fixtures.load("page-1.html")),
            httpResponse(Fixtures.load("post-703863-1.html")),
        )
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = AppDispatchers(dispatcher, dispatcher)
        val html = SiteHtmlClient(transport(inner), dispatchers, NodeSeekSite.CONFIG)
        val remote = NetworkPostDataSource(html, dispatchers)
        assertEquals(
            SiteError.Unparsable,
            assertFailsWith<SiteException> { remote.loadList(null, 2, FeedSort.LAST_REPLY) }.error,
        )
        assertEquals(SiteError.Unparsable, assertFailsWith<SiteException> { remote.loadDetail(703863, 2) }.error)
    }

    @Test
    fun `a challenge without the mitigation header never gets retried or lost on redirect lookup`() = runTest {
        val inner = RecordingTransport(httpResponse(Fixtures.load("cloudflare-challenge.html"), code = 503), ok)
        val dispatcher = StandardTestDispatcher(testScheduler)
        val html = SiteHtmlClient(transport(inner), AppDispatchers(dispatcher, dispatcher), NodeSeekSite.CONFIG)
        val failure = assertFailsWith<SiteException> { html.resolveRedirect("/member?t=name") }
        assertEquals(SiteError.Cloudflare(NodeSeekSite.BASE_URL + "/member?t=name"), failure.error)
        assertEquals(1, inner.requests.size)
    }

    @Test
    fun `only search accepts the short query refusal and mismatched pages cannot replace cached content`() = runTest {
        val short = httpResponse(Fixtures.load("search-too-short.html"), code = 404)
        val inner = RecordingTransport(
            short,
            short,
            httpResponse(Fixtures.load("post-703863-1.html")),
            httpResponse(Fixtures.load("page-1.html")),
            httpResponse(Fixtures.load("post-703863-1.html")),
            httpResponse(Fixtures.load("post-703863-1.html")),
        )
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = AppDispatchers(dispatcher, dispatcher)
        val html = SiteHtmlClient(transport(inner), dispatchers, NodeSeekSite.CONFIG)
        val diagnostics = PostReadDiagnostics()
        val remote = NetworkPostDataSource(html, dispatchers, diagnostics)
        assertEquals(
            SiteError.QueryTooShort,
            assertFailsWith<SiteException> {
                remote.loadSearch("a", 1, null, FeedSort.LAST_REPLY)
            }.error,
        )
        assertEquals(SiteError.Http(404), assertFailsWith<SiteException> { remote.loadDetail(1, 1) }.error)
        assertEquals(
            SiteError.Unparsable,
            assertFailsWith<SiteException> {
                remote.loadList(null, 1, FeedSort.LAST_REPLY)
            }.error,
        )
        assertEquals(SiteError.Unparsable, assertFailsWith<SiteException> { remote.loadDetail(1, 1) }.error)
        assertEquals(SiteError.Unparsable, assertFailsWith<SiteException> { remote.loadDetail(2, 1) }.error)
        assertEquals(703863L, remote.loadDetail(703863, 1).postId)
        assertEquals(2, diagnostics.snapshot().refused)
        assertEquals(3, diagnostics.snapshot().parsing)
    }
}
