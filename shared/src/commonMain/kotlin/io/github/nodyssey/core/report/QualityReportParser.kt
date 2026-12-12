package io.github.nodyssey.core.report

import io.github.plaza.core.TerminalColumns
import io.github.plaza.core.ansi.AnsiSpan

/**
 * Reads a [QualityReport] back out of the fixed-width text a Check.Place script drew.
 *
 * The layout is regular enough to take apart: a banner between two rules, numbered sections, and
 * inside them `标签：值` rows padded into columns. What varies is everything else — the scripts are
 * versioned, sections come and go with the hardware, and the column counts differ per report — so
 * every step here degrades rather than fails. An unrecognised line becomes a [QualityReport.Block.Note]
 * and text that is not a report at all returns null, which is the renderer's signal to keep showing
 * the terminal block instead.
 */
object QualityReportParser {

    /**
     * The banner and footer rules, each one repeated character.
     *
     * Which character depends on the script rather than on the position: HardwareQuality opens with
     * `++++`, IPQuality with `####`, NetQuality with `****`, and all three close with `====`.
     */
    private val RULE = Regex("""^([*+#=])\1{7,}$""")

    /** `一、操作系统信息`. The numeral is a position in the report, not part of the name. */
    private val SECTION = Regex("""^[一二三四五六七八九十百]+、(.+)$""")

    /**
     * `Basic System Information:` over `---------`, which is how yabs opens a section.
     *
     * NodeQuality's own header block is yabs output, so an older report — or the 基本信息 tab of one
     * — is this shape rather than the numbered one. The underline is what distinguishes a heading
     * from an ordinary row that happens to end in a colon.
     */
    private val SECTION_UNDERLINE = Regex("""^-{3,}$""")

    private val TITLE = Regex("""^(\S*报告)：(.*)$""")
    private val META = Regex("""报告时间：(.+?)\s{2,}脚本版本：(\S+)""")

    /** Falls back to naming the report after the project that produced it. */
    private val PROJECT = Regex("""github\.com/[\w.-]+/([\w.-]+)""")

    /** The xykt scripts write labels with a full-width colon, which values never contain. */
    private const val COLON = '：'

    /**
     * yabs writes `Uptime     : 4 days`, padding the label out to a fixed width.
     *
     * The colon has to be followed by a space for this to be a label at all — otherwise the `:` in
     * `https://` would cut every row holding a URL in half.
     */
    private val ASCII_LABEL = Regex("""^([^:]{1,40}?)\s*: (.*)$""")

    /** yabs' tables are pipe-delimited, with a row of dashes under the header. */
    private const val PIPE = '|'
    private val TABLE_SEPARATOR = Regex("""^[-\s|]+$""")

    /** Connectors in the weighted-score row: `总分 = CPU + 内存 + 硬盘` is arithmetic, not data. */
    private val CONNECTORS = setOf("=", "+", "-")

    /** The Fio row's own column separator. */
    private const val COLUMN_BREAK = "||"

    /** xykt marks with `✔`/`✘`; yabs with `✔`/`❌`. */
    private val PASS_MARKS = charArrayOf('✔', '✅')
    private val FAIL_MARKS = charArrayOf('✘', '❌')
    private val MARKS = PASS_MARKS + FAIL_MARKS

    /**
     * 邮局连通性 writes its verdicts as one unspaced run: `+Gmail+Outlook-QQ+MailRU`.
     *
     * It carries the same yes/no meaning as a `✔`/`✘` row and reads as one word without this.
     */
    private val SIGNED_RUN = Regex("""^([+-][^+-]+){3,}$""")

    /** ANSI palette indices the scripts colour their verdicts with; 8 above each is its bright half. */
    private const val ANSI_RED = 1
    private const val ANSI_GREEN = 2
    private const val ANSI_YELLOW = 3
    private const val ANSI_BRIGHT = 8

    /** Black and white, the two the palette has that say nothing on their own. */
    private val CHIP_INKS = setOf(0, 7)

    /** A table needs at least this many rows under one header before it is worth calling a table. */
    private const val MIN_TABLE_ROWS = 2

    /** ...and each of those rows at least this many cells, or it is just a value with spaces in it. */
    private const val MIN_TABLE_CELLS = 3

