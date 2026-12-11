package io.github.nodyssey.ui.richtext

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.nodyssey.core.report.QualityReport
import io.github.nodyssey.data.settings.ReportCompareEntry
import io.github.nodyssey.ui.compare.LocalOpenReportCompare
import io.github.nodyssey.ui.compare.LocalReportCompareBasket
import io.github.nodyssey.ui.compare.LocalReportOrigin
import io.github.nodyssey.ui.resources.Res
import io.github.nodyssey.ui.resources.action_collapse
import io.github.nodyssey.ui.resources.action_expand
import io.github.nodyssey.ui.resources.report_compare_add
import io.github.nodyssey.ui.resources.report_compare_open
import io.github.nodyssey.ui.resources.report_compare_remove
import io.github.nodyssey.ui.resources.report_show_source
import io.github.plaza.designsys.component.SpecRow
import io.github.plaza.designsys.component.SpecTable
import io.github.plaza.designsys.component.TonalTag
import io.github.plaza.designsys.theme.CodeStyle
import io.github.plaza.designsys.theme.LocalPlazaExtraColors
import io.github.plaza.designsys.theme.LocalPlazaLayers
import io.github.plaza.designsys.theme.ReportData
import io.github.plaza.designsys.theme.ReportLabel
import io.github.plaza.designsys.theme.Sizes
import io.github.plaza.designsys.theme.Spacing
import io.github.plaza.designsys.theme.TABULAR_FIGURES
import org.jetbrains.compose.resources.stringResource

/**
 * A NodeQuality benchmark report, rebuilt out of ordinary rows instead of the terminal art it
 * arrived as.
 *
 * The report is eighty columns wide and cannot become narrower without becoming unreadable: fitting
 * eighty columns across a phone puts the type near 7sp. So the layout is not reproduced at all. What
 * the padding encoded — this is a label, that is its value, these five belong to one comparison — is
 * recovered by [io.github.nodyssey.core.report.QualityReportParser] and drawn again at [ReportData]'s
 * 13sp, where a value that no longer fits wraps instead of scrolling off the side.
 *
 * The colours come across with it. A red 高风险 beside a green 低风险 is the finding these reports
 * exist for, and eight columns of 是/否 mean nothing in one ink — so each verdict arrives as a
 * [QualityReport.Tone] and is drawn in the theme's own red, green or amber rather than the
 * terminal's.
 *
 * The scripts are versioned and their layout moves, so [onShowSource] stays available on every card:
 * whatever this misreads, the original is one tap away and is still the thing that was posted.
 */
@Composable
fun ReportCard(
    report: QualityReport,
    onShowSource: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by rememberSaveable(report.title, report.target) { mutableStateOf(true) }

    Column(
        modifier =
        modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            // Recessed into the floor's card, the way a code block is: the inset layer, which in
            // dark mode is darker than the card rather than a tone that vanishes into it.
            .background(LocalPlazaLayers.current.inset),
    ) {
        ReportHeader(
            report = report,
            expanded = expanded,
            onToggle = { expanded = !expanded },
        )

        AnimatedVisibility(visible = expanded) {
            Column {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Column(
                    modifier = Modifier.padding(
                        start = Spacing.md,
                        end = Spacing.md,
                        top = Spacing.md,
                        bottom = Spacing.sm,
                    ),
                    // md rather than lg: the sections' own type dropped to 13sp, and the old gap
                    // read as a break between cards rather than between sections of one card.
                    verticalArrangement = Arrangement.spacedBy(Spacing.md),
                ) {
                    report.sections.forEach { ReportSection(it) }
                    if (report.footnotes.isNotEmpty()) Footnotes(report.footnotes)
                }
                CardActions(report = report, onShowSource = onShowSource)
            }
        }
    }
}

