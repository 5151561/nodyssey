package io.github.nodyssey.core.net

import io.github.nodyssey.core.NodeSeekSite
import io.github.plaza.core.AppClock
import io.github.plaza.core.AppDispatchers
import io.github.plaza.core.net.HttpRequest
import io.github.plaza.core.net.HttpResponse
import io.github.plaza.core.net.HttpTransport
import io.github.plaza.core.net.MinIntervalGate
import io.github.plaza.core.net.RetryingTransport
import io.github.plaza.core.net.SiteError
import io.github.plaza.core.net.SiteException
import io.github.plaza.core.net.UploadProgress
import io.github.plaza.core.net.WebUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The cookie generation owns shared reads. An account transition retires even a read in backoff. */
class ForumReads {
    internal class Generation(val blocked: Boolean) {
        val job = SupervisorJob()
    }

    private val generation = MutableStateFlow(Generation(false))

    internal fun current(): Generation =
        generation.value.also { if (it.blocked) throw SiteException(SiteError.SessionUnrecognised) }

    internal fun onSessionChanged() {
        val next = Generation(false)
        val previous = generation.getAndUpdate { if (it.blocked) it else next }
        if (!previous.blocked) previous.job.cancel()
    }

    private val signOutLock = Mutex()

    internal suspend fun duringSignOut(clear: suspend () -> Unit) {
        signOutLock.withLock {
            val blocked = Generation(true)
            generation.getAndUpdate { blocked }.job.cancel()
            try {
                clear()
            } finally {
                generation.value = Generation(false)
            }
        }
    }
}

/** One flight per identical GET, including headers. Never share a write or retain a completed response. */
class ForumTransport(
    delegate: HttpTransport,
    private val reads: ForumReads,
    private val dispatchers: AppDispatchers,
    clock: AppClock,
) : HttpTransport {
    private val search = MinIntervalGate(2_000L, clock)
    private val retrying = RetryingTransport(
        delegate,
        markers = NodeSeekSite.CONFIG.markers,
        beforeAttempt = { request ->
            if (WebUrl.parse(request.url)?.path == NodeSeekSite.CONFIG.markers.searchPath) search.awaitTurn()
        },
    )

    private class Flight(val result: Deferred<HttpResponse>, var readers: Int = 0)

    private val lock = Mutex()
    private val flights = mutableMapOf<Pair<ForumReads.Generation, HttpRequest>, Flight>()

    override suspend fun execute(request: HttpRequest, onUploadProgress: UploadProgress?): HttpResponse {
        if (!request.method.equals("GET", ignoreCase = true)) {
            val response = retrying.execute(request, onUploadProgress)
            // A refresh after a write (e.g. mark viewed) needs a new read. Existing readers
            // still own their flights and release them normally.
            lock.withLock { flights.clear() }
            return response
        }
        if (request.body != null || onUploadProgress != null) return retrying.execute(request, onUploadProgress)
        val generation = reads.current()
        val key = generation to request
        val flight = lock.withLock {
            val existing = flights[key]?.takeUnless { it.result.isCompleted }
            val shared = existing ?: Flight(
                CoroutineScope(generation.job + dispatchers.io).async(start = CoroutineStart.LAZY) {
                    retrying.execute(request)
                },
            ).also { flights[key] = it }
            shared.readers++
            shared
        }
        try {
            val answer = flight.result.await()
            if (generation !== reads.current()) throw SiteException(SiteError.SessionUnrecognised)
            return answer
        } catch (e: CancellationException) {
            // Retiring the shared job must not silently cancel a still-active screen or Paging load.
            currentCoroutineContext().ensureActive()
            if (!generation.job.isActive) throw SiteException(SiteError.SessionUnrecognised)
            throw e
        } finally {
            withContext(NonCancellable) {
                lock.withLock {
                    if (--flight.readers == 0) {
                        if (flights[key] === flight) flights.remove(key)
                        flight.result.cancel()
                    }
                }
            }
        }
    }
}
