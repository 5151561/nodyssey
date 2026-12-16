package io.github.nodyssey.core.html

import com.fleeksoft.ksoup.nodes.Element
import io.github.nodyssey.core.NodeSeekSite
import io.github.nodyssey.model.PostContent
import io.github.nodyssey.model.PostDetail
import io.github.plaza.core.net.SiteError
import io.github.plaza.core.net.SiteException

/** Scrapes a post page (`/post-703863-1`): the opening post plus one page of comments. */
object PostDetailParser {

    fun parse(html: String, postId: Long, page: Int, validatePage: Boolean = false): PostDetail {
        // The counts, this account's own marks and the block flags come from the page's `__config__`
        // blob, keyed by the same `data-comment-id` the markup carries. Read directly from the raw
        // HTML before parsing the sliced main body so `<script id="temp-script">` outside
        // `#nsk-body-left` is still captured without paying for full-document DOM construction.
        val config = PostConfigParser.parse(html)
        val document = SiteHtml.parseMainBody(html)

        var titleLink: Element? = null
        var titleFallback: Element? = null
        var bodyItem: Element? = null
        val commentItems = ArrayList<Element>(NodeSeekSite.COMMENTS_PER_PAGE)
        var pager: Element? = null
        var hasAwardCorner = false

        fun walkTitle(el: Element) {
            when (el.tagName()) {
                "a" -> if (titleLink == null && el.hasClass("post-title-link")) titleLink = el
                "h1" -> if (titleFallback == null) titleFallback = el
            }
            for (child in el.children()) {
                walkTitle(child)
            }
        }

        fun walkDocument(el: Element, inPostWrapper: Boolean) {
            val tag = el.tagName()
            when (tag) {
                "article" -> if (el.hasClass("post-content")) return

                "div" -> {
                    if (el.hasClass("signature")) return
                    if (titleLink == null && el.hasClass("post-title")) {
                        walkTitle(el)
                    }
                    if (inPostWrapper && !hasAwardCorner && el.hasClass("award-corner")) {
                        hasAwardCorner = true
                    }
                    if (bodyItem == null && el.hasClass("nsk-post")) {
                        for (child in el.children()) {
                            if (child.tagName() == "div" && child.hasClass("content-item")) {
                                bodyItem = child
                                break
                            }
                        }
                    }
                    if (pager == null && el.hasClass("nsk-pager")) {
                        pager = el
                    }
                    val nowInWrapper = inPostWrapper || el.hasClass("nsk-post-wrapper")
                    for (child in el.children()) {
                        walkDocument(child, nowInWrapper)
                    }
                    return
                }

                "ul" -> if (el.hasClass("comments")) {
                    for (child in el.children()) {
                        if (child.tagName() == "li" && child.hasClass("content-item")) {
                            commentItems.add(child)
                        }
                    }
                    return
                }
            }
            for (child in el.children()) {
                walkDocument(child, inPostWrapper)
            }
        }

        walkDocument(document, inPostWrapper = false)

        if (validatePage) {
            val linkedId = NodeSeekSite.parsePostRoute(titleLink?.attr("href"))?.postId
            if ((linkedId != null && linkedId != postId) ||
                (page == 1 && bodyItem == null) ||
                (page > 1 && commentItems.isEmpty())
            ) {
                throw SiteException(SiteError.Unparsable)
            }
        }
        val title = titleLink?.text()?.trim()
            ?: titleFallback?.text()?.trim()
            ?: ""

        // Null rather than a blank placeholder: page 2 onwards has no opening post, and the cache
        // must not mistake "not on this page" for "the author wrote nothing".
        val body = bodyItem?.let { parseContent(it, isBody = true, config = config) }
        val comments = commentItems.map { parseContent(it, isBody = false, config = config) }

        var totalPages = 1
        var hasNextPage = false
        pager?.let { pagerEl ->
            // The href, not the text: the last-page shortcut on a long thread renders as "..37", which
            // `toIntOrNull` rejected — the total then crept up page by page as the user scrolled.
            fun walkPager(el: Element) {
                val tag = el.tagName()
                if ((tag == "a" || tag == "span") && el.hasClass("pager-pos")) {
                    val p =
                        NodeSeekSite.parsePostRoute(el.attr("href"))?.page
                            ?: digitsToIntOrNull(el.text())
                    if (validatePage && el.hasClass(Selectors.CURRENT_PAGE_CLASS) && p != null && p != page) {
                        throw SiteException(SiteError.Unparsable)
                    }
                    if (p != null && p > totalPages) totalPages = p
                }
                if (!hasNextPage && tag == "a" && el.hasClass("pager-next") && el.hasAttr("href")) {
                    hasNextPage = true
                }
                for (child in el.children()) {
                    walkPager(child)
                }
            }
            walkPager(pagerEl)
        }

        return PostDetail(
            postId = postId,
            title = title,
            body = body,
            comments = comments,
            page = page,
            totalPages = maxOf(totalPages, page),
            hasNextPage = hasNextPage,
            collected = config.collected,
            collectionCount = config.collectionCount,
            // Only a page that carried the opening post can answer this: the corner is drawn over
            // the wrapper the body lives in, and a later page renders that wrapper without it.
            isAwarded = if (body != null) hasAwardCorner else null,
        )
    }

