package io.github.nodyssey.data

import io.github.nodyssey.core.NodeSeekSite
import io.github.nodyssey.core.html.PostDetailParser
import io.github.nodyssey.core.html.PostListParser
import io.github.nodyssey.core.html.PostSourceParser
import io.github.nodyssey.core.html.SearchParser
import io.github.nodyssey.data.diagnostics.PostReadDiagnostics
import io.github.nodyssey.model.FeedSort
import io.github.nodyssey.model.PostDetail
import io.github.nodyssey.model.PostListPage
import io.github.nodyssey.model.PostSource
import io.github.plaza.core.AppDispatchers
import io.github.plaza.core.net.SiteError
import io.github.plaza.core.net.SiteException
import io.github.plaza.core.net.SiteHtmlClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext

/**
 * Fetches and parses pages. Nothing more.
 *
 * This used to *be* the repository, which is why the list lived in memory and vanished on the way
 * back from a post. It is now strictly a writer into Room: [PostRepository] owns the data, this owns
 * the transport.
 */
interface PostRemoteDataSource {
    suspend fun loadList(
        categorySlug: String?,
        page: Int,
        sort: FeedSort,
    ): PostListPage

    /**
     * One page of `/search?q=…`, which is a board listing at a different route — same markup, same
     * parser, same one-request-per-page contract as [loadList].
     */
    suspend fun loadSearch(
        query: String,
        page: Int,
        categorySlug: String?,
        sort: FeedSort,
    ): PostListPage

    suspend fun loadDetail(
        postId: Long,
        page: Int,
    ): PostDetail

    /**
     * The Markdown behind one page of a thread, for the editor.
     *
     * Always a live request, never the cache — see [PostSourceParser]. Defaulted so the many
     * read-only test doubles of this interface do not have to answer a question they are never asked.
     *
     * @return null when the page carried no readable `__config__`.
     */
    suspend fun loadSource(
        postId: Long,
        page: Int,
    ): PostSource? = throw UnsupportedOperationException("This data source does not read post sources")
}

class NetworkPostDataSource(
    private val client: SiteHtmlClient,
    private val dispatchers: AppDispatchers,
    private val diagnostics: PostReadDiagnostics = PostReadDiagnostics(),
) : PostRemoteDataSource {
    private suspend fun <T> readPage(path: String, parse: (String) -> T): T = diagnostics.record {
        val html = client.getHtml(path)
        withContext(dispatchers.default) {
            try {
                parse(html)
            } catch (e: CancellationException) {
                throw e
            } catch (e: SiteException) {
                throw e
            } catch (e: Exception) {
                throw SiteException(SiteError.Unparsable, e)
            }
        }
    }

    override suspend fun loadList(categorySlug: String?, page: Int, sort: FeedSort): PostListPage =
        readPage(NodeSeekSite.listPath(categorySlug, page, sort)) { PostListParser.parsePage(it, page) }

    override suspend fun loadSearch(
        query: String,
        page: Int,
        categorySlug: String?,
        sort: FeedSort,
    ): PostListPage = readPage(NodeSeekSite.postSearchPath(query.trim(), page, categorySlug, sort)) {
        SearchParser.parsePosts(it, page)
    }

    override suspend fun loadDetail(postId: Long, page: Int): PostDetail =
        readPage(NodeSeekSite.postPath(postId, page)) { PostDetailParser.parse(it, postId, page, validatePage = true) }

    override suspend fun loadSource(postId: Long, page: Int): PostSource? =
        readPage(NodeSeekSite.postPath(postId, page)) { PostSourceParser.parse(it, postId) }
}