    fun parse(
        code: String,
        spans: List<AnsiSpan> = emptyList(),
    ): QualityReport? {
        val lines = code.lines()
        val offsets = lineOffsets(lines)

        val rules = lines.indices.filter { RULE.matches(lines[it].trim()) }
        if (rules.size < 2) return null

        val banner = lines.subList(rules.first() + 1, rules[1])
        val meta = banner.firstNotNullOfOrNull { META.find(it) }
        val title = banner.firstNotNullOfOrNull { TITLE.find(it.trim()) }
        // NodeQuality's own banner names no report — it is the wrapper, and the four reports it runs
        // are the tabs. Its timestamp and version line is what says this is a report at all, and the
        // project link is the only name available.
        val project = banner.firstNotNullOfOrNull { PROJECT.find(it) }?.groupValues?.get(1)
        if (title == null && (meta == null || project == null)) return null

        // The closing rule is a different character from the banner's, and only present once the
        // script finished; a truncated report simply has no footnotes.
        val closing = rules.lastOrNull()?.takeIf { it > rules[1] } ?: lines.size

        return QualityReport(
            title = title?.groupValues?.get(1) ?: project.orEmpty(),
            target = title?.groupValues?.get(2)?.trim()?.ifBlank { null },
            generatedAt = meta?.groupValues?.get(1)?.trim(),
            scriptVersion = meta?.groupValues?.get(2),
            sections =
            sections(
                lines = lines,
                offsets = offsets,
                from = rules[1] + 1,
                until = closing,
                colours = Colours(code, spans),
            ),
            footnotes =
            lines
                .drop(closing + 1)
                .map { it.trim() }
                .filter { it.isNotBlank() },
        )
    }

    // --- Sections -----------------------------------------------------------

    private fun sections(
        lines: List<String>,
        offsets: List<Int>,
        from: Int,
        until: Int,
        colours: Colours,
    ): List<QualityReport.Section> {
        val sections = mutableListOf<QualityReport.Section>()
        var title: String? = null
        var rows = mutableListOf<RawRow>()

        fun flush() {
            val pending = title ?: return
            sections += QualityReport.Section(pending, blocks(rows, colours))
            rows = mutableListOf()
        }

        for (index in from until minOf(until, lines.size)) {
            val line = lines[index]
            if (line.isBlank()) continue

            val section = SECTION.find(line.trim())
            if (section != null) {
                flush()
                title = section.groupValues[1].trim()
                continue
            }
            // The yabs shape: a heading is a line with a rule of dashes drawn under it.
            if (SECTION_UNDERLINE.matches(lines.getOrNull(index + 1)?.trim().orEmpty())) {
                flush()
                title = line.trim().removeSuffix(":")
                continue
            }
            if (SECTION_UNDERLINE.matches(line.trim())) continue
            // Content ahead of the first section header has nowhere to go but its own section.
            if (title == null) title = ""

            // A pipe-delimited row is indented too — fio centres the rule under its header — and it
            // belongs to the table rather than to the row above.
            val indented = line.first().isWhitespace() && !line.contains(PIPE)
            val previous = rows.lastOrNull()
            if (indented && previous != null) {
                // A value too long for one line is continued indented under it, and belongs to the
                // row above rather than to a row of its own. It is kept as a row so that it keeps its
                // offset, which is what its own colour is found by.
                previous.continuations += RawRow(label = "", line = line, valueFrom = 0, lineOffset = offsets[index])
                continue
            }
            rows += rawRow(line, offsets[index])
        }
        flush()
        return sections
    }

    private data class RawRow(
        val label: String,
        val line: String,
        /** Where the value starts within [line]; the label and its colon sit before it. */
        val valueFrom: Int,
        /** Offset of [line] within the whole report, so cells can be found in the ANSI spans. */
        val lineOffset: Int,
        /** The indented lines the value ran on to, each one a row of its own so it keeps its offset. */
        val continuations: MutableList<RawRow> = mutableListOf(),
    ) {
        val value: String get() = line.substring(valueFrom)

        /** The value's place in the whole report, which is the range its colours are looked up in. */
        val valueFromInReport: Int get() = lineOffset + valueFrom
        val valueUntilInReport: Int get() = lineOffset + line.length
    }