@Composable
private fun ReportHeader(
    report: QualityReport,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    Row(
        modifier =
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .defaultMinSize(minHeight = Sizes.minTouchTarget)
            .padding(start = Spacing.md, end = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(vertical = Spacing.sm)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = report.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                report.target?.let { target ->
                    Text(
                        text = target,
                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = TABULAR_FIGURES),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = Spacing.sm),
                    )
                }
            }
            // The timestamp is the one piece of provenance that matters: a benchmark from six months
            // ago describes a machine that has since been resold.
            listOfNotNull(report.generatedAt, report.scriptVersion)
                .takeIf { it.isNotEmpty() }
                ?.let { meta ->
                    Text(
                        text = meta.joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = TABULAR_FIGURES),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
        }
        Box(
            modifier = Modifier.size(Sizes.minTouchTarget),
            contentAlignment = Alignment.Center,
        ) {
            // The chevron turns rather than flipping: the card's own expansion is animated, and an
            // indicator that snaps while the thing it points at slides reads as two separate events.
            val chevronAngle by animateFloatAsState(
                targetValue = if (expanded) 180f else 0f,
                animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
                label = "chevron",
            )
            Icon(
                imageVector = Icons.Default.KeyboardArrowDown,
                contentDescription =
                stringResource(if (expanded) Res.string.action_collapse else Res.string.action_expand),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .size(20.dp)
                    .rotate(chevronAngle),
            )
        }
    }
}

@Composable
private fun ReportSection(section: QualityReport.Section) {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        if (section.title.isNotBlank()) {
            Text(
                text = section.title,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        section.blocks.forEach { block ->
            when (block) {
                is QualityReport.Block.Field -> FieldRow(block)
                is QualityReport.Block.Badges -> BadgeRow(block)
                is QualityReport.Block.Table -> ReportTable(block)
                is QualityReport.Block.Note -> NoteLine(block)
            }
        }
    }
}

/**
 * A line the parser could not take apart, kept exactly as the terminal drew it.
 *
 * Monospace and scrolling rather than wrapping, because whatever structure such a line still has is
 * in its spacing — NetQuality's latency bars are drawn out of block characters, and reflowing them
 * into the body face turns a chart into noise. This is the seam where the card degrades, and it
 * degrades into the original rather than into a mess.
 */
@Composable
private fun NoteLine(note: QualityReport.Block.Note) {
    Text(
        text = note.text,
        style = CodeStyle,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        softWrap = false,
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
    )
}

/**
 * `标签  值`, with the label in a column of its own.
 *
 * A fixed label column rather than an inline `标签：值` run so that a reader scanning for one fact
 * has a single left edge to run their eye down. It is a minimum rather than a fixed width: a long
 * label takes the room it needs and the value wraps under it.
 */
@Composable
private fun FieldRow(field: QualityReport.Block.Field) {
    Row(modifier = Modifier.fillMaxWidth()) {
        // Baseline, not top: the label is set a size under the value, so tops in line put the
        // label's text visibly lower than the value's first line.
        Text(
            text = field.label,
            style = ReportLabel,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .alignByBaseline()
                .widthIn(min = LABEL_WIDTH)
                .padding(end = Spacing.sm),
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .alignByBaseline(),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            field.values.forEach { value ->
                Text(
                    text = value.text,
                    style = ReportData.copy(fontFeatureSettings = TABULAR_FIGURES),
                    color = toneColour(value.tone),
                )
            }
        }
    }
}

/**
 * The theme's colour for a verdict the terminal wrote in its own.
 *
 * The mapping is the point of keeping [QualityReport.Tone] out of the parser's own palette: a script
 * writing `低风险` in ANSI green means "this is good news", and good news here is whatever green the
 * theme is currently using — which in dark mode is not the same green at all.
 */
@Composable
internal fun toneColour(tone: QualityReport.Tone): Color = when (tone) {
    QualityReport.Tone.Neutral -> MaterialTheme.colorScheme.onSurface
    QualityReport.Tone.Good -> LocalPlazaExtraColors.current.success
    QualityReport.Tone.Warn -> LocalPlazaExtraColors.current.warning
    QualityReport.Tone.Bad -> MaterialTheme.colorScheme.error
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BadgeRow(badges: QualityReport.Block.Badges) {
    val extra = LocalPlazaExtraColors.current

    Row(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = badges.label,
            style = ReportLabel,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .widthIn(min = LABEL_WIDTH)
                .padding(end = Spacing.sm),
        )
        FlowRow(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs),
        ) {
            badges.items.forEach { badge ->
                val (container, content) =
                    when (badge.tone) {
                        QualityReport.Tone.Good -> extra.successContainer to extra.onSuccessContainer

                        QualityReport.Tone.Warn -> extra.warningContainer to extra.onWarningContainer

                        QualityReport.Tone.Bad ->
                            MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer

                        QualityReport.Tone.Neutral ->
                            MaterialTheme.colorScheme.surfaceContainerHigh to MaterialTheme.colorScheme.onSurfaceVariant
                    }
                TonalTag(text = badge.text, containerColor = container, contentColor = content)
            }
        }
    }
}

