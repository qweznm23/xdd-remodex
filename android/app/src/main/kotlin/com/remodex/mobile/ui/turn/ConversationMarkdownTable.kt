package com.remodex.mobile.ui.turn

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.outlined.GridOn
import androidx.compose.material.icons.outlined.ViewAgenda
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mikepenz.markdown.compose.LocalMarkdownColors
import com.mikepenz.markdown.compose.components.MarkdownComponentModel
import com.remodex.mobile.R
import com.remodex.mobile.ui.theme.RemodexSheetDetent
import com.remodex.mobile.ui.theme.estimateTableSheetTier

private const val TABLE_COLLAPSED_ROW_LIMIT = 8

internal enum class MarkdownTableViewMode {
    Grid,
    Cards,
}

internal fun computeSmartTableColumnWidths(
    table: ParsedCommonmarkTable,
    viewportWidthDp: Float,
): List<Dp> {
    if (table.columnCount == 0) return emptyList()
    val rawWidths = (0 until table.columnCount).map { col ->
        val headerLen = table.headers.getOrNull(col)?.length ?: 0
        val maxCellLen = table.rows.maxOfOrNull { it.getOrNull(col)?.length ?: 0 } ?: 0
        val weightedChars = maxOf(headerLen, maxCellLen)
        // Approximate 8.5dp per character with sensible mobile clamps.
        (weightedChars * 8.5f + 28f).coerceIn(88f, 220f)
    }
    val totalRaw = rawWidths.sum()
    return if (totalRaw < viewportWidthDp && totalRaw > 0f) {
        val scale = viewportWidthDp / totalRaw
        rawWidths.map { (it * scale).dp }
    } else {
        rawWidths.map { it.dp }
    }
}

/**
 * Enhanced Markdown table powered by `org.commonmark` GFM table AST, matching official Antigravity's
 * Grid/Cards toggle, smart column sizing, row folding, and expandable detail sheet.
 */
@Composable
internal fun ConversationMarkdownTable(model: MarkdownComponentModel) {
    val rawSlice = remember(model.node, model.content) {
        val start = model.node.startOffset.coerceIn(0, model.content.length)
        val end = model.node.endOffset.coerceIn(start, model.content.length)
        model.content.substring(start, end)
    }
    val table = remember(rawSlice) { CommonmarkSupport.parseTable(rawSlice) } ?: return
    val stateKey = remember(rawSlice) { rawSlice.hashCode() }
    var mode by rememberSaveable(stateKey) { mutableStateOf(MarkdownTableViewMode.Grid) }
    var showAllRows by rememberSaveable(stateKey) { mutableStateOf(false) }
    var fullscreenOpen by rememberSaveable(stateKey) { mutableStateOf(false) }

    val visibleRows = if (showAllRows || table.rowCount <= TABLE_COLLAPSED_ROW_LIMIT) {
        table.rows
    } else {
        table.rows.take(TABLE_COLLAPSED_ROW_LIMIT)
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = LocalMarkdownColors.current.tableBackground,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = stringResource(R.string.markdown_table_row_count, table.rowCount),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                IconButton(
                    onClick = {
                        mode = if (mode == MarkdownTableViewMode.Grid) {
                            MarkdownTableViewMode.Cards
                        } else {
                            MarkdownTableViewMode.Grid
                        }
                    },
                ) {
                    Icon(
                        imageVector = if (mode == MarkdownTableViewMode.Grid) Icons.Outlined.ViewAgenda else Icons.Outlined.GridOn,
                        contentDescription = stringResource(
                            if (mode == MarkdownTableViewMode.Grid) R.string.markdown_table_mode_cards else R.string.markdown_table_mode_grid,
                        ),
                        modifier = Modifier.size(18.dp),
                    )
                }
                IconButton(onClick = { fullscreenOpen = true }) {
                    Icon(
                        imageVector = Icons.Default.OpenInFull,
                        contentDescription = stringResource(R.string.markdown_table_expand),
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
            if (mode == MarkdownTableViewMode.Cards) {
                TableCardsContent(
                    table = table,
                    rowIndices = visibleRows.indices.toList(),
                    modifier = Modifier.fillMaxWidth().padding(10.dp),
                )
            } else {
                TableGridContent(
                    table = table,
                    rowIndices = visibleRows.indices.toList(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (table.rowCount > TABLE_COLLAPSED_ROW_LIMIT) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                TextButton(
                    onClick = { showAllRows = !showAllRows },
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = if (showAllRows) {
                            stringResource(R.string.markdown_table_show_fewer_rows)
                        } else {
                            stringResource(R.string.markdown_table_show_all_rows, table.rowCount)
                        },
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }
    }

    if (fullscreenOpen) {
        TableFullscreenSheet(
            table = table,
            initialMode = mode,
            onDismiss = { fullscreenOpen = false },
        )
    }
}

@Composable
private fun TableGridContent(
    table: ParsedCommonmarkTable,
    rowIndices: List<Int>,
    modifier: Modifier = Modifier,
) {
    val scroll = rememberScrollState()
    val uriHandler = LocalUriHandler.current
    val inlineCodeBg = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.72f)
    val inlineCodeFg = MaterialTheme.colorScheme.onSurface
    val linkColor = MaterialTheme.colorScheme.primary
    val openUrl: (String) -> Unit = remember(uriHandler) { { url -> runCatching { uriHandler.openUri(url) } } }
    BoxWithConstraints(modifier = modifier) {
        val colWidths = remember(table, maxWidth) {
            computeSmartTableColumnWidths(table, maxWidth.value)
        }
        val totalWidth = remember(colWidths) { colWidths.fold(0.dp) { acc, w -> acc + w } }
        CompositionLocalProvider(LocalOverscrollFactory provides null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(bottomStart = 12.dp, bottomEnd = 12.dp))
                    .horizontalScroll(scroll),
            ) {
            Column(modifier = Modifier.width(totalWidth)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.55f))
                        .padding(vertical = 8.dp),
                ) {
                    table.headers.forEachIndexed { colIndex, header ->
                        val headerText = remember(table, colIndex, inlineCodeBg, inlineCodeFg, linkColor) {
                            CommonmarkSupport.buildInlineAnnotatedString(
                                node = table.headerNodes.getOrNull(colIndex),
                                fallbackText = header,
                                inlineCodeBackground = inlineCodeBg,
                                inlineCodeColor = inlineCodeFg,
                                linkColor = linkColor,
                                onOpenUrl = openUrl,
                            )
                        }
                        Text(
                            text = headerText,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier
                                .width(colWidths[colIndex])
                                .padding(horizontal = 10.dp),
                        )
                    }
                }
                rowIndices.forEachIndexed { displayIndex, rowIndex ->
                    val row = table.rows.getOrNull(rowIndex) ?: return@forEachIndexed
                    val rowNodeList = table.rowNodes.getOrNull(rowIndex)
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                    val stripeColor = if (displayIndex % 2 == 1) {
                        MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.35f)
                    } else {
                        MaterialTheme.colorScheme.surface.copy(alpha = 0f)
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(stripeColor)
                            .padding(vertical = 8.dp),
                    ) {
                        row.forEachIndexed { colIndex, cell ->
                            val cellText = remember(table, rowIndex, colIndex, inlineCodeBg, inlineCodeFg, linkColor) {
                                CommonmarkSupport.buildInlineAnnotatedString(
                                    node = rowNodeList?.getOrNull(colIndex),
                                    fallbackText = cell,
                                    inlineCodeBackground = inlineCodeBg,
                                    inlineCodeColor = inlineCodeFg,
                                    linkColor = linkColor,
                                    onOpenUrl = openUrl,
                                )
                            }
                            Text(
                                text = cellText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier
                                    .width(colWidths[colIndex])
                                    .padding(horizontal = 10.dp),
                            )
                        }
                    }
                }
            }
        }
        }
    }
}

