package io.github.plaza.designsys.component

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.plaza.designsys.theme.LocalPlazaLayers
import io.github.plaza.designsys.theme.Spacing
import io.github.plaza.designsys.theme.TABULAR_FIGURES

/**
 * The single-line table: for grids read by comparing one row against another.
 *
 * Material 3 has no data table, so this is filling a gap rather than replacing a component — but it
 * had been filled twice, once for report cards and once for tables in a post body, and the two copies
 * had already drifted apart on column width, header container colour and whether a cell may wrap.
 * Both surfaces render the same kind of thing: benchmark output, wider than the screen, read by
 * comparing one row against another. Content that reads cell by cell — prose columns, cells holding
 * images — belongs in [WrapTable] instead; [specTableFits] is how a caller with mixed content
 * decides, and a post body's tables go through exactly that check.
 *
 * The first column is pinned and the rest scroll under it. That is what makes a wide table readable
 * on a phone — scroll to the far column and you can still see which row you are on.
 *
 * Cells never wrap. A wrapped cell makes its whole row taller, which breaks the horizontal scan the
 * table exists for; a value too long for its column is a column that needs to be wider — so each
 * column takes the width of its widest cell. Two limits keep that honest: a column is capped at a
 * fraction of the table's width so one prose cell cannot push every other column off screen, and the
 * pinned column's cap plus the cell cap sum to less than the whole, so the pinned label and at least
 * one full cell are always on screen together. The ellipsis, which used to mark any cell longer than
 * a fixed 88dp, now appears only when a cell hits its cap.
 *
 * A table narrower than its container is stretched to fill it, each column growing in proportion —
 * three short columns read as a table, not as a strip huddled against the left edge.
 */
@Composable
fun SpecTable(
    columns: List<AnnotatedString>,
    rows: List<SpecRow>,
    modifier: Modifier = Modifier,
    /**
     * The pinned column never sizes below this. A report card passes the width its field rows
     * reserve for their labels, so a card's field list and its tables share one label edge.
     */
    labelMinWidth: Dp = MIN_COLUMN_WIDTH,
    /** Recessed into the card by default; a table inside something already recessed passes the card. */
    containerColor: Color = LocalPlazaLayers.current.inset,
    onLinkClick: ((String) -> Unit)? = null,
) {
    if (rows.isEmpty()) return
    val cells = rememberScrollState()
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val labelStyle = MaterialTheme.typography.bodySmall
    val headerStyle = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold)
    val cellStyle = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = TABULAR_FIGURES)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .background(containerColor),
    ) {
        val available = maxWidth
        val widths =
            remember(columns, rows, labelMinWidth, available, density, labelStyle, headerStyle, cellStyle) {
                columnWidths(
                    columns = columns,
                    rows = rows,
                    labelMinWidth = labelMinWidth,
                    available = available,
                    density = density,
                    measurer = measurer,
                    labelStyle = labelStyle,
                    headerStyle = headerStyle,
                    cellStyle = cellStyle,
                )
            }
        val heights =
            remember(columns, rows, density, labelStyle, headerStyle, cellStyle) {
                rowHeights(
                    columns = columns,
                    rows = rows,
                    density = density,
                    measurer = measurer,
                    labelStyle = labelStyle,
                    headerStyle = headerStyle,
                    cellStyle = cellStyle,
                )
            }
        Row {
            Column {
                SpecHeaderCell(text = AnnotatedString(""), width = widths.label, height = heights.header)
                rows.forEachIndexed { rowIndex, row ->
                    var labelLayout by remember(row.label) { mutableStateOf<TextLayoutResult?>(null) }
                    Text(
                        text = row.label,
                        style = labelStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        onTextLayout = { labelLayout = it },
                        modifier = Modifier
                            .width(widths.label)
                            .onBaseline(heights.rows[rowIndex])
                            .padding(horizontal = Spacing.sm)
                            .selectableTextLinks(row.label, layout = { labelLayout }, onUrlClick = onLinkClick),
                    )
                }
            }
            Column(modifier = Modifier.horizontalScroll(cells)) {
                Row {
                    columns.forEachIndexed { index, column ->
                        SpecHeaderCell(text = column, width = widths.cells[index], height = heights.header)
                    }
                }
                rows.forEachIndexed { rowIndex, row ->
                    Row {
                        // Padded to the header's length: a row that is short is short at a known column,
                        // and a blank there is the finding.
                        List(columns.size) { row.cells.getOrElse(it) { AnnotatedString("") } }
                            .forEachIndexed { index, cell ->
                                // A 拼车 post files its benchmark reports in a table column, so this
                                // cell is where most of the outbound links in a thread are — and the
                                // one place worth telling the browser about a link while the finger
                                // is still on it. See `prefetchLinksOnPress`.
                                var layout by remember(cell) { mutableStateOf<TextLayoutResult?>(null) }
                                Text(
                                    text = cell,
                                    style = cellStyle,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    // Only a capped cell has anything to cut, and clipping it mid-glyph
                                    // reads as a rendering fault rather than as "there is more here".
                                    // The ellipsis is the only thing that says which.
                                    overflow = TextOverflow.Ellipsis,
                                    onTextLayout = { layout = it },
                                    modifier = Modifier
                                        .width(widths.cells[index])
                                        .onBaseline(heights.rows[rowIndex])
                                        .padding(horizontal = Spacing.sm)
                                        .selectableTextLinks(cell, layout = { layout }, onUrlClick = onLinkClick),
                                )
                            }
                    }
                }
            }
        }
    }
}

