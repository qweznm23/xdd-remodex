package com.remodex.mobile.ui.turn

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.remodex.mobile.R
import com.remodex.mobile.ui.theme.estimateMarkdownSheetTier

internal fun summarizeReasoningLiveHeadline(latestPart: String): String {
    val firstLine = latestPart
        .lineSequence()
        .map { it.trim().trimStart('#', '*', '-', '>').trim().replace("**", "") }
        .firstOrNull { it.isNotEmpty() }
        .orEmpty()
    return firstLine.take(90)
}

/**
 * Frameless, lightweight reasoning disclosure modeled after official Antigravity
 * (`transcript-turn-work-row` + `timelineRowChevronRotation`).
 * Works identically for both Codex reasoning summaries and Antigravity thoughts.
 */
@Composable
internal fun ReasoningSummaryRow(
    parts: List<String>,
    modifier: Modifier = Modifier,
    isLive: Boolean = false,
) {
    if (parts.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    var expanded by rememberSaveable(isLive) { mutableStateOf(false) }
    var sheetOpen by rememberSaveable { mutableStateOf(false) }
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 90f else 0f,
        animationSpec = tween(durationMillis = 180),
        label = "timelineRowChevronRotation",
    )
    val latestHeadline = remember(parts.lastOrNull()) {
        summarizeReasoningLiveHeadline(parts.lastOrNull().orEmpty())
    }
    val headerLabel = when {
        isLive && latestHeadline.isNotEmpty() -> latestHeadline
        isLive -> stringResource(R.string.reasoning_summary)
        parts.size > 1 -> stringResource(R.string.reasoning_thought_count_header, parts.size)
        else -> stringResource(R.string.reasoning_thought_header)
    }
    val totalChars = remember(parts) { parts.sumOf { it.length } }
    val railColor = colors.outlineVariant.copy(alpha = 0.55f)

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 36.dp)
                .clickable(role = Role.Button) { expanded = !expanded }
                .padding(horizontal = 4.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = headerLabel,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant.copy(alpha = if (isLive) 0.84f else 0.72f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = stringResource(R.string.reasoning_summary),
                tint = colors.onSurfaceVariant.copy(alpha = 0.62f),
                modifier = Modifier
                    .size(16.dp)
                    .graphicsLayer { rotationZ = chevronRotation },
            )
        }

        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(tween(200)) + fadeIn(tween(160)),
            exit = shrinkVertically(tween(180)) + fadeOut(tween(120)),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 6.dp, end = 4.dp, top = 2.dp, bottom = 8.dp)
                    .drawBehind {
                        val lineWidth = 2.dp.toPx()
                        drawRoundRect(
                            color = railColor,
                            topLeft = Offset(0f, 2.dp.toPx()),
                            size = Size(lineWidth, (size.height - 4.dp.toPx()).coerceAtLeast(0f)),
                            cornerRadius = CornerRadius(lineWidth / 2f, lineWidth / 2f),
                        )
                    }
                    .padding(start = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val visibleSlice = remember(parts) {
                    if (parts.size <= 4) parts else parts.takeLast(4)
                }
                SelectionContainer {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        visibleSlice.forEachIndexed { idx, part ->
                            Text(
                                text = part.trim(),
                                style = MaterialTheme.typography.bodySmall.copy(lineHeight = 19.sp),
                                color = colors.onSurfaceVariant.copy(
                                    alpha = if (isLive && idx == visibleSlice.lastIndex) 0.92f else 0.78f,
                                ),
                            )
                        }
                    }
                }
                if (parts.size > 4 || totalChars > 480) {
                    Row(
                        modifier = Modifier
                            .clickable(role = Role.Button) { sheetOpen = true }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.reasoning_open_full),
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.primary,
                        )
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = null,
                            tint = colors.primary,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                }
            }
        }
    }

    if (sheetOpen) {
        val totalLines = remember(parts) { parts.sumOf { it.count { c -> c == '\n' } + 1 } + parts.size }
        val sheetTier = remember(totalChars, totalLines) {
            estimateMarkdownSheetTier(totalChars, totalLines)
        }
        ChatDetailSheet(
            title = stringResource(R.string.reasoning_summary),
            subtitle = if (parts.size > 1) stringResource(R.string.reasoning_thoughts_count, parts.size) else null,
            onDismiss = { sheetOpen = false },
            heightTier = sheetTier,
            showHeaderDivider = true,
        ) {
            CompositionLocalProvider(LocalOverscrollFactory provides null) {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(parts.size) { index ->
                        SelectionContainer {
                            Text(
                                text = parts[index].trim(),
                                style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp),
                                color = colors.onSurface.copy(alpha = 0.88f),
                            )
                        }
                    }
                }
            }
        }
    }
}
