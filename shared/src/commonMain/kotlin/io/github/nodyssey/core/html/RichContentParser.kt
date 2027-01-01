package io.github.nodyssey.core.html

import com.fleeksoft.ksoup.nodes.Element
import com.fleeksoft.ksoup.nodes.Node
import com.fleeksoft.ksoup.nodes.TextNode
import io.github.nodyssey.core.NodeSeekSite
import io.github.nodyssey.core.StardustReceiveMarkup
import io.github.plaza.core.ansi.AnsiDecoder
import io.github.plaza.core.richtext.InlineNode
import io.github.plaza.core.richtext.InlineStyle
import io.github.plaza.core.richtext.RichNode

/**
 * Turns the HTML inside `article.post-content` into a block/inline tree the Compose renderer can
 * draw natively. NodeSeek renders Markdown server-side, so the tag vocabulary is small and stable:
 * paragraphs, images, links, code, quotes, lists and tables.
 */
object RichContentParser {

    /** NodeSeek's built-in emoji are `<img class="sticker">` and must stay inline with the text. */
    private const val STICKER_CLASS = "sticker"

    /**
     * The site's own tab extension, which the review board uses for benchmark reports.
     *
     * The titles and the bodies are siblings rather than nested — the site's stylesheet pairs each
     * title with the body that immediately follows it — so the grouping only exists if the parser
     * reconstructs it.
     */
    private const val MAGIC_TABS_CLASS = "nsk-magic-tabs"
    private const val TAB_TITLE_CLASS = "nsk-magic-tab-title"
    private const val TAB_BODY_CLASS = "nsk-magic-tab-body"

    /**
     * `internal` because the parameter is a Ksoup type, and Ksoup is an `implementation` dependency
     * of this module: it never reaches a consumer's compile classpath, so a public signature naming
     * one would be a method nobody outside `:shared` could resolve the arguments for. What leaves
     * this module is the domain model, which is the same rule the build file states for return types.
     */
    internal fun parse(article: Element?): List<RichNode> {
        if (article == null) return emptyList()
        return parseBlocks(article.childNodes())
    }

    private fun parseBlocks(nodes: List<Node>): List<RichNode> {
        val blocks = mutableListOf<RichNode>()
        // Inline content that appears directly between block tags still needs a paragraph to live in.
        val looseInlines = mutableListOf<InlineNode>()

        fun flushLoose() {
            if (looseInlines.isEmpty()) return
            val trimmed = finishInlines(looseInlines)
            // `finishInlines` returns its input by reference when nothing needed trimming or folding,
            // so snapshot before clearing the reusable buffer.
            if (trimmed.isNotEmpty()) {
                blocks += RichNode.Paragraph(if (trimmed === looseInlines) trimmed.toList() else trimmed)
            }
            looseInlines.clear()
        }

        for (node in nodes) {
            when (node) {
                is TextNode -> {
                    val text = node.text()
                    if (text.isNotBlank()) looseInlines += InlineNode.Text(text)
                }

                is Element -> {
                    val parsedBlocks = parseBlockElement(node)
                    if (parsedBlocks != null) {
                        flushLoose()
                        blocks += parsedBlocks
                    } else {
                        parseInlineNode(node, DEFAULT_INLINE_STYLE, looseInlines)
                    }
                }
            }
        }
        flushLoose()
        return blocks
    }

    /** Returns null when the element is inline and should be folded into the surrounding paragraph. */
    private fun parseBlockElement(element: Element): List<RichNode>? = when (element.tagName()) {
        "p" -> paragraphBlocks(element)

        "h1", "h2", "h3", "h4", "h5", "h6" -> headingBlocks(element)

        "pre" -> listOf(codeBlock(element))

        "blockquote" -> listOf(RichNode.Quote(parseBlocks(element.childNodes())))

        "ul" -> listOf(listBlock(element, ordered = false))

        "ol" -> listOf(listBlock(element, ordered = true))

        "hr" -> listOf(RichNode.Divider)

        "table" -> listOf(table(element))

        "details" -> listOf(fold(element))

        "div" ->
            when {
                element.hasClass("quote") -> listOf(RichNode.Quote(parseBlocks(element.childNodes())))
                element.hasClass(MAGIC_TABS_CLASS) -> magicTabs(element)
                else -> paragraphBlocks(element)
            }

        "img" -> if (isSticker(element)) null else listOf(blockImage(element))

        // An app marker that was not wrapped in a paragraph — the markdown renderer usually wraps it,
        // but a body that is nothing but the marker leaves it hanging directly off the article.
        "a" -> element.appMarker()?.let(::listOf)

        else -> null
    }