    private fun rawRow(line: String, offset: Int): RawRow {
        val colon = line.indexOf(COLON)
        if (colon >= 0) {
            return RawRow(
                label = line.take(colon).trim(),
                line = line,
                valueFrom = colon + 1,
                lineOffset = offset,
            )
        }

        // A pipe-delimited row is a table row, and its first cell is the label rather than a
        // heading — leaving it to the ASCII rule below would cut it at a colon inside a cell.
        if (line.none { it == PIPE }) {
            ASCII_LABEL.find(line)?.let { match ->
                return RawRow(
                    label = match.groupValues[1].trim(),
                    line = line,
                    // Derived from the length rather than read off `match.groups[2]!!.range`,
                    // which is not in the common stdlib: `MatchGroup` carries a `range` on every
                    // platform this compiles for and none in the metadata compilation, so that
                    // spelling built for android, jvm and both Apple targets while
                    // `compileCommonMainKotlinMetadata` failed. The regex is anchored at both ends,
                    // so group 2 runs to the end of the line and its start is the line's length
                    // minus its own.
                    valueFrom = line.length - match.groupValues[2].length,
                    lineOffset = offset,
                )
            }
        }

        // A line with no label at all is kept whole, so it can survive as a note.
        return RawRow(label = "", line = line, valueFrom = 0, lineOffset = offset)
    }

    // --- Blocks -------------------------------------------------------------

    private fun blocks(
        rows: List<RawRow>,
        colours: Colours,
    ): List<QualityReport.Block> {
        val blocks = mutableListOf<QualityReport.Block>()
        var index = 0

        while (index < rows.size) {
            val row = rows[index]

            val piped = pipeTableAt(rows, index, colours)
            if (piped != null) {
                blocks += piped.block
                index = piped.next
                continue
            }

            // The dashes under a header, and the empty row fio puts between its two tables, are
            // drawings that belong to a table already read.
            if (TABLE_SEPARATOR.matches(row.line)) {
                index++
                continue
            }

            if (row.label.isEmpty()) {
                // Left padding is kept. A line with no label is one the parser could not take apart,
                // and for those the terminal's own alignment is the only structure left — NetQuality
                // draws its latency bars this way.
                blocks += QualityReport.Block.Note(row.line.trimEnd())
                index++
                continue
            }

            if (row.value.any { it in MARKS }) {
                blocks += badges(row, colours)
                index++
                continue
            }

            val signed = collapseSpaces(row.value)
            if (SIGNED_RUN.matches(signed)) {
                blocks += QualityReport.Block.Badges(label = row.label, items = signedBadges(signed))
                index++
                continue
            }

            val table = tableAt(rows, index, colours)
            if (table != null) {
                blocks += table.block
                index = table.next
                continue
            }

            blocks += QualityReport.Block.Field(
                label = row.label,
                // Reflowing is the point: the padding held a terminal column that no longer exists.
                values =
                (listOf(row) + row.continuations)
                    .map {
                        QualityReport.Value(
                            text = collapseSpaces(it.value),
                            tone = colours.toneAt(it.valueFromInReport, it.valueUntilInReport),
                        )
                    }.filter { it.text.isNotBlank() },
            )
            index++
        }
        return blocks
    }

    private fun badges(row: RawRow, colours: Colours): QualityReport.Block.Badges {
        val items =
            cellsOf(row.line, row.valueFrom, row.lineOffset).flatMap { it.splitOnMarks() }.map { cell ->
                val marker = cell.text.firstOrNull()
                // The glyph says whether the feature is present; the colour says whether that is good
                // news. They disagree on 超开指标, where a working balloon reclaim is a warning.
                // A row of marks is chips by construction, so its fills are read whatever ink the
                // script put on them — xykt colours the ground and leaves the glyph's own colour be.
                val tone = colours.toneAt(cell.fromInReport, cell.untilInReport, filled = true)
                QualityReport.Badge(
                    text = cell.text.drop(1).trim().trim('/').trim(),
                    tone =
                    when {
                        tone != QualityReport.Tone.Neutral -> tone
                        marker != null && marker in PASS_MARKS -> QualityReport.Tone.Good
                        else -> QualityReport.Tone.Bad
                    },
                )
            }
        return QualityReport.Block.Badges(label = row.label, items = items.filter { it.text.isNotEmpty() })
    }

