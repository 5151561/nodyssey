package io.github.nodyssey.core.html

import com.fleeksoft.ksoup.nodes.Element
import io.github.nodyssey.core.NodeSeekSite
import io.github.nodyssey.model.PostListPage
import io.github.nodyssey.model.PostSummary
import io.github.plaza.core.net.SiteError
import io.github.plaza.core.net.SiteException

/** Scrapes a topic list page (`/`, `/page-2`, `/categories/tech/page-3`). */
object PostListParser {

    fun parse(html: String, page: Int): PostListPage = parseList(html, page, validate = false, search = false)

    fun parsePage(html: String, page: Int, search: Boolean = false): PostListPage =
        parseList(html, page, validate = true, search = search)

    private fun parseList(html: String, page: Int, validate: Boolean, search: Boolean): PostListPage {
        val document = SiteHtml.parseMainBody(html)
        val posts = ArrayList<PostSummary>(50)
        var foundList = false
        var foundItems = false
        var hasNextPage = false
        var maxPage = 0

        fun walkPage(element: Element, inPagination: Boolean) {
            val tag = element.tagName()
            when (tag) {
                "ul" -> if (element.hasClass("post-list")) {
                    foundList = true
                    if (element.children().isNotEmpty()) foundItems = true
                    for (child in element.children()) {
                        if (child.tagName() == "li" && child.hasClass("post-list-item")) {
                            parseItem(child)?.let(posts::add)
                        }
                    }
                    return
                }

                "a" -> {
                    if (!hasNextPage && element.hasClass("pager-next") && element.hasAttr("href")) {
                        hasNextPage = true
                    }
                }
            }
            val nowInPagination = inPagination || element.attr("aria-label") == "pagination"
            if (nowInPagination && element.hasClass("pager-pos")) {
                // The last position renders as "..100" — an ellipsis span glued to the number — so
                // only the digits are read; a position with none (a bare "…") is skipped.
                val num = digitsToIntOrNull(element.text())
                if (validate && element.hasClass(Selectors.CURRENT_PAGE_CLASS) && num != null && num != page) {
                    throw SiteException(SiteError.Unparsable)
                }
                if (num != null && num > maxPage) maxPage = num
            }
            for (child in element.children()) {
                walkPage(child, nowInPagination)
            }
        }

        walkPage(document, inPagination = false)
        if (validate && posts.isEmpty()) {
            val emptySearch = search && html.contains(Selectors.EMPTY_SEARCH)
            if (foundItems || (!foundList && !emptySearch)) throw SiteException(SiteError.Unparsable)
        }
        return PostListPage(
            posts = posts,
            page = page,
            // The pager renders `pager-next` as a disabled <span> on the last page, so
            // requiring an <a href> is what tells us whether more pages exist.
            hasNextPage = hasNextPage,
            totalPages = if (maxPage > page) maxPage else page,
        )
    }

