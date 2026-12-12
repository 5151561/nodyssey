package io.github.nodyssey.data.local

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Query
import androidx.room.Relation
import androidx.room.Transaction
import androidx.room.Upsert
import io.github.nodyssey.core.report.QualityReportCache
import io.github.nodyssey.model.PostContent
import io.github.nodyssey.model.PostReactions
import io.github.nodyssey.model.ThreadSnapshot
import kotlinx.coroutines.flow.Flow

/**
 * A cached thread: the opening post plus every comment page fetched so far.
 *
 * `@Relation` has no ORDER BY, so [comments] arrives unordered and has to be sorted by
 * `(page, position)` — [toSnapshot] is the only place that happens.
 */
data class CachedThread(
    @Embedded val detail: PostDetailEntity,
    @Relation(parentColumn = "postId", entityColumn = "postId")
    val comments: List<CommentEntity>,
)

/**
 * Raw-JSON projection of [PostDetailEntity] that bypasses Room's `PostContent` `@TypeConverter`
 * so [ThreadSnapshotDecoder] can reuse already-decoded [PostContent] instances across Room
 * invalidations (reactions, collection toggles, page appends).
 */
data class RawPostDetailRow(
    val postId: Long,
    val title: String,
    val body: String?,
    val totalPages: Int,
    val firstLoadedPage: Int,
    @ColumnInfo(name = "loadedPages") val lastLoadedPage: Int,
    val collected: Boolean?,
    val collectionCount: Int?,
    val isAwarded: Boolean?,
    val cachedAtMillis: Long,
)

/** Raw-JSON projection of [CommentEntity] for incremental decoding in [ThreadSnapshotDecoder]. */
data class RawCommentRow(
    val postId: Long,
    val page: Int,
    val position: Int,
    val content: String,
)

data class RawCachedThread(
    @Embedded val detail: RawPostDetailRow,
    @Relation(parentColumn = "postId", entityColumn = "postId", entity = CommentEntity::class)
    val comments: List<RawCommentRow>,
)

private val COMMENT_ORDER: Comparator<CommentEntity> = compareBy({ it.page }, { it.position })
private val RAW_COMMENT_ORDER: Comparator<RawCommentRow> = compareBy({ it.page }, { it.position })

/**
 * Stateful decoder for a single `observeRawThread` stream.
 *
 * Room's `InvalidationTracker` fires at table granularity, so toggling a bookmark, reacting to one
 * floor, or appending page 5 re-emits every cached row in the thread. Caching decoded [PostContent]
 * instances by `(page, position)` and exact raw JSON equality avoids re-parsing unchanged floors,
 * preserves object identity (`===`) so Compose skips unchanged rows cheaply, and pre-warms
 * [QualityReportCache] on the background thread before [ThreadSnapshot] reaches the UI.
 */
internal class ThreadSnapshotDecoder(
    private val decodeContent: (String) -> PostContent = { RichContentJson.format.decodeFromString(it) },
    private val warmUpReports: (PostContent) -> Unit = QualityReportCache::warmUp,
) {
    private var cachedBodyRaw: String? = null
    private var cachedBody: PostContent? = null
    private var cachedComments = HashMap<Long, Pair<String, PostContent>>()

    fun decode(raw: RawCachedThread?): ThreadSnapshot? {
        if (raw == null) {
            cachedBodyRaw = null
            cachedBody = null
            cachedComments.clear()
            return null
        }

        val detail = raw.detail
        val bodyRaw = detail.body
        val body =
            when {
                bodyRaw == null -> {
                    cachedBodyRaw = null
                    cachedBody = null
                    null
                }

                bodyRaw == cachedBodyRaw && cachedBody != null -> cachedBody

                else -> {
                    val decoded = decodeContent(bodyRaw)
                    warmUpReports(decoded)
                    cachedBodyRaw = bodyRaw
                    cachedBody = decoded
                    decoded
                }
            }

        val ordered = raw.comments.sortedWith(RAW_COMMENT_ORDER)
        val contentList = ArrayList<PostContent>(ordered.size)
        val pageList = ArrayList<Int>(ordered.size)
        val nextCache = HashMap<Long, Pair<String, PostContent>>(ordered.size)

        for (i in ordered.indices) {
            val comment = ordered[i]
            val key = (comment.page.toLong() shl 32) or (comment.position.toLong() and 0xFFFFFFFFL)
            val existing = cachedComments[key]
            val content =
                if (existing != null && existing.first == comment.content) {
                    existing.second
                } else {
                    val decoded = decodeContent(comment.content)
                    warmUpReports(decoded)
                    decoded
                }
            nextCache[key] = comment.content to content
            contentList.add(content)
            pageList.add(comment.page)
        }
        cachedComments = nextCache

        return ThreadSnapshot(
            postId = detail.postId,
            title = detail.title,
            body = body,
            comments = contentList,
            commentPages = pageList,
            firstLoadedPage = detail.firstLoadedPage,
            lastLoadedPage = detail.lastLoadedPage,
            totalPages = detail.totalPages,
            cachedAtMillis = detail.cachedAtMillis,
            collected = detail.collected,
            collectionCount = detail.collectionCount,
            isAwarded = detail.isAwarded,
        )
    }
}