    /**
     * Ordinary images are blocks even when the site's generated HTML leaves them inside a text
     * paragraph. Only NodeSeek's own stickers participate in the inline text layout.
     *
     * Splitting here also preserves text on both sides of an image instead of forcing every image
     * through [InlineNode.Sticker]'s 20sp placeholder.
     */
    private fun paragraphBlocks(element: Element): List<RichNode> =
        inlineRuns(element, RichNode::Paragraph)

    /**
     * A heading splits the same way a paragraph does.
     *
     * Posts written with raw HTML hang a screenshot off the heading it belongs to —
     * `<h3><strong>标题</strong><br><img></h3>` in post-348342, twice — and a heading that kept its
     * image inline drew it as a blue `image` link instead of the picture, which is the one thing the
     * line was there to show.
     */
    private fun headingBlocks(element: Element): List<RichNode> {
        val level = element.tagName().substring(1).toIntOrNull() ?: 3
        return inlineRuns(element) { RichNode.Heading(level = level, inlines = it) }
    }

    /**
     * The element's children as alternating runs of inline content and the blocks — images, app
     * markers — that have to stand on their own. [run] wraps each inline run in the block the
     * element itself is.
     */
    private fun inlineRuns(element: Element, run: (List<InlineNode>) -> RichNode): List<RichNode> {
        val blocks = mutableListOf<RichNode>()
        val inlineNodes = mutableListOf<Node>()

        fun flushInlineNodes() {
            if (inlineNodes.isEmpty()) return
            val inlines = finishInlines(parseInlines(inlineNodes))
            if (inlines.isNotEmpty()) blocks += run(inlines)
            inlineNodes.clear()
        }

        for (child in element.childNodes()) {
            // Checked before the image, because an app marker is an anchor and `blockImageElement`
            // accepts `<a><img></a>` — an unlucky marker containing an image would be read as one.
            val marker = child.appMarker()
            val image = if (marker == null) child.blockImageElement() else null
            when {
                marker != null -> {
                    flushInlineNodes()
                    blocks += marker
                }

                image != null -> {
                    flushInlineNodes()
                    blocks += blockImage(image)
                }

                else -> inlineNodes += child
            }
        }
        flushInlineNodes()
        return blocks
    }

    /**
     * Splits `nsapp://stardust-receive?member_id=52425&…` into its kind and its query.
     *
     * The site's own, character for character. A regex rather than URI parsing: `nsapp://` is not a
     * scheme any URI parser handles usefully. Note `\S+` — a marker whose query contains whitespace
     * is not one the web would mount either, and neither half may be empty.
     */
    private val APP_MARKER_URI = Regex("""^nsapp://([-a-z0-9]+)\?(\S+)$""")

    /** Matches the id in `nsapp://vote?id=2871`. */
    private val VOTE_ID = Regex("""\bid=(\d+)""")

    /** The `vote` in `nsapp://vote?id=2871`, beside [StardustReceiveMarkup.KIND]. */
    private const val VOTE_KIND = "vote"

    private val DEFAULT_INLINE_STYLE = InlineStyle()