    private fun parseItem(item: Element): PostSummary? {
        var titleLink: Element? = null
        var authorLink: Element? = null
        var avatarImg: Element? = null
        var categoryLink: Element? = null
        var viewsEl: Element? = null
        var commentsEl: Element? = null
        var lastActiveEl: Element? = null
        var lastCommenterEl: Element? = null
        var lockIcon: Element? = null
        var isPinned = false
        var isAwarded = false
        var isReadOnly = false

        fun walkTitle(el: Element, directChild: Boolean) {
            when (el.tagName()) {
                "a" -> {
                    if (directChild && titleLink == null && el.hasAttr("href")) {
                        titleLink = el
                    }
                    if (!isAwarded && el.attr("href") == "/award") {
                        isAwarded = true
                    }
                }

                "use" -> {
                    when (el.attr("href")) {
                        "#pin" -> isPinned = true
                        "#lock" -> if (lockIcon == null) lockIcon = el
                    }
                }

                "span" -> {
                    if (!isReadOnly && el.ownText().trim() == "只读") {
                        isReadOnly = true
                    }
                }
            }
            for (child in el.children()) {
                walkTitle(child, directChild = false)
            }
        }

        fun walkItem(el: Element, inPostInfo: Boolean) {
            when (el.tagName()) {
                "div" -> {
                    if (el.hasClass("post-title")) {
                        for (child in el.children()) {
                            walkTitle(child, directChild = true)
                        }
                        return
                    }
                    val nowInPostInfo = inPostInfo || el.hasClass("post-info")
                    for (child in el.children()) {
                        walkItem(child, nowInPostInfo)
                    }
                    return
                }

                "img" -> {
                    if (avatarImg == null &&
                        (el.hasClass("avatar-normal") || el.attr("src").contains("/avatar/"))
                    ) {
                        avatarImg = el
                    }
                    return
                }

                "span" -> {
                    when {
                        authorLink == null && el.hasClass("info-author") -> {
                            authorLink = findFirstAnchorWithHref(el)
                            return
                        }

                        viewsEl == null && el.hasClass("info-views") -> {
                            viewsEl = findFirstTag(el, "span")
                            return
                        }

                        commentsEl == null && el.hasClass("info-comments-count") -> {
                            commentsEl = findFirstTag(el, "span")
                            return
                        }

                        lastCommenterEl == null && el.hasClass("info-last-commenter") -> {
                            lastCommenterEl = findFirstTag(el, "a")
                            return
                        }
                    }
                }

                "a" -> {
                    if (lastActiveEl == null && el.hasClass("info-last-comment-time")) {
                        lastActiveEl = findFirstTag(el, "time")
                    }
                    if (categoryLink == null &&
                        (el.hasClass("post-category") || (inPostInfo && el.attr("href").contains("/categories/")))
                    ) {
                        categoryLink = el
                    }
                }
            }
            for (child in el.children()) {
                walkItem(child, inPostInfo)
            }
        }

        for (child in item.children()) {
            walkItem(child, inPostInfo = false)
        }

        val resolvedTitleLink = titleLink ?: return null
        val route = NodeSeekSite.parsePostRoute(resolvedTitleLink.attr("href")) ?: return null

        return PostSummary(
            postId = route.postId,
            title = resolvedTitleLink.text().trim(),
            authorName = authorLink?.text()?.trim().orEmpty(),
            authorUid = NodeSeekSite.parseUid(authorLink?.attr("href")),
            avatarUrl = NodeSeekSite.absoluteUrl(avatarImg?.attr("src")),
            categoryTitle = categoryLink?.text()?.trim()?.ifBlank { null },
            categorySlug = categoryLink?.attr("href")?.substringAfterLast('/')?.ifBlank { null },
            viewCount = viewsEl?.text()?.toCountOrNull(),
            commentCount = commentsEl?.text()?.toCountOrNull(),
            lastActiveText = lastActiveEl?.text()?.trim()?.ifBlank { null },
            lastActiveTitle = lastActiveEl?.attr("title")?.ifBlank { null },
            lastCommenterName = lastCommenterEl?.text()?.trim()?.ifBlank { null },
            isPinned = isPinned,
            isAwarded = isAwarded,
            // The site ships the row and hides it in CSS (`.blocked-post{display:none}`), so the
            // class is the only thing that says "this account blocked the author".
            isBlocked = item.hasClass(Selectors.BLOCKED_POST_CLASS),
            // 公告行的红框「只读」与锁图标语义相同；只有真实锁图标携带等级。
            isLocked = lockIcon != null || isReadOnly,
            lockLevel = lockIcon?.let(::parseLockLevel),
        )
    }

    private fun findFirstTag(root: Element, tagName: String): Element? {
        for (child in root.children()) {
            if (child.tagName() == tagName) return child
            findFirstTag(child, tagName)?.let { return it }
        }
        return null
    }

    private fun findFirstAnchorWithHref(root: Element): Element? {
        for (child in root.children()) {
            if (child.tagName() == "a" && child.hasAttr("href")) return child
            findFirstAnchorWithHref(child)?.let { return it }
        }
        return null
    }

    /**
     * The level required to read a locked post is the bare text node right after the lock icon:
     * `<span …><svg><use href="#lock"></use></svg>1</span>`.
     */
    private fun parseLockLevel(lockIcon: Element): Int? {
        var parent = lockIcon.parent()
        while (parent != null) {
            if (parent.tagName() == "span") {
                return digitsToIntOrNull(parent.ownText())
            }
            parent = parent.parent()
        }
        return null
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

    /** Counts render as plain integers today but tolerate `1.2k`-style shorthand. */
    private fun String.toCountOrNull(): Int? {
        val cleaned = trim().replace(",", "")
        cleaned.toIntOrNull()?.let { return it }
        val multiplier = when (cleaned.lastOrNull()?.lowercaseChar()) {
            'k' -> 1_000
            'm' -> 1_000_000
            else -> return null
        }
        val value = cleaned.dropLast(1).toDoubleOrNull() ?: return null
        return (value * multiplier).toInt()
    }
}