/**
 * A comparison grid, with its row labels held still while the cells scroll.
 *
 * 风险因子 asks eight databases the same seven questions, and the answer only means something next
 * to the question — so the label column cannot be allowed to scroll away from the cells the way it
 * would in a plain horizontally-scrolled table.
 */
@Composable
private fun ReportTable(table: QualityReport.Block.Table) {
    SpecTable(
        columns = table.columns.map(::AnnotatedString),
        rows =
        table.rows.map { row ->
            SpecRow(
                label = AnnotatedString(row.label),
                // The verdict is carried on the cell rather than passed to the table, because a
                // table's colour is per cell: 风险因子 is eight columns of 是/否 whose whole meaning
                // is which of them came back red.
                cells = row.cells.map { AnnotatedString(it.text, SpanStyle(color = toneColour(it.tone))) },
            )
        },
        labelMinWidth = LABEL_WIDTH,
        // The report is already the recessed layer; a table on it steps back up to the card.
        containerColor = LocalPlazaLayers.current.card,
    )
}

@Composable
private fun Footnotes(footnotes: List<String>) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        footnotes.forEach { note ->
            Text(
                text = note,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * 查看原始报告, and — inside the app, where there is a basket — 加入对比 and the way to the comparison.
 *
 * 对比 (n) is here rather than only under 我的 › 社区工具 because the moment a second report goes in
 * is the moment the reader wants to see the two side by side, and they are on a thread, not in 我的.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CardActions(
    report: QualityReport,
    onShowSource: () -> Unit,
) {
    val basket = LocalReportCompareBasket.current
    val origin = LocalReportOrigin.current
    val openCompare = LocalOpenReportCompare.current
    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.xs),
    ) {
        TextButton(onClick = onShowSource) {
            Text(stringResource(Res.string.report_show_source))
        }
        if (basket != null) {
            val entry =
                remember(report, origin) {
                    ReportCompareEntry(
                        report = report,
                        postId = origin?.postId,
                        threadTitle = origin?.threadTitle,
                        floor = origin?.floor,
                    )
                }
            val added = entry in basket
            TextButton(onClick = { if (added) basket.remove(entry) else basket.add(entry) }) {
                Text(stringResource(if (added) Res.string.report_compare_remove else Res.string.report_compare_add))
            }
            if (basket.size > 0 && openCompare != null) {
                TextButton(onClick = openCompare) {
                    Text(stringResource(Res.string.report_compare_open, basket.size))
                }
            }
        }
    }
}

internal val ReportTerminalStyle =
    androidx.compose.ui.text.TextStyle(
        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
        fontSize = 12.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.sp,
    )

/**
 * The width a field row reserves for its label before the value starts.
 *
 * Also handed to [SpecTable] as its pinned column's minimum — a card reads as one grid whether the
 * block is a field list or a table, so the two label edges share one number.
 */
private val LABEL_WIDTH = 92.dp