    /**
     * The block this node's `nsapp://` marker stands for, or null when it is not one we draw.
     *
     * Null covers three different things on purpose, because the site treats them alike: not a
     * marker at all, a marker of a kind we do not know (a newer widget, say), and a 收款码 whose
     * numbers do not parse. All three stay ordinary inline content, which is what the web shows.
     */
    private fun Node.appMarker(): RichNode? {
        val element = this as? Element ?: return null
        val anchor =
            if (element.tagName() == "a") {
                if (!element.hasAttr(Selectors.APP_MARKER_ATTR)) return null
                element
            } else {
                if (element.childNodeSize() == 0) return null
                findAppMarkerAnchor(element)
            }
        val href = anchor?.attr(Selectors.APP_MARKER_ATTR) ?: return null
        if (!href.startsWith(Selectors.APP_MARKER_SCHEME)) return null
        val (kind, query) = APP_MARKER_URI.find(href)?.destructured ?: return null
        return when (kind) {
            VOTE_KIND -> VOTE_ID.find(query)?.groupValues?.get(1)?.toLongOrNull()?.let(RichNode::VotePlaceholder)
            StardustReceiveMarkup.KIND -> StardustReceiveMarkup.parse(query)
            else -> null
        }
    }

    private fun findAppMarkerAnchor(root: Element): Element? {
        for (child in root.children()) {
            if (child.tagName() == "a" &&
                child.hasAttr(Selectors.APP_MARKER_ATTR) &&
                child.attr(Selectors.APP_MARKER_ATTR).startsWith(Selectors.APP_MARKER_SCHEME)
            ) {
                return child
            }
            if (child.childNodeSize() > 0) {
                findAppMarkerAnchor(child)?.let { return it }
            }
        }
        return null
    }

    /** Accepts both a bare image and the common `<a><img></a>` image-link markup. */
    private fun Node.blockImageElement(): Element? {
        val element = this as? Element ?: return null
        if (element.tagName() == "img") return element.takeUnless(::isSticker)
        if (element.childNodeSize() == 0) return null
        // Single-pass check equivalent to `element.text().isBlank() && element.select("img").singleOrNull()`
        // without allocating StringBuilders or compiling CSS selectors on every inline element.
        var foundImg: Element? = null
        var aborted = false

        fun walk(el: Element) {
            for (child in el.childNodes()) {
                if (aborted) return
                when (child) {
                    is TextNode -> {
                        if (child.text().isNotBlank()) {
                            aborted = true
                            return
                        }
                    }

                    is Element -> {
                        if (child.tagName() == "img") {
                            if (foundImg != null) {
                                aborted = true
                                return
                            }
                            foundImg = child
                        } else if (child.childNodeSize() > 0) {
                            walk(child)
                        }
                    }
                }
            }
        }

        walk(element)
        if (aborted) return null
        return foundImg?.takeUnless(::isSticker)
    }

    private fun blockImage(element: Element): RichNode {
        val url = NodeSeekSite.absoluteUrl(element.attr("src")).orEmpty()
        return RichNode.BlockImage(url = url, alt = element.attr("alt").ifBlank { null })
    }

    /**
     * Splits a `nsk-magic-tabs` group back into titled tabs.
     *
     * Anything that is neither a title nor a body joins the tab being built — the site's own
     * stylesheet writes off such children as an authoring mistake, and dropping them here would
     * lose post content over one.
     */
    private fun magicTabs(element: Element): List<RichNode> {
        val tabs = mutableListOf<RichNode.Tabs.Tab>()
        // Content before the first title belongs to no tab, and is kept ahead of the group.
        val orphans = mutableListOf<Node>()
        var title: String? = null
        val body = mutableListOf<Node>()

        fun flush() {
            val pending = title ?: return
            tabs += RichNode.Tabs.Tab(title = pending, children = parseBlocks(body.toList()))
            title = null
            body.clear()
        }

        for (child in element.children()) {
            when {
                child.hasClass(TAB_TITLE_CLASS) -> {
                    flush()
                    title = child.text().trim()
                }

                // `add`/`addAll` rather than `+=`: an `Element` is itself iterable, so `+=` reads as
                // "append its children" to the compiler.
                child.hasClass(TAB_BODY_CLASS) -> body.addAll(child.childNodes())

                title == null -> orphans.add(child)

                else -> body.add(child)
            }
        }
        flush()

        // A group whose titles the site renamed is still a group of content; falling back to the
        // old flattening beats rendering an empty tab strip.
        if (tabs.isEmpty()) return paragraphBlocks(element)
        return parseBlocks(orphans) + RichNode.Tabs(tabs)
    }