/**
 * One row: the pinned label, then one entry per column. Missing entries render blank.
 *
 * Cells are annotated rather than plain, because both surfaces need more than characters out of a
 * cell: a post body's cell can carry a link, and the annotation is what keeps it tappable, while a
 * report's cell carries the colour its verdict was written in.
 */
data class SpecRow(
    val label: AnnotatedString,
    val cells: List<AnnotatedString>,
)

/**
 * A grid whose first row is the header and whose first column is the row label.
 *
 * That is how the site's Markdown tables are written — the parser hands back a plain grid, and the
 * leading column is what identifies the row, same as in a report.
 */
fun List<List<AnnotatedString>>.asSpecTable(): Pair<List<AnnotatedString>, List<SpecRow>> {
    val header = firstOrNull().orEmpty()
    return header.drop(1) to
        drop(1).map { SpecRow(it.firstOrNull() ?: AnnotatedString(""), it.drop(1)) }
}

/**
 * Whether [SpecTable] could draw this grid at [available] width without ellipsizing a cell — that
 * is, no column's natural width exceeds its cap. The measurement mirrors [SpecTable]'s own: the
 * same styles, the same padding, the same caps, so the answer cannot drift from what the table
 * would actually do.
 *
 * This is the routing question, not a layout: a grid that fits is one SpecTable shows whole (if
 * wide, behind a horizontal scroll), and a grid that does not is one SpecTable would truncate —
 * which a caller can avoid by sending it to [WrapTable], where cells wrap instead.
 */
@Composable
fun specTableFits(
    columns: List<AnnotatedString>,
    rows: List<SpecRow>,
    available: Dp,
): Boolean {
    if (rows.isEmpty()) return true
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val labelStyle = MaterialTheme.typography.bodySmall
    val headerStyle = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold)
    val cellStyle = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = TABULAR_FIGURES)
    return remember(columns, rows, available, density, labelStyle, headerStyle, cellStyle) {
        fun intrinsic(
            text: AnnotatedString,
            style: TextStyle,
        ): Dp = with(density) {
            measurer.measure(text = text, style = style, softWrap = false, maxLines = 1).size.width.toDp()
        }

        val padding = Spacing.sm * 2
        val label = rows.maxOf { intrinsic(it.label, labelStyle) } + padding
        if (label > available * MAX_LABEL_FRACTION) return@remember false
        columns.indices.all { index ->
            val widest =
                rows.fold(intrinsic(columns[index], headerStyle)) { acc, row ->
                    val cell = row.cells.getOrNull(index) ?: return@fold acc
                    maxOf(acc, intrinsic(cell, cellStyle))
                }
            widest + padding <= available * MAX_CELL_FRACTION
        }
    }
}

private class ColumnWidths(
    val label: Dp,
    val cells: List<Dp>,
)

/**
 * Each column at its widest cell, bounded, then stretched to the container.
 *
 * Bounds are applied cap-last: on a container too narrow to honour both, a column keeps to its cap
 * and gives up its floor, because the cap is what keeps the neighbouring columns reachable.
 *
 * The stretch is allowed to carry a capped column back past its cap. The cap defends a table that
 * scrolls — one cell must not put the others a screen away — but a table with room to spare has no
 * one off screen to defend, and the spare room does the most good in exactly the column that was
 * cut short.
 */
