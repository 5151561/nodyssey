package io.github.nodyssey.core.report

import io.github.nodyssey.model.PostContent
import io.github.plaza.core.PlatformLock
import io.github.plaza.core.ansi.AnsiSpan
import io.github.plaza.core.richtext.RichNode

/**
 * Bounded process-wide cache for [QualityReportParser.parse] results.
 *
 * Benchmark reports (HardwareQuality, IPQuality, NetQuality, yabs) can span hundreds of lines of
 * fixed-width text and ANSI runs. Pre-warming this cache on the background thread when thread
 * content is decoded lets `PostRichContent` look up the parsed [QualityReport] in O(1) during
 * composition instead of parsing synchronously on the main thread when a long review scrolls into
 * view. Both positive and negative (non-report code block) outcomes are cached so ordinary code
 * blocks are not re-scanned either.
 */
object QualityReportCache {
    private data class Key(
        val code: String,
        val spans: List<AnsiSpan>,
    )

    private class Entry(val report: QualityReport?)

    private val lock = PlatformLock()
    private val entries = LinkedHashMap<Key, Entry>()

    /**
     * Returns the cached [QualityReport] (or `null` for non-report code blocks), parsing and
     * storing it on a cache miss. Parsing happens outside [lock] so background pre-warming never
     * stalls a main-thread lookup.
     */
    fun getOrParse(
        code: String,
        spans: List<AnsiSpan> = emptyList(),
    ): QualityReport? {
        val key = Key(code, spans)
        val cached =
            lock.withLock {
                entries.remove(key)?.also { entries[key] = it }
            }
        if (cached != null) return cached.report

        val parsed = QualityReportParser.parse(code, spans)
        lock.withLock {
            entries.remove(key)
            entries[key] = Entry(parsed)
            while (entries.size > MAX_ENTRIES) {
                entries.remove(entries.keys.first())
            }
        }
        return parsed
    }

    /** Pre-parses every [RichNode.CodeBlock] reachable from [content] into the cache. */
    fun warmUp(content: PostContent) {
        warmUp(content.nodes)
        warmUp(content.signatureNodes)
    }

    /** Pre-parses every [RichNode.CodeBlock] reachable from [nodes] into the cache. */
    fun warmUp(nodes: List<RichNode>) {
        for (i in nodes.indices) {
            when (val node = nodes[i]) {
                is RichNode.CodeBlock -> getOrParse(node.code, node.spans)

                is RichNode.Quote -> warmUp(node.children)

                is RichNode.ListBlock -> {
                    for (j in node.items.indices) warmUp(node.items[j])
                }

                is RichNode.Tabs -> {
                    for (j in node.tabs.indices) warmUp(node.tabs[j].children)
                }

                is RichNode.Fold -> warmUp(node.children)

                else -> Unit
            }
        }
    }

    /** Clears all cached entries. Intended for tests. */
    fun clear() {
        lock.withLock { entries.clear() }
    }

    private const val MAX_ENTRIES = 128
}