    /**
     * `<details><summary>标题</summary>…</details>` — what the editor's 折叠 button writes.
     *
     * The summary is lifted out of the children rather than parsed alongside them: it is the label
     * of the block, and left where it stands it renders as an ordinary paragraph sitting above the
     * content it is supposed to be hiding.
     *
     * The body goes through [parseBlocks] like any other container, which is what keeps a tab group
     * or a code block inside a fold from being flattened along with it — post 876332 is two folds
     * with a `nsk-magic-tabs` group in each.
     */
    private fun fold(element: Element): RichNode {
        val summary = element.children().firstOrNull { it.tagName() == "summary" }
        return RichNode.Fold(
            title = summary?.text()?.trim().orEmpty(),
            children = parseBlocks(element.childNodes().filterNot { it === summary }),
            open = element.hasAttr("open"),
        )
    }

    private fun codeBlock(element: Element): RichNode {
        val code = findFirstTag(element, "code")
        val language = code?.classNames()
            ?.firstOrNull { it.startsWith("language-") }
            ?.removePrefix("language-")
        // Read through [AnsiParser] rather than `wholeText()`: the escapes NodeSeek encodes as empty
        // elements are invisible to it, which leaves their parameters behind as literal `[36m`.
        val decoded = AnsiDecoder.decode(AnsiParser.sourceOf(code ?: element))
        return RichNode.CodeBlock(
            code = decoded.text,
            language = language,
            spans = decoded.spans,
            columns = decoded.columns,
        )
    }

    private fun listBlock(element: Element, ordered: Boolean): RichNode {
        val items = element.children()
            .filter { it.tagName() == "li" }
            .map { parseBlocks(it.childNodes()) }
        return RichNode.ListBlock(ordered = ordered, items = items)
    }

    /**
     * Cells keep their inline content rather than collapsing to `text()`.
     *
     * A table cell is where a 拼车 post files its NodeQuality links — a whole column of
     * `<a href="/jump?to=…">点击查看 NQ</a>` — and reading the cell as a string is what turned every
     * one of them into prose the reader could see but not follow.
     */
    private fun table(element: Element): RichNode {
        val rows = ArrayList<List<List<InlineNode>>>()
        collectTableRows(element, rows)
        return RichNode.Table(rows)
    }

    private fun collectTableRows(root: Element, out: MutableList<List<List<InlineNode>>>) {
        for (child in root.children()) {
            if (child.tagName() == "tr") {
                val rowCells = ArrayList<List<InlineNode>>()
                collectTableCells(child, rowCells)
                if (rowCells.isNotEmpty()) out.add(rowCells)
            }
            if (child.childNodeSize() > 0) {
                collectTableRows(child, out)
            }
        }
    }

    private fun collectTableCells(root: Element, out: MutableList<List<InlineNode>>) {
        for (child in root.children()) {
            val tag = child.tagName()
            if (tag == "th" || tag == "td") {
                out.add(finishInlines(parseInlines(child.childNodes())))
            }
            if (child.childNodeSize() > 0) {
                collectTableCells(child, out)
            }
        }
    }

    private fun findFirstTag(root: Element, tagName: String): Element? {
        for (child in root.children()) {
            if (child.tagName() == tagName) return child
            if (child.childNodeSize() > 0) {
                findFirstTag(child, tagName)?.let { return it }
            }
        }
        return null
    }

    // --- Inline -------------------------------------------------------------

    private fun parseInlines(
        nodes: List<Node>,
        style: InlineStyle = DEFAULT_INLINE_STYLE,
    ): List<InlineNode> {
        val result = ArrayList<InlineNode>(nodes.size)
        for (node in nodes) {
            parseInlineNode(node, style, result)
        }
        return result
    }