fun CachedThread.toSnapshot(): ThreadSnapshot {
    val ordered = comments.sortedWith(COMMENT_ORDER)
    val contentList = ArrayList<PostContent>(ordered.size)
    val pageList = ArrayList<Int>(ordered.size)
    for (i in ordered.indices) {
        val comment = ordered[i]
        contentList.add(comment.content)
        pageList.add(comment.page)
    }
    return ThreadSnapshot(
        postId = detail.postId,
        title = detail.title,
        body = detail.body,
        comments = contentList,
        commentPages = pageList,
        firstLoadedPage = detail.firstLoadedPage,
        lastLoadedPage = detail.lastLoadedPage,
        totalPages = detail.totalPages,
        cachedAtMillis = detail.cachedAtMillis,
        collected = detail.collected,
        collectionCount = detail.collectionCount,
        isAwarded = detail.isAwarded,
    )
}

@Dao
interface PostDetailDao {
    @Transaction
    @Query("SELECT * FROM post_details WHERE postId = :postId")
    fun observeThread(postId: Long): Flow<CachedThread?>

    @Transaction
    @Query("SELECT * FROM post_details WHERE postId = :postId")
    fun observeRawThread(postId: Long): Flow<RawCachedThread?>

    @Transaction
    @Query("SELECT * FROM post_details WHERE postId = :postId")
    suspend fun findThread(postId: Long): CachedThread?

    @Query("SELECT * FROM post_details WHERE postId = :postId")
    suspend fun findDetail(postId: Long): PostDetailEntity?

    /**
     * Writes one fetched comment page into the thread.
     *
     * Three rules, each of which was a bug waiting to happen:
     *
     * - **A null [body] preserves the stored one.** NodeSeek renders the opening post on page 1
     *   only, so appending page 2 would otherwise blank out the post the user is reading.
     * - **[replacesWindow] decides what survives.** A *refresh* — the first read of a thread, a retry,
     *   or a jump to a page nowhere near the cached ones — makes [page] the whole of the cache. Every
     *   other page goes, because a deleted comment shifts every floor after it up by one and the
     *   pages either side of it now describe content that has moved. An *extend* — the next page as
     *   the reader scrolls, or the previous one as they page back — replaces only itself.
     * - **[PostDetailEntity.firstLoadedPage]..[PostDetailEntity.lastLoadedPage] stays contiguous.**
     *   An extend may only widen the window by adjoining it; a page with a gap between it and the
     *   window is not an extend at all and is stored as a refresh, or the list would read as one
     *   scroll while silently skipping the floors in between.
     */
    @Transaction
    suspend fun saveThreadPage(
        postId: Long,
        title: String,
        body: PostContent?,
        totalPages: Int,
        page: Int,
        comments: List<CommentEntity>,
        nowMillis: Long,
        replacesWindow: Boolean,
        collected: Boolean? = null,
        collectionCount: Int? = null,
        isAwarded: Boolean? = null,
    ) {
        val existing = findDetail(postId)
        val replaces =
            replacesWindow ||
                existing == null ||
                page < existing.firstLoadedPage - 1 ||
                page > existing.lastLoadedPage + 1
        upsertDetail(
            PostDetailEntity(
                postId = postId,
                title = title.ifBlank { existing?.title.orEmpty() },
                body = body ?: existing?.body,
                totalPages = totalPages,
                firstLoadedPage = if (replaces) page else minOf(existing.firstLoadedPage, page),
                lastLoadedPage = if (replaces) page else maxOf(existing.lastLoadedPage, page),
                // Same rule as [body]: a page that said nothing about the collection must not erase
                // what an earlier page did say. Every page observed so far carries these, but the
                // fallback costs nothing and is the difference between a stale star and a missing one.
                collected = collected ?: existing?.collected,
                collectionCount = collectionCount ?: existing?.collectionCount,
                // Same rule again, and here it is the load-bearing one: only page 1 carries the 加精
                // corner, so a scroll into page 2 would otherwise unmark the thread on screen.
                isAwarded = isAwarded ?: existing?.isAwarded,
                cachedAtMillis = nowMillis,
            ),
        )
        if (replaces) deleteAllComments(postId) else deleteCommentPage(postId, page)
        upsertComments(comments)
    }