@Composable
private fun TableCardsContent(
    table: ParsedCommonmarkTable,
    rowIndices: List<Int>,
    modifier: Modifier = Modifier,
) {
    val uriHandler = LocalUriHandler.current
    val inlineCodeBg = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.72f)
    val inlineCodeFg = MaterialTheme.colorScheme.onSurface
    val linkColor = MaterialTheme.colorScheme.primary
    val openUrl: (String) -> Unit = remember(uriHandler) { { url -> runCatching { uriHandler.openUri(url) } } }
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        rowIndices.forEach { rowIndex ->
            val row = table.rows.getOrNull(rowIndex) ?: return@forEach
            val rowNodeList = table.rowNodes.getOrNull(rowIndex)
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                contentColor = MaterialTheme.colorScheme.onSurface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    row.forEachIndexed { colIndex, value ->
                        val label = table.headers.getOrNull(colIndex).orEmpty()
                        val cellText = remember(table, rowIndex, colIndex, inlineCodeBg, inlineCodeFg, linkColor) {
                            CommonmarkSupport.buildInlineAnnotatedString(
                                node = rowNodeList?.getOrNull(colIndex),
                                fallbackText = value.ifBlank { "—" },
                                inlineCodeBackground = inlineCodeBg,
                                inlineCodeColor = inlineCodeFg,
                                linkColor = linkColor,
                                onOpenUrl = openUrl,
                            )
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            if (label.isNotBlank()) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Text(
                                text = cellText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TableFullscreenSheet(
    table: ParsedCommonmarkTable,
    initialMode: MarkdownTableViewMode,
    onDismiss: () -> Unit,
) {
    var mode by rememberSaveable(table.rowCount, table.columnCount) { mutableStateOf(initialMode) }
    val listState = rememberLazyListState()
    val heightTier = remember(table.rowCount, table.columnCount, mode) {
        estimateTableSheetTier(table.rowCount, table.columnCount, isCardMode = mode == MarkdownTableViewMode.Cards)
    }
    ChatDetailSheet(
        title = stringResource(R.string.markdown_table_fullscreen_title),
        subtitle = stringResource(R.string.markdown_table_row_count, table.rowCount),
        detent = RemodexSheetDetent.Compact,
        heightTier = heightTier,
        showHeaderDivider = listState.canScrollBackward,
        onDismiss = onDismiss,
        action = {
            IconButton(
                onClick = {
                    mode = if (mode == MarkdownTableViewMode.Grid) {
                        MarkdownTableViewMode.Cards
                    } else {
                        MarkdownTableViewMode.Grid
                    }
                },
            ) {
                Icon(
                    imageVector = if (mode == MarkdownTableViewMode.Grid) Icons.Outlined.ViewAgenda else Icons.Outlined.GridOn,
                    contentDescription = stringResource(
                        if (mode == MarkdownTableViewMode.Grid) R.string.markdown_table_mode_cards else R.string.markdown_table_mode_grid,
                    ),
                )
            }
        },
    ) {
        SelectionContainer {
            if (mode == MarkdownTableViewMode.Cards) {
                LazyColumn(
                    state = listState,
                    overscrollEffect = null,
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(table.rows.size) { rowIndex ->
                        TableCardsContent(
                            table = table,
                            rowIndices = listOf(rowIndex),
                        )
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    overscrollEffect = null,
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    item {
                        TableGridContent(
                            table = table,
                            rowIndices = table.rows.indices.toList(),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }
}
