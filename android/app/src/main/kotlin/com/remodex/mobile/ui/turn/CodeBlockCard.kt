package com.remodex.mobile.ui.turn

import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.WrapText
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.outlined.WebAsset
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.remodex.mobile.R
import com.remodex.mobile.ui.theme.CodeFontFamily
import com.remodex.mobile.ui.theme.RemodexSheetDetent
import com.remodex.mobile.ui.theme.chatLayers
import com.remodex.mobile.ui.theme.estimateCodeSheetTier
import com.remodex.mobile.ui.theme.isAgentLightChrome
import kotlinx.coroutines.delay

@Composable
internal fun CodeBlockCard(
    raw: String,
    language: String?,
    expansionKey: String,
    onCopy: (String) -> Unit,
    isStreaming: Boolean = false,
) {
    if (raw.isEmpty() && !isStreaming) return
    val isDark = !isAgentLightChrome()
    var open by rememberSaveable(expansionKey) { mutableStateOf(false) }
    var copied by remember(expansionKey) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1800)
            copied = false
        }
    }
    val preview = remember(raw) { inlineCodePreview(raw) }
    val totalLines = remember(raw) { if (raw.isEmpty()) 0 else raw.count { it == '\n' } + 1 }
    val isTruncated = preview != raw
    val highlightedPreview = remember(preview, language, isDark) {
        CodeSyntaxHighlighter.highlight(preview, language, isDark)
    }
    val label = language?.takeIf { it.isNotBlank() } ?: stringResource(R.string.turn_markdown_code_unknown)
    val codeStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = CodeFontFamily)
    val copyAction: @Composable () -> Unit = {
        IconButton(
            onClick = {
                onCopy(raw)
                copied = true
            },
        ) {
            if (copied) {
                Icon(
                    Icons.Default.Check,
                    contentDescription = stringResource(R.string.markdown_code_copied),
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
            } else {
                Icon(
                    Icons.Default.ContentCopy,
                    contentDescription = stringResource(R.string.turn_markdown_copy_code),
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.chatLayers(isAgentLightChrome()).outgoing,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column {
            Row(
                Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = label,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (isStreaming) {
                    Text(
                        text = stringResource(R.string.markdown_code_streaming),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                if (language.equals("html", ignoreCase = true) || language.equals("htm", ignoreCase = true)) {
                    var previewHtml by remember(expansionKey) { mutableStateOf<String?>(null) }
                    IconButton(onClick = { previewHtml = raw }) {
                        Icon(Icons.Outlined.WebAsset, stringResource(R.string.interactive_page_open), Modifier.size(18.dp))
                    }
                    previewHtml?.let { InlineHtmlPreview(it) { previewHtml = null } }
                }
                if (raw.isNotEmpty()) {
                    copyAction()
                    IconButton(onClick = { open = true }) {
                        Icon(Icons.Default.OpenInFull, stringResource(R.string.turn_markdown_expand_code), Modifier.size(18.dp))
                    }
                }
            }
            if (preview.isNotEmpty()) {
                CompositionLocalProvider(LocalOverscrollFactory provides null) {
                    Text(
                        text = highlightedPreview,
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(start = 12.dp, end = 12.dp, bottom = if (isTruncated) 6.dp else 12.dp),
                        style = codeStyle,
                        softWrap = false,
                    )
                }
            }
            if (isTruncated && totalLines > 0) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                TextButton(
                    onClick = { open = true },
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = stringResource(R.string.markdown_code_show_all_lines, totalLines),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }
    }

    if (open) {
        CodeBlockDetailSheet(
            raw = raw,
            language = language,
            label = label,
            totalLines = totalLines,
            isDark = isDark,
            copyAction = copyAction,
            onDismiss = { open = false },
        )
    }
}

@Composable
private fun CodeBlockDetailSheet(
    raw: String,
    language: String?,
    label: String,
    totalLines: Int,
    isDark: Boolean,
    copyAction: @Composable () -> Unit,
    onDismiss: () -> Unit,
) {
    var wrapLines by rememberSaveable(label, totalLines) { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val horizontalScroll = rememberScrollState()
    val codeStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = CodeFontFamily)
    val lineNumberColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f)
    val lines = remember(raw) { raw.lines() }
    val highlightedLines = remember(lines, language, isDark) {
        val fullHighlighted = CodeSyntaxHighlighter.highlight(raw, language, isDark)
        splitAnnotatedLines(fullHighlighted, lines.size)
    }
    val gutterWidth = remember(totalLines) {
        val digits = totalLines.coerceAtLeast(1).toString().length
        (digits * 8 + 16).coerceAtLeast(32).dp
    }

    val heightTier = remember(totalLines, raw.length) {
        estimateCodeSheetTier(totalLines, raw.length)
    }

    ChatDetailSheet(
        title = label,
        subtitle = stringResource(R.string.markdown_code_show_all_lines, totalLines),
        detent = RemodexSheetDetent.Compact,
        heightTier = heightTier,
        showHeaderDivider = listState.canScrollBackward,
        onDismiss = onDismiss,
        action = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { wrapLines = !wrapLines }) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.WrapText,
                        contentDescription = stringResource(
                            if (wrapLines) R.string.markdown_code_wrap_off else R.string.markdown_code_wrap_on,
                        ),
                        tint = if (wrapLines) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                copyAction()
            }
        },
    ) {
        HighlightedCodeLinesViewer(
            highlightedLines = highlightedLines,
            rawLines = lines,
            wrapLines = wrapLines,
            listState = listState,
            modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
            contentPadding = PaddingValues(start = 12.dp, end = 20.dp, top = 8.dp, bottom = 20.dp),
        )
    }
}

/**
 * Shared syntax-highlighted line viewer with line numbers, wrap toggle, zero overscroll rebound,
 * and a precomputed stable horizontal width so `LazyColumn` virtualization never shifts `maxValue`
 * while scrolling horizontally.
 */
@Composable
internal fun HighlightedCodeLinesViewer(
    highlightedLines: List<AnnotatedString>,
    rawLines: List<String>,
    wrapLines: Boolean,
    listState: LazyListState,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
) {
    val codeStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = CodeFontFamily)
    val lineNumberColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f)
    val totalLines = highlightedLines.size
    val gutterWidth = remember(totalLines) {
        val digits = totalLines.coerceAtLeast(1).toString().length
        (digits * 8 + 16).coerceAtLeast(32).dp
    }
    val maxColumns = remember(rawLines) { measureMaxMonospaceColumns(rawLines) }
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val stableCodeWidthDp = remember(maxColumns, codeStyle, density) {
        val cellPx = textMeasurer.measure("M", style = codeStyle).size.width.coerceAtLeast(1)
        with(density) { (cellPx * maxColumns).toDp() + 36.dp }
    }
    val horizontalScroll = rememberScrollState()
    val useLightweightColumn = totalLines <= 24

    CompositionLocalProvider(LocalOverscrollFactory provides null) {
        SelectionContainer(modifier = modifier) {
            if (wrapLines) {
                if (useLightweightColumn) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(contentPadding),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        highlightedLines.forEachIndexed { index, line ->
                            Row(modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    text = (index + 1).toString(),
                                    modifier = Modifier.width(gutterWidth).padding(end = 10.dp),
                                    style = codeStyle,
                                    color = lineNumberColor,
                                    textAlign = TextAlign.End,
                                    softWrap = false,
                                )
                                Text(
                                    text = line,
                                    style = codeStyle,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        overscrollEffect = null,
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = contentPadding,
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        items(highlightedLines.size) { index ->
                            Row(modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    text = (index + 1).toString(),
                                    modifier = Modifier.width(gutterWidth).padding(end = 10.dp),
                                    style = codeStyle,
                                    color = lineNumberColor,
                                    textAlign = TextAlign.End,
                                    softWrap = false,
                                )
                                Text(
                                    text = highlightedLines[index],
                                    style = codeStyle,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
            } else {
                BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                    val lockedWidth = maxOf(maxWidth, gutterWidth + stableCodeWidthDp)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(horizontalScroll),
                    ) {
                        if (useLightweightColumn) {
                            Column(
                                modifier = Modifier.width(lockedWidth).padding(contentPadding),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                highlightedLines.forEachIndexed { index, line ->
                                    Row(modifier = Modifier.fillMaxWidth()) {
                                        Text(
                                            text = (index + 1).toString(),
                                            modifier = Modifier.width(gutterWidth).padding(end = 10.dp),
                                            style = codeStyle,
                                            color = lineNumberColor,
                                            textAlign = TextAlign.End,
                                            softWrap = false,
                                        )
                                        Text(
                                            text = line,
                                            style = codeStyle,
                                            softWrap = false,
                                        )
                                    }
                                }
                            }
                        } else {
                            LazyColumn(
                                state = listState,
                                overscrollEffect = null,
                                modifier = Modifier.width(lockedWidth),
                                contentPadding = contentPadding,
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                items(highlightedLines.size) { index ->
                                    Row(modifier = Modifier.fillMaxWidth()) {
                                        Text(
                                            text = (index + 1).toString(),
                                            modifier = Modifier.width(gutterWidth).padding(end = 10.dp),
                                            style = codeStyle,
                                            color = lineNumberColor,
                                            textAlign = TextAlign.End,
                                            softWrap = false,
                                        )
                                        Text(
                                            text = highlightedLines[index],
                                            style = codeStyle,
                                            softWrap = false,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun measureMaxMonospaceColumns(lines: List<String>): Int {
    var maxCols = 0
    for (line in lines) {
        var cols = 0
        for (ch in line) {
            cols += when {
                ch == '\t' -> 4
                ch.code > 0x2E7F -> 2
                else -> 1
            }
        }
        if (cols > maxCols) maxCols = cols
    }
    return maxCols.coerceAtLeast(1)
}

internal fun splitAnnotatedLines(
    highlighted: androidx.compose.ui.text.AnnotatedString,
    expectedLines: Int,
): List<androidx.compose.ui.text.AnnotatedString> {
    val text = highlighted.text
    if (text.isEmpty()) return emptyList()
    val result = ArrayList<androidx.compose.ui.text.AnnotatedString>(expectedLines.coerceAtLeast(1))
    var start = 0
    var index = 0
    while (index < text.length) {
        if (text[index] == '\n') {
            result += highlighted.subSequence(start, index)
            start = index + 1
        }
        index++
    }
    result += highlighted.subSequence(start, text.length)
    return result
}

/** Keep work bounded even for a single long minified line. The detail sheet and clipboard use the original. */
internal fun inlineCodePreview(raw: String): String {
    var end = minOf(raw.length, 1600)
    var breaks = 0
    for (index in 0 until end) {
        if (raw[index] == '\n' && ++breaks == 8) {
            end = index
            break
        }
    }
    if (end == raw.length) return raw
    if (end > 0 && raw[end - 1].isHighSurrogate()) end--
    return raw.take(end).trimEnd() + "\n…"
}