    /**
     * Applies [transform] to one floor's tallies, in a transaction.
     *
     * Read-modify-write rather than a targeted `UPDATE`: a floor is stored as a serialized
     * [PostContent] blob, so there is no tally column to set and no `commentId` column to match on.
     * The transaction is what keeps two reactions sent in quick succession from each writing back a
     * copy of the row they read, dropping whichever landed first.
     *
     * The opening post is a floor too — it lives on [PostDetailEntity.body] and carries its own
     * `commentId`, so it is checked before the comment rows. A [commentId] matching neither is a
     * no-op: the thread was re-fetched or trimmed while the request was in flight, and the answer we
     * are holding no longer describes anything on screen.
     */
    @Transaction
    suspend fun updateReactions(
        postId: Long,
        commentId: Long,
        transform: (PostReactions?) -> PostReactions,
    ) {
        val detail = findDetail(postId) ?: return
        val body = detail.body
        if (body != null && body.commentId == commentId) {
            upsertDetail(detail.copy(body = body.copy(reactions = transform(body.reactions))))
            return
        }
        val row =
            findCommentsMatchingId(postId, commentId).firstOrNull { it.content.commentId == commentId }
                ?: findComments(postId).firstOrNull { it.content.commentId == commentId }
                ?: return
        upsertComments(
            listOf(row.copy(content = row.content.copy(reactions = transform(row.content.reactions)))),
        )
    }

    /**
     * Writes back a collection toggle the site accepted.
     *
     * A targeted `UPDATE` rather than [updateReactions]' read-modify-write, because collection state
     * lives in its own columns instead of inside a serialized [PostContent]. No row means the thread
     * was trimmed while the request was in flight, and there is nothing left to correct.
     */
    @Query("UPDATE post_details SET collected = :collected, collectionCount = :count WHERE postId = :postId")
    suspend fun updateCollection(
        postId: Long,
        collected: Boolean,
        count: Int?,
    )

    @Query("SELECT * FROM post_comments WHERE postId = :postId")
    suspend fun findComments(postId: Long): List<CommentEntity>

    /**
     * Narrowed lookup for [updateReactions]: filters by serialized `commentId` in SQLite so we
     * deserialize only the matching comment row instead of every cached floor in the thread.
     */
    @Query("SELECT * FROM post_comments WHERE postId = :postId AND content LIKE '%\"commentId\":' || :commentId || '%'")
    suspend fun findCommentsMatchingId(
        postId: Long,
        commentId: Long,
    ): List<CommentEntity>

    /**
     * Raw serialized `PostContent` JSON strings for [postId], bypassing Room's `PostContent`
     * `@TypeConverter` when callers only need a lightweight header field like `floor`.
     */
    @Query("SELECT content FROM post_comments WHERE postId = :postId")
    suspend fun findRawCommentContents(postId: Long): List<String>

    @Upsert
    suspend fun upsertDetail(detail: PostDetailEntity)

    @Upsert
    suspend fun upsertComments(comments: List<CommentEntity>)

    @Query("DELETE FROM post_comments WHERE postId = :postId")
    suspend fun deleteAllComments(postId: Long)

    @Query("DELETE FROM post_comments WHERE postId = :postId AND page = :page")
    suspend fun deleteCommentPage(
        postId: Long,
        page: Int,
    )

    /** Withdraws the freshness claim on every cached thread, keeping the content readable meanwhile. */
    @Query("UPDATE post_details SET cachedAtMillis = 0")
    suspend fun expireAllThreads()

    @Query("DELETE FROM post_details")
    suspend fun clearAllThreads()

    /** Keeps the [keep] most recently read threads and drops the rest, so the cache stays bounded. */
    @Query(
        """
        DELETE FROM post_details
        WHERE postId NOT IN (
            SELECT postId FROM post_details ORDER BY cachedAtMillis DESC LIMIT :keep
        )
        """,
    )
    suspend fun trimTo(keep: Int)
}