    /**
     * Cuts a cell at every mark inside it.
     *
     * yabs writes two verdicts into one field — `IPv4/IPv6  : ✔ Online / ❌ Offline` — where xykt
     * would have padded them apart. Splitting at the marks reads both shapes.
     */
    private fun Cell.splitOnMarks(): List<Cell> {
        val cuts = text.indices.filter { text[it] in MARKS }
        if (cuts.size < 2) return listOf(this)
        return cuts.mapIndexed { position, start ->
            val end = cuts.getOrElse(position + 1) { text.length }
            Cell(
                text = text.substring(start, end).trimEnd(),
                from = from + start,
                until = from + end,
                columnFrom = columnFrom,
                columnUntil = columnUntil,
                lineOffset = lineOffset,
            )
        }
    }

    private val SIGNED_BADGE_TOKEN = Regex("""[+-][^+-]+""")

    private fun signedBadges(value: String): List<QualityReport.Badge> =
        SIGNED_BADGE_TOKEN.findAll(value).map { match ->
            QualityReport.Badge(
                text = match.value.drop(1).trim(),
                tone = if (match.value.first() == '+') QualityReport.Tone.Good else QualityReport.Tone.Bad,
            )
        }.toList()

    // --- Colour -------------------------------------------------------------

    /**
     * The report's text together with the colour runs over it, which only mean anything as a pair.
     *
     * These scripts colour for two different reasons and the card must only follow one of them. A
     * verdict is a colour *about* the value — a red 高风险, a green 解锁 — and that is what belongs
     * on the card. The rest is drawing: HardwareQuality writes its fio and ATTO throughputs onto
     * coloured bars, so a slow disk and a fast one differ in how much of the row is filled, not in
     * what the colour means. Reading those as verdicts would paint a page of ordinary numbers red.
     */
    private class Colours(private val text: String, private val spans: List<AnsiSpan>) {
        private val hasAnyBg: Boolean = spans.any { it.bg != null }

        // `AnsiDecoder` emits non-overlapping spans ordered by `start`; verify once so callers
        // passing synthetic spans in arbitrary order still fall back safely.
        private val isSortedNonOverlapping: Boolean = run {
            var prevEnd = 0
            for (i in spans.indices) {
                val s = spans[i]
                if (s.start < prevEnd) return@run false
                prevEnd = s.end
            }
            true
        }

        /** First span index with `span.end > from` when [isSortedNonOverlapping] holds. */
        private fun firstSpanAfter(from: Int): Int {
            var lo = 0
            var hi = spans.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (spans[mid].end <= from) lo = mid + 1 else hi = mid
            }
            return lo
        }

        /**
         * What the escape sequences over `[from, until)` were saying about that text.
         */
        fun toneAt(from: Int, until: Int, filled: Boolean = false): QualityReport.Tone {
            if (from >= until || spans.isEmpty()) return QualityReport.Tone.Neutral
            val startIdx: Int
            val endIdx: Int
            if (isSortedNonOverlapping) {
                startIdx = firstSpanAfter(from)
                if (startIdx >= spans.size || spans[startIdx].start >= until) return QualityReport.Tone.Neutral
                var e = startIdx + 1
                while (e < spans.size && spans[e].start < until) e++
                endIdx = e
            } else {
                startIdx = 0
                endIdx = spans.size
            }

            var singleFill: QualityReport.Tone? = null
            var multipleFills = false
            for (i in startIdx until endIdx) {
                val span = spans[i]
                if (!isSortedNonOverlapping && (span.start >= until || span.end <= from)) continue
                if (span.bold) {
                    toneOf(span.fg)?.let { return it }
                }
                if (!multipleFills && (filled || span.fg.isChipInk())) {
                    val fill = toneOf(span.bg)
                    if (fill != null) {
                        if (singleFill == null) {
                            singleFill = fill
                        } else if (singleFill != fill) {
                            multipleFills = true
                        }
                    }
                }
            }
            if (multipleFills) return QualityReport.Tone.Neutral
            if (singleFill != null) return singleFill

            if (drawsBars(from, until)) return QualityReport.Tone.Neutral
            var targetInk: String? = null
            for (i in startIdx until endIdx) {
                val span = spans[i]
                if (!isSortedNonOverlapping && (span.start >= until || span.end <= from)) continue
                val tone = toneOf(span.fg)
                if (tone != null && tone != QualityReport.Tone.Good) {
                    val wanted = targetInk ?: inkOf(from, until).also { targetInk = it }
                    if (inkOf(span.start, span.end) == wanted) return tone
                }
            }
            return QualityReport.Tone.Neutral
        }