private fun columnWidths(
    columns: List<AnnotatedString>,
    rows: List<SpecRow>,
    labelMinWidth: Dp,
    available: Dp,
    density: Density,
    measurer: TextMeasurer,
    labelStyle: TextStyle,
    headerStyle: TextStyle,
    cellStyle: TextStyle,
): ColumnWidths {
    fun intrinsic(
        text: AnnotatedString,
        style: TextStyle,
    ): Dp = with(density) {
        measurer.measure(text = text, style = style, softWrap = false, maxLines = 1).size.width.toDp()
    }

    val padding = Spacing.sm * 2
    val label =
        (rows.maxOf { intrinsic(it.label, labelStyle) } + padding)
            .coerceAtLeast(labelMinWidth)
            .coerceAtMost(available * MAX_LABEL_FRACTION)
    val cells =
        List(columns.size) { index ->
            val widest =
                rows.fold(intrinsic(columns[index], headerStyle)) { acc, row ->
                    val cell = row.cells.getOrNull(index) ?: return@fold acc
                    maxOf(acc, intrinsic(cell, cellStyle))
                }
            (widest + padding)
                .coerceAtLeast(MIN_COLUMN_WIDTH)
                .coerceAtMost(available * MAX_CELL_FRACTION)
        }
    val sum = cells.fold(0.dp, Dp::plus)
    val slack = available - label - sum
    if (slack <= 0.dp || sum <= 0.dp) return ColumnWidths(label, cells)
    return ColumnWidths(label, cells.map { it + slack * (it.value / sum.value) })
}

private class RowMetrics(
    /** Where every cell in the row puts its first baseline, from the row's top. */
    val baseline: Dp,
    val height: Dp,
)

private class RowHeights(
    val header: RowMetrics,
    val rows: List<RowMetrics>,
)

/**
 * One baseline and one height per row, shared by the pinned column and the scrolling one.
 *
 * The two halves of the table are separate columns — that is what lets one scroll under the
 * other — so nothing in the layout ties row 5 on the left to row 5 on the right. Left to size
 * themselves, they drift: a CJK label and a Latin value fall back to fonts with different line
 * metrics, a pixel or two apart per row, and by the eighth row the value sits half a line above
 * its label. A shared height alone is not enough either: centring two line boxes of different
 * heights still leaves their baselines apart. So each row is measured cell by cell, every cell
 * sits its first baseline on the row's lowest one, and the row is as tall as the deepest
 * descent below it — what a browser's `vertical-align: baseline` does for a table row.
 */
private fun rowHeights(
    columns: List<AnnotatedString>,
    rows: List<SpecRow>,
    density: Density,
    measurer: TextMeasurer,
    labelStyle: TextStyle,
    headerStyle: TextStyle,
    cellStyle: TextStyle,
): RowHeights {
    fun metrics(
        texts: List<Pair<AnnotatedString, TextStyle>>,
        padding: Dp,
    ): RowMetrics = with(density) {
        val layouts =
            texts.map { (text, style) ->
                measurer.measure(text = text, style = style, softWrap = false, maxLines = 1)
            }
        val ascent = layouts.maxOf { it.firstBaseline }
        val descent = layouts.maxOf { it.size.height - it.firstBaseline }
        RowMetrics(baseline = padding + ascent.toDp(), height = padding * 2 + (ascent + descent).toDp())
    }

    val header = metrics((listOf(AnnotatedString("")) + columns).map { it to headerStyle }, HEADER_PADDING)
    val body =
        rows.map { row ->
            metrics(listOf(row.label to labelStyle) + row.cells.map { it to cellStyle }, ROW_PADDING)
        }
    return RowHeights(header, body)
}

/** Sizes a cell to its row and places its text so the first baseline lands on the row's. */
private fun Modifier.onBaseline(row: RowMetrics): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity))
    val baseline = placeable[FirstBaseline].takeIf { it != AlignmentLine.Unspecified } ?: 0
    layout(placeable.width, row.height.roundToPx()) {
        placeable.place(0, row.baseline.roundToPx() - baseline)
    }
}

@Composable
private fun SpecHeaderCell(
    text: AnnotatedString,
    width: Dp,
    height: RowMetrics,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .width(width)
            .onBaseline(height)
            .padding(horizontal = Spacing.sm),
    )
}

private val ROW_PADDING = 5.dp

private val HEADER_PADDING = 6.dp

/** The floor: a column of blanks still has to be visibly a column. */
private val MIN_COLUMN_WIDTH = 48.dp

/**
 * Caps, as fractions of the table's width. They sum below 1 so the pinned label and one whole cell
 * always fit on screen at once — the point of pinning is lost if the label alone can fill the view.
 */
private const val MAX_LABEL_FRACTION = 0.4f

private const val MAX_CELL_FRACTION = 0.6f