    private fun parseInlineNode(
        node: Node,
        style: InlineStyle,
        result: MutableList<InlineNode>,
    ) {
        when (node) {
            is TextNode -> {
                val text = node.text()
                if (text.isNotEmpty()) result += InlineNode.Text(text, style)
            }

            is Element -> when (node.tagName()) {
                "br" -> result += InlineNode.LineBreak

                "strong", "b" -> {
                    val boldStyle = style.copy(bold = true)
                    for (child in node.childNodes()) parseInlineNode(child, boldStyle, result)
                }

                "em", "i" -> {
                    val italicStyle = style.copy(italic = true)
                    for (child in node.childNodes()) parseInlineNode(child, italicStyle, result)
                }

                "del", "s", "strike" -> {
                    val strikeStyle = style.copy(strikethrough = true)
                    for (child in node.childNodes()) parseInlineNode(child, strikeStyle, result)
                }

                "code" -> result += InlineNode.Text(node.wholeText(), style.copy(code = true))

                /*
                 * An app marker that reached the inline flow anyway — wrapped in `<strong>`, say,
                 * so neither block path caught it. Dropped rather than linked: its `href` is
                 * `javascript://void(0)` and its text is the raw `nsapp://vote?id=2871`, which is
                 * exactly the broken rendering this parser exists to stop.
                 */
                "a" -> if (node.appMarker() == null) appendLink(node, style, result)

                // Ordinary images stay in the tree too — a table cell has no block to promote
                // them into, and dropping them here is how a post whose screenshots sat in a
                // 2×2 layout table lost all four.
                "img" ->
                    NodeSeekSite.absoluteUrl(node.attr("src"))?.let {
                        val alt = node.attr("alt").ifBlank { null }
                        result +=
                            if (isSticker(node)) {
                                InlineNode.Sticker(it, alt)
                            } else {
                                InlineNode.Image(it, alt)
                            }
                    }

                "video" -> parseVideoSticker(node)?.let(result::add)

                else -> {
                    for (child in node.childNodes()) parseInlineNode(child, style, result)
                }
            }
        }
    }

    private fun appendLink(
        element: Element,
        style: InlineStyle,
        result: MutableList<InlineNode>,
    ) {
        val url = NodeSeekSite.absoluteUrl(element.attr("href"))
        val text = element.text()
        // An anchor wrapping only an image should still render as the image.
        if (text.isBlank()) {
            for (child in element.childNodes()) parseInlineNode(child, style, result)
            return
        }
        result +=
            if (url == null) {
                InlineNode.Text(text, style)
            } else {
                InlineNode.Link(text = text, url = url, style = style)
            }
    }

    private fun isSticker(element: Element): Boolean =
        element.hasClass(STICKER_CLASS) || NodeSeekSite.isStickerUrl(element.attr("src"))

    /**
     * NodeSeek renders its animated Fluent stickers (`:emoji00:`..`:emoji48:`) as
     * `<video class="sticker"><source src="/static/image/sticker/emoji/00.webm">...</video>`.
     * Prefer the `.webm` source so Android can play it through `WebmStickerDecoder`; fall back to
     * the companion `.png` still when only a non-WebM source (such as `.mov`) is present.
     */
    private fun parseVideoSticker(element: Element): InlineNode.Sticker? {
        val sources =
            element.children().filter { it.tagName() == "source" && it.hasAttr("src") }
        val rawSrc =
            element.attr("src").ifBlank {
                sources.firstOrNull { isWebmSource(it) }?.attr("src")
                    ?: sources.firstOrNull()?.attr("src").orEmpty()
            }
        if (rawSrc.isBlank()) return null
        if (!element.hasClass(STICKER_CLASS) && !NodeSeekSite.isStickerUrl(rawSrc)) return null
        val url = NodeSeekSite.absoluteUrl(rawSrc) ?: return null
        val resolvedUrl =
            if (isWebmUrl(url)) {
                url
            } else {
                NodeSeekSite.stickerStillUrl(url)
            }
        val alt = element.attr("alt").ifBlank { null }
        return InlineNode.Sticker(resolvedUrl, alt)
    }

    private fun isWebmSource(source: Element): Boolean =
        source.attr("type").contains("webm", ignoreCase = true) || isWebmUrl(source.attr("src"))