        /** Whether the row this range sits on fills anything, which makes it a drawing. */
        private fun drawsBars(from: Int, until: Int): Boolean {
            if (!hasAnyBg) return false
            val start = if (from > 0) text.lastIndexOf('\n', from - 1) + 1 else 0
            val end = text.indexOf('\n', until).let { if (it >= 0) it else text.length }
            if (isSortedNonOverlapping) {
                var i = firstSpanAfter(start)
                while (i < spans.size && spans[i].start < end) {
                    if (spans[i].bg != null) return true
                    i++
                }
                return false
            }
            return spans.any { it.bg != null && it.start < end && it.end > start }
        }

        /** What a run actually put on screen, so that a run and a value can be compared as text. */
        private fun inkOf(from: Int, until: Int): String {
            val start = from.coerceIn(0, text.length)
            return text.substring(start, until.coerceIn(start, text.length)).trim()
        }

        /** A palette index, bright half folded onto the plain one — the two mean the same here. */
        private fun toneOf(colour: Int?): QualityReport.Tone? = when (colour?.rem(ANSI_BRIGHT)) {
            ANSI_RED -> QualityReport.Tone.Bad
            ANSI_GREEN -> QualityReport.Tone.Good
            ANSI_YELLOW -> QualityReport.Tone.Warn
            else -> null
        }

