package io.github.nodyssey.data.local

import io.github.nodyssey.core.report.QualityReportCache
import io.github.nodyssey.model.PostContent
import io.github.nodyssey.model.PostReactions
import io.github.plaza.core.richtext.RichNode
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame

class ThreadSnapshotDecoderTest {
    @AfterTest
    fun tearDown() {
        QualityReportCache.clear()
    }

    private fun sampleContent(
        id: Long,
        text: String,
        upvotes: Int = 0,
    ): PostContent =
        PostContent(
            commentId = id,
            floor = "#$id",
            authorName = "user$id",
            authorUid = id,
            avatarUrl = null,
            isOriginalPoster = id == 0L,
            badges = emptyList(),
            createdAtText = "1分钟前",
            createdAtTitle = null,
            categoryTitle = "技术",
            nodes = listOf(RichNode.CodeBlock(code = text, language = null)),
            reactions = PostReactions(upvoteCount = upvotes),
        )

    private fun rawDetail(
        body: String?,
        collected: Boolean? = false,
        collectionCount: Int? = 1,
        lastLoadedPage: Int = 1,
    ) = RawPostDetailRow(
        postId = 42L,
        title = "thread",
        body = body,
        totalPages = 3,
        firstLoadedPage = 1,
        lastLoadedPage = lastLoadedPage,
        collected = collected,
        collectionCount = collectionCount,
        isAwarded = false,
        cachedAtMillis = 1000L,
    )

    @Test
    fun `reuses decoded body and unchanged comments on collection toggle and reaction update`() {
        var decodeCalls = 0
        var warmUpCalls = 0
        val decoder =
            ThreadSnapshotDecoder(
                decodeContent = { json ->
                    decodeCalls++
                    RichContentJson.format.decodeFromString(json)
                },
                warmUpReports = { warmUpCalls++ },
            )

        val bodyJson = RichContentJson.format.encodeToString(sampleContent(0L, "opening"))
        val c1Json = RichContentJson.format.encodeToString(sampleContent(1L, "first"))
        val c2Json = RichContentJson.format.encodeToString(sampleContent(2L, "second"))

        // Initial emission decodes body + 2 comments.
        val initial =
            requireNotNull(
                decoder.decode(
                    RawCachedThread(
                        detail = rawDetail(body = bodyJson),
                        comments =
                        listOf(
                            RawCommentRow(postId = 42L, page = 1, position = 1, content = c2Json),
                            RawCommentRow(postId = 42L, page = 1, position = 0, content = c1Json),
                        ),
                    ),
                ),
            )
        assertEquals(3, decodeCalls)
        assertEquals(3, warmUpCalls)
        assertEquals(listOf(1L, 2L), initial.comments.map { it.commentId })

        // Toggling collection updates only scalar columns on post_details -> zero JSON decodes.
        val afterCollect =
            requireNotNull(
                decoder.decode(
                    RawCachedThread(
                        detail = rawDetail(body = bodyJson, collected = true, collectionCount = 2),
                        comments =
                        listOf(
                            RawCommentRow(postId = 42L, page = 1, position = 0, content = c1Json),
                            RawCommentRow(postId = 42L, page = 1, position = 1, content = c2Json),
                        ),
                    ),
                ),
            )
        assertEquals(3, decodeCalls)
        assertEquals(3, warmUpCalls)
        assertSame(initial.body, afterCollect.body)
        assertSame(initial.comments[0], afterCollect.comments[0])
        assertSame(initial.comments[1], afterCollect.comments[1])

        // Reacting to comment #2 re-decodes ONLY comment #2; body and comment #1 keep identity.
        val c2UpdatedJson = RichContentJson.format.encodeToString(sampleContent(2L, "second", upvotes = 1))
        val afterReact =
            requireNotNull(
                decoder.decode(
                    RawCachedThread(
                        detail = rawDetail(body = bodyJson, collected = true, collectionCount = 2),
                        comments =
                        listOf(
                            RawCommentRow(postId = 42L, page = 1, position = 0, content = c1Json),
                            RawCommentRow(postId = 42L, page = 1, position = 1, content = c2UpdatedJson),
                        ),
                    ),
                ),
            )
        assertEquals(4, decodeCalls)
        assertEquals(4, warmUpCalls)
        assertSame(initial.body, afterReact.body)
        assertSame(initial.comments[0], afterReact.comments[0])
        assertNotSame(initial.comments[1], afterReact.comments[1])
        assertEquals(1, afterReact.comments[1].reactions?.upvoteCount)

        // Appending page 2 decodes ONLY the new comment on page 2.
        val c3Json = RichContentJson.format.encodeToString(sampleContent(3L, "page2"))
        val afterAppend =
            requireNotNull(
                decoder.decode(
                    RawCachedThread(
                        detail = rawDetail(body = bodyJson, collected = true, collectionCount = 2, lastLoadedPage = 2),
                        comments =
                        listOf(
                            RawCommentRow(postId = 42L, page = 1, position = 0, content = c1Json),
                            RawCommentRow(postId = 42L, page = 1, position = 1, content = c2UpdatedJson),
                            RawCommentRow(postId = 42L, page = 2, position = 0, content = c3Json),
                        ),
                    ),
                ),
            )
        assertEquals(5, decodeCalls)
        assertEquals(listOf(1, 1, 2), afterAppend.commentPages)
        assertSame(afterReact.comments[1], afterAppend.comments[1])

        // Null emission clears the decoder cache cleanly.
        assertNull(decoder.decode(null))
        val afterReload =
            decoder.decode(
                RawCachedThread(
                    detail = rawDetail(body = bodyJson),
                    comments = listOf(RawCommentRow(postId = 42L, page = 1, position = 0, content = c1Json)),
                ),
            )
        assertNotNull(afterReload)
        assertEquals(7, decodeCalls)
    }

    @Test
    fun `QualityReportCache warmUp populates cache for nested report blocks`() {
        val sampleReport =
            """
            ++++++++++++++++++++++++++++++++++++++++
            硬件质量报告：TestHost
            报告时间：2026-01-01 00:00:00  脚本版本：v1.0
            ++++++++++++++++++++++++++++++++++++++++
            一、基本信息
            系统：Ubuntu 24.04
            ========================================
            """.trimIndent()

        val content =
            sampleContent(0L, "plain").copy(
                nodes =
                listOf(
                    RichNode.Fold(
                        title = "报告",
                        children = listOf(RichNode.CodeBlock(code = sampleReport, language = null)),
                    ),
                ),
            )

        QualityReportCache.warmUp(content)
        val first = QualityReportCache.getOrParse(sampleReport)
        val second = QualityReportCache.getOrParse(sampleReport)
        assertNotNull(first)
        assertSame(first, second)
        assertEquals("硬件质量报告", first.title)
    }
}