    /**
     * Matches the `edited Xmin ago` marker next to the floor time. Anchored to the start so that a
     * comment merely containing the word cannot trip it — the search is already scoped to the
     * header strip, this narrows it to the marker itself.
     */
    private val EDITED_MARKER = Regex("""^(edited\b|已编辑)""", RegexOption.IGNORE_CASE)

    /** What can sit between the marker word and its time: `edited: 5min ago`, `已编辑 · 5min ago`. */
    private val MARKER_SEPARATORS = charArrayOf(' ', '\t', ':', '：', '·', '-', ',', '，')

    private fun parseContent(
        element: Element,
        isBody: Boolean,
        config: PostConfig,
    ): PostContent {
        val commentId = element.attr("data-comment-id").toLongOrNull()

        var avatarImg: Element? = null
        var authorLink: Element? = null
        var hasPosterBadge = false
        val badges = LinkedHashSet<String>(4)
        var createdAt: Element? = null
        var contentInfo: Element? = null
        var categoryLink: Element? = null
        var floorLink: Element? = null
        var hasHotBadge = false
        var articleEl: Element? = null
        var signatureEl: Element? = null

        fun walkContent(
            el: Element,
            inAvatarWrapper: Boolean,
            inAuthorInfo: Boolean,
            inDateCreated: Boolean,
            inCategory: Boolean,
            inFloorWrapper: Boolean,
        ) {
            val tag = el.tagName()
            when (tag) {
                "article" -> if (el.hasClass("post-content")) {
                    if (articleEl == null) articleEl = el
                    // Never descend into the article body when scanning floor metadata.
                    return
                }

                "div" -> {
                    if (el.hasClass("signature")) {
                        if (signatureEl == null) signatureEl = el
                        // Never descend into the signature body when scanning floor metadata.
                        return
                    }
                    if (contentInfo == null && el.hasClass("content-info")) {
                        contentInfo = el
                    }
                }

                "img" -> if (inAvatarWrapper && avatarImg == null) {
                    avatarImg = el
                    return
                }

                "a" -> {
                    if (authorLink == null && el.hasClass("author-name")) authorLink = el
                    if (inCategory && categoryLink == null) categoryLink = el
                    if (floorLink == null && el.hasClass("floor-link")) floorLink = el
                }

                "time" -> if (inDateCreated && createdAt == null) {
                    createdAt = el
                }
            }

            if (inAuthorInfo) {
                if (!hasPosterBadge && el.hasClass("is-poster")) hasPosterBadge = true
                if (el.hasClass("nsk-badge") || el.hasClass("role-tag")) {
                    val text = el.text().trim()
                    if (text.isNotEmpty()) badges.add(text)
                }
            }
            if (inFloorWrapper && !hasHotBadge && el.hasClass("hot-badge")) {
                hasHotBadge = true
            }

            val nextAvatar = inAvatarWrapper || (tag == "div" && el.hasClass("avatar-wrapper"))
            val nextAuthorInfo = inAuthorInfo || (tag == "div" && el.hasClass("author-info"))
            val nextDateCreated = inDateCreated || (tag == "span" && el.hasClass("date-created"))
            val nextCategory = inCategory || (tag == "span" && el.hasClass("content-category"))
            val nextFloorWrapper = inFloorWrapper || (tag == "div" && el.hasClass("floor-link-wrapper"))

            for (child in el.children()) {
                walkContent(
                    el = child,
                    inAvatarWrapper = nextAvatar,
                    inAuthorInfo = nextAuthorInfo,
                    inDateCreated = nextDateCreated,
                    inCategory = nextCategory,
                    inFloorWrapper = nextFloorWrapper,
                )
            }
        }

        for (child in element.children()) {
            walkContent(
                el = child,
                inAvatarWrapper = false,
                inAuthorInfo = false,
                inDateCreated = false,
                inCategory = false,
                inFloorWrapper = false,
            )
        }

        // The blob's own `time.editedDate*` first: it carries the moment, where the markup marker
        // carries only whatever the site chose to print next to it. The marker stays as the fallback
        // for a page whose blob we could not read.
        val edited = commentId?.let(config.editedTimes::get)
            ?: contentInfo?.let(::findEditedMarker)

        return PostContent(
            commentId = commentId,
            floor = floorLink?.text()?.trim()?.ifBlank { null },
            authorName = authorLink?.text()?.trim().orEmpty(),
            authorUid = NodeSeekSite.parseUid(authorLink?.attr("href")),
            avatarUrl = NodeSeekSite.absoluteUrl(avatarImg?.attr("src")),
            // The opening post carries the 楼主 badge; comments only carry it when the OP replies.
            isOriginalPoster = isBody || hasPosterBadge,
            badges = if (badges.isEmpty()) emptyList() else badges.toList(),
            createdAtText = createdAt?.text()?.trim()?.ifBlank { null },
            createdAtTitle = createdAt?.attr("title")?.ifBlank { null },
            categoryTitle = categoryLink?.text()?.trim()?.ifBlank { null },
            nodes = RichContentParser.parse(articleEl),
            isEdited = edited != null,
            editedAtText = edited?.relative,
            editedAtTitle = edited?.absolute,
            signatureNodes = RichContentParser.parse(signatureEl),
            reactions = commentId?.let(config.reactions::get),
            // Either source will do, and they answer for different pages: the blob covers a floor the
            // markup renders unmarked, the class covers a page whose blob we could not read.
            isBlocked =
            element.hasClass(Selectors.BLOCKED_COMMENT_CLASS) ||
                commentId in config.blockedCommentIds,
            // Blob only. The markup says nothing about who is reading it, and a floor whose id we
            // could not read is one we could not address an edit to either.
            isMine = commentId != null && commentId in config.ownCommentIds,
            // Either source will do: NodeSeek renders an empty `.hot-badge` beside the floor link
            // and also sets `comments[].hot` in `__config__`. Comments only — the opening post is
            // never a hot reply.
            isHot =
            !isBody && (
                hasHotBadge ||
                    commentId in config.hotCommentIds
                ),
        )
    }