    private fun isWebmUrl(url: String): Boolean {
        val pathEnd = url.indexOfAny(charArrayOf('?', '#')).let { if (it < 0) url.length else it }
        return url.substring(0, pathEnd).endsWith(".webm", ignoreCase = true)
    }

    /** Everything a finished run of inline content needs: trimmed, with quote references folded. */
    private fun finishInlines(inlines: List<InlineNode>): List<InlineNode> =
        foldQuoteRefs(dropSpaceAfterBreaks(trimInlines(inlines)))

    /**
     * Drops the space a source newline leaves at the head of a line.
     *
     * The site writes its hard breaks as `<br>` followed by a real newline, and jsoup folds that
     * newline into a leading space on the text after it. A browser never draws that space —
     * collapsible whitespace at the start of a line box is thrown away — so keeping it indented
     * every line after a `<br>` by a space the web does not show. Measured against the site on
     * post-584268, whose opening paragraph carries three of them.
     */
    private fun dropSpaceAfterBreaks(inlines: List<InlineNode>): List<InlineNode> {
        if (inlines.none { it is InlineNode.LineBreak }) return inlines
        val result = ArrayList<InlineNode>(inlines.size)
        var atLineStart = false
        for (node in inlines) {
            when {
                node is InlineNode.LineBreak -> {
                    atLineStart = true
                    result += node
                }

                !atLineStart -> result += node

                node is InlineNode.Text -> {
                    val trimmed = node.text.trimStart()
                    // An all-whitespace node leaves the line still unstarted, so the next one is
                    // trimmed too: `<br>` followed by a newline and then an indent is one head.
                    if (trimmed.isEmpty()) continue
                    atLineStart = false
                    result += node.copy(text = trimmed)
                }

                else -> {
                    atLineStart = false
                    result += node
                }
            }
        }
        return result
    }

    private fun isFloorLabel(text: String): Boolean {
        if (text.length < 2 || text[0] != '#') return false
        for (i in 1 until text.length) {
            if (text[i] !in '0'..'9') return false
        }
        return true
    }

    /**
     * Folds NodeSeek's two-anchor quote reference (`<a>@name</a> <a>#3</a>`) into one node.
     *
     * Left alone it renders as two consecutive blue links, which is both ugly at the head of almost
     * every reply and wrong — tapping either one would leave for the web view rather than scrolling
     * to the floor being answered.
     */
    private fun foldQuoteRefs(inlines: List<InlineNode>): List<InlineNode> {
        if (inlines.size < 2 || inlines.none { it is InlineNode.Link && it.text.startsWith("@") }) return inlines

        val result = ArrayList<InlineNode>(inlines.size)
        var index = 0
        while (index < inlines.size) {
            val mention = inlines[index] as? InlineNode.Link
            if (mention != null && mention.text.startsWith("@")) {
                // The site puts a single space between the two anchors; anything else is not a pair.
                var next = index + 1
                if ((inlines.getOrNull(next) as? InlineNode.Text)?.text?.isBlank() == true) next++

                val floor = inlines.getOrNull(next) as? InlineNode.Link
                val floorText = floor?.text?.trim()
                if (floor != null && floorText != null && isFloorLabel(floorText)) {
                    result +=
                        InlineNode.QuoteRef(
                            name = mention.text.removePrefix("@"),
                            floor = floorText,
                            url = floor.url,
                        )
                    index = next + 1
                    continue
                }
            }
            result += inlines[index]
            index++
        }
        return result
    }

    /** Drops leading/trailing whitespace-only text so paragraphs do not start with a blank line. */
    private fun trimInlines(inlines: List<InlineNode>): List<InlineNode> {
        var start = 0
        var end = inlines.size
        while (start < end && isBlank(inlines[start])) start++
        while (end > start && isBlank(inlines[end - 1])) end--
        if (start == 0 && end == inlines.size) return inlines
        if (start >= end) return emptyList()
        return inlines.subList(start, end).toList()
    }

    private fun isBlank(node: InlineNode): Boolean =
        (node is InlineNode.Text && node.text.isBlank()) || node is InlineNode.LineBreak
}