        /** Black or white: the ink a script picks when it means the colour behind it to be a label. */
        private fun Int?.isChipInk(): Boolean = this != null && this.rem(ANSI_BRIGHT) in CHIP_INKS
    }

    // --- Tables -------------------------------------------------------------

    private class Table(val block: QualityReport.Block.Table, val next: Int)

    /**
     * yabs' own table: pipes for columns and a row of dashes under the header.
     *
     * Read before the padded kind because these rows are aligned *and* pipe-separated, and splitting
     * them on their padding would give a different — wrong — number of columns.
     */
    private fun pipeTableAt(rows: List<RawRow>, index: Int, colours: Colours): Table? {
        if (!rows[index].line.contains(PIPE)) return null
        // The separator is the whole test. xykt writes `3|低风险` and `IOPS||RND4K/Q32` with pipes
        // too, and neither draws a rule under its header.
        if (!TABLE_SEPARATOR.matches(rows.getOrNull(index + 1)?.line.orEmpty())) return null

        var end = index + 2
        while (end < rows.size) {
            val line = rows[end].line
            if (!line.contains(PIPE)) break
            // fio prints two block-size tables into one section, parted by a row of empty cells.
            // That row ends this table; the next header's own rule opens the following one.
            if (TABLE_SEPARATOR.matches(line)) break
            end++
        }
        if (end <= index + 2) return null

        val columns = pipeCells(rows[index])
        if (columns.size < 2) return null

        return Table(
            block =
            QualityReport.Block.Table(
                // The first column names the row rather than a column, and becomes the label.
                columns = columns.drop(1).map { it.text },
                rows =
                rows.subList(index + 2, end).map { row ->
                    val cells = pipeCells(row)
                    QualityReport.Row(
                        label = cells.first().text,
                        cells = cells.drop(1).map { it.value(colours) },
                    )
                },
            ),
            next = end,
        )
    }

    /**
     * Reads [index] as a table header if enough rows beneath it share its shape.
     *
     * The header is the row whose cells name the columns — 数据库, 库, 服务商, 项目 — but which of
     * those it is differs per script, so it is found by shape rather than by name.
     */
    private fun tableAt(rows: List<RawRow>, index: Int, colours: Colours): Table? {
        var end = index + 1
        val bodyCells = mutableListOf<List<Cell>>()
        var widest = 0
        while (end < rows.size) {
            val candidate = rows[end]
            if (isBadgeRow(candidate)) break
            val cells = dataCells(candidate)
            if (cells.size < MIN_TABLE_CELLS) break
            bodyCells += cells
            if (cells.size > widest) widest = cells.size
            end++
        }
        if (bodyCells.size < MIN_TABLE_ROWS) return null

        val columns = headerCells(rows[index], widest)
        if (columns.size < MIN_TABLE_CELLS) return null

        return Table(
            block =
            QualityReport.Block.Table(
                columns = columns.map { tightenCjk(it.text) },
                rows =
                List(bodyCells.size) { i ->
                    val row = rows[index + 1 + i]
                    QualityReport.Row(row.label, align(bodyCells[i], columns, colours))
                },
            ),
            next = end,
        )
    }

    private fun isBadgeRow(row: RawRow): Boolean = row.value.any { it in MARKS }

    private fun dataCells(row: RawRow): List<Cell> =
        cellsOf(row.line, row.valueFrom, row.lineOffset)
            .flatMap { it.splitOnColumnBreak() }
            .filter { it.text !in CONNECTORS }

    /**
     * The header's own cells, re-split on single spaces when the padded split came up short.
     *
     * 风险因子 separates its eight database names by one space each while its data rows use four, so
     * the same rule cannot read both; 项目 conversely writes `总 分` with a space inside one cell and
     * must not be re-split. Which applies is decided by whether the counts already agree.
     */
    private fun headerCells(header: RawRow, widest: Int): List<Cell> {
        val padded = cellsOf(header.line, header.valueFrom, header.lineOffset).flatMap { it.splitOnColumnBreak() }
        if (padded.size >= widest) return padded

        val resplit = padded.flatMap { it.splitOnSingleSpaces() }
        return if (resplit.size == widest) resplit else padded
    }

    /**
     * Puts each cell under a column.
     *
     * Index order is right whenever the counts agree. When a row is short — 公司类型 has nothing to
     * say about AbuseIPDB — the gap need not be at the end, so those fall back to the column the
     * cell physically sits under, which is the alignment the report was written in.
     */
    private fun align(
        cells: List<Cell>,
        columns: List<Cell>,
        colours: Colours,
    ): List<QualityReport.Value> {
        if (cells.size == columns.size) return cells.map { it.value(colours) }

        val result = MutableList(columns.size) { QualityReport.Value("") }
        for (cell in cells) {
            var bestCol = -1
            var bestOverlap = 0
            for (c in columns.indices) {
                val ov = overlap(cell, columns[c])
                if (ov > bestOverlap) {
                    bestOverlap = ov
                    bestCol = c
                }
            }
            if (bestCol >= 0 && result[bestCol].text.isEmpty()) {
                result[bestCol] = cell.value(colours)
            }
        }
        return result
    }

    /** Cells and columns only line up in terminal cells, never in characters — CJK is two wide. */
    private fun overlap(cell: Cell, column: Cell): Int =
        (minOf(cell.columnUntil, column.columnUntil) - maxOf(cell.columnFrom, column.columnFrom)).coerceAtLeast(0)

    // --- Cells --------------------------------------------------------------

    private class Cell(
        val text: String,
        val from: Int,
        val until: Int,
        val columnFrom: Int,
        val columnUntil: Int,
        /** Offset of the line this was cut out of, which turns [from] into a place in the report. */
        val lineOffset: Int,
    ) {
        val fromInReport: Int get() = lineOffset + from
        val untilInReport: Int get() = lineOffset + until
    }

    private fun Cell.value(colours: Colours): QualityReport.Value =
        QualityReport.Value(text = text, tone = colours.toneAt(fromInReport, untilInReport))

    /**
     * Splits a padded line into cells.
     *
     * Two spaces separate columns and one space does not, which is the rule the scripts pad to:
     * `总 分` and `0.80, 0.36` are single values that happen to contain a space.
     */
    private fun cellsOf(line: String, from: Int, lineOffset: Int): List<Cell> {
        val cells = mutableListOf<Cell>()
        val len = line.length
        var index = from
        var colIndex = 0
        var col = 0
        while (index < len) {
            while (index < len && line[index] == ' ') index++
            if (index >= len) break

            var scan = index
            var lastInk = index
            while (scan < len) {
                if (line[scan] == ' ') {
                    if (scan + 1 >= len || line[scan + 1] == ' ') break
                } else {
                    lastInk = scan
                }
                scan++
            }
            val until = lastInk + 1
            col = TerminalColumns.advanceColumn(line, colIndex, index, col)
            val colFrom = col
            col = TerminalColumns.advanceColumn(line, index, until, col)
            val colUntil = col
            colIndex = until
            cells += Cell(
                text = line.substring(index, until),
                from = index,
                until = until,
                columnFrom = colFrom,
                columnUntil = colUntil,
                lineOffset = lineOffset,
            )
            index = scan
        }
        return cells
    }

    /** yabs' own cells, cut at the pipes it draws its columns with. */
    private fun pipeCells(row: RawRow): List<Cell> {
        val line = row.line
        val len = line.length
        val cells = mutableListOf<Cell>()
        var start = 0
        var colIndex = 0
        var col = 0
        while (start <= len) {
            val pipe = line.indexOf(PIPE, start).let { if (it >= 0) it else len }
            var from = start
            var until = pipe
            while (from < until && line[from].isWhitespace()) from++
            while (until > from && line[until - 1].isWhitespace()) until--
            col = TerminalColumns.advanceColumn(line, colIndex, from, col)
            val colFrom = col
            col = TerminalColumns.advanceColumn(line, from, until, col)
            val colUntil = col
            colIndex = until
            cells += Cell(
                text = line.substring(from, until),
                from = from,
                until = until,
                columnFrom = colFrom,
                columnUntil = colUntil,
                lineOffset = row.lineOffset,
            )
            start = pipe + 1
        }
        return cells
    }

    private fun Cell.splitOnColumnBreak(): List<Cell> {
        if (!text.contains(COLUMN_BREAK)) return listOf(this)
        // Positions stop being meaningful once a cell is cut up, and only badges need them.
        return text.split(COLUMN_BREAK).map { part ->
            Cell(part.trim(), from, until, columnFrom, columnUntil, lineOffset)
        }.filter { it.text.isNotEmpty() }
    }

    private fun Cell.splitOnSingleSpaces(): List<Cell> =
        text.split(' ').filter { it.isNotBlank() }.map { part ->
            Cell(part, from, until, columnFrom, columnUntil, lineOffset)
        }

    // --- Text ---------------------------------------------------------------

    private fun collapseSpaces(text: String): String {
        var start = 0
        var end = text.length
        while (start < end && text[start].isWhitespace()) start++
        while (end > start && text[end - 1].isWhitespace()) end--
        if (start >= end) return ""
        if (text[start] == '|') {
            start++
            while (start < end && text[start].isWhitespace()) start++
            if (start >= end) return ""
        }
        val sb = StringBuilder(end - start)
        var inSpace = false
        for (i in start until end) {
            val c = text[i]
            if (c.isWhitespace()) {
                if (!inSpace) {
                    sb.append(' ')
                    inSpace = true
                }
            } else {
                sb.append(c)
                inSpace = false
            }
        }
        return sb.toString()
    }

    /**
     * Closes up the space the scripts letter-space CJK headings with — `总 分`, `内 存`.
     *
     * Only between two wide glyphs, which is the idiom; `Netflix Youtube` keeps its space because
     * neither side of it is CJK.
     */
    private fun tightenCjk(text: String): String {
        if (text.indexOf(' ') < 0) return text
        val len = text.length
        val sb = StringBuilder(len)
        for (i in 0 until len) {
            val c = text[i]
            if (c == ' ' && i > 0 && i + 1 < len && text[i - 1] in '\u4E00'..'\u9FFF' && text[i + 1] in '\u4E00'..'\u9FFF') {
                continue
            }
            sb.append(c)
        }
        return sb.toString()
    }

    private fun lineOffsets(lines: List<String>): List<Int> {
        var offset = 0
        return lines.map {
            val start = offset
            offset += it.length + 1
            start
        }
    }
}