    /**
     * By marker text rather than by class: the marker's own class has not been captured from a
     * device yet, so this checks every element in the header strip — plus the strip's bare text,
     * in case the marker is not wrapped at all — and takes whatever starts like the marker.
     */
    private fun findEditedMarker(contentInfo: Element): FloorEditTime? {
        // Walk elements directly without allocating `select("*")` + intermediate lists on every
        // unedited comment floor.
        matchEditedMarker(contentInfo.ownText())?.let { return it }
        val stack = ArrayDeque<Element>()
        val children = contentInfo.children()
        for (i in children.size - 1 downTo 0) {
            stack.addLast(children[i])
        }
        while (stack.isNotEmpty()) {
            val current = stack.removeLast()
            matchEditedMarker(current.ownText())?.let { return it }
            val nested = current.children()
            for (i in nested.size - 1 downTo 0) {
                stack.addLast(nested[i])
            }
        }
        return null
    }

    private fun matchEditedMarker(ownText: String): FloorEditTime? {
        val marker = ownText.trim()
        if (marker.isEmpty() || !EDITED_MARKER.containsMatchIn(marker)) return null
        // "edited 5min ago" → "5min ago"; a bare 已编辑 leaves nothing, which is the null the
        // marker renders without a time. The absolute stamp is the blob's alone — the
        // marker's markup has never been captured, so nothing here may claim to hold it.
        return FloorEditTime(
            relative = EDITED_MARKER.replaceFirst(marker, "").trim(*MARKER_SEPARATORS).ifBlank { null },
            absolute = null,
        )
    }

    private fun digitsToIntOrNull(text: String): Int? {
        var value = 0L
        var hasDigit = false
        for (i in 0 until text.length) {
            val ch = text[i]
            if (ch in '0'..'9') {
                hasDigit = true
                value = value * 10L + (ch - '0')
                if (value > Int.MAX_VALUE) return null
            }
        }
        return if (hasDigit) value.toInt() else null
    }
}
