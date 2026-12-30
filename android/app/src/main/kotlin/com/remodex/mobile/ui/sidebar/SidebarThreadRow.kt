package com.remodex.mobile.ui.sidebar

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.composables.icons.lucide.R as LucideR
import com.remodex.mobile.R
import com.remodex.mobile.core.model.CodexThread
import com.remodex.mobile.core.model.CodexThreadSyncState
import com.remodex.mobile.core.model.JSONValue
import com.remodex.mobile.ui.turn.ModelBrand
import com.remodex.mobile.ui.turn.QuestionReplyIndicator

data class SidebarActiveChatMetadata(
    val branch: String? = null,
    val additions: Int? = null,
    val deletions: Int? = null,
    val model: String? = null,
)

internal fun resolveSidebarThreadBrand(
    thread: CodexThread,
    activeMetadata: SidebarActiveChatMetadata? = null,
    selected: Boolean = false,
): ModelBrand {
    if (!thread.id.startsWith("antigravity:")) return ModelBrand.OpenAi
    val candidateModel = (if (selected) activeMetadata?.model else null)
        ?.takeIf { it.isNotBlank() }
        ?: thread.model
        ?: thread.metadata?.get("model")?.stringValue
        ?: thread.metadata?.get("selectedModel")?.stringValue
    if (candidateModel?.contains("claude", ignoreCase = true) == true) {
        return ModelBrand.Claude
    }
    return ModelBrand.Gemini
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SidebarThreadRow(
    thread: CodexThread,
    selected: Boolean,
    projectLabel: String? = null,
    isRunning: Boolean,
    activeMetadata: SidebarActiveChatMetadata? = null,
    onSelect: () -> Unit,
    onRenameRequest: (() -> Unit)? = null,
    onDeleteLocalRequest: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    onActionsRequest: (() -> Unit)? = null,
    isUnread: Boolean = false,
    needsAnswer: Boolean = false,
    hasQuestions: Boolean = false,
    onAnswerRequest: (() -> Unit)? = null,
    colors: SidebarColorPalette = rememberSidebarColorPalette(),
) {
    @Suppress("UNUSED_PARAMETER")
    val unusedDelete = onDeleteLocalRequest

    val activeTokens = if (selected) {
        remember(thread, activeMetadata, colors) { thread.activeMetadataTokens(colors, activeMetadata) }
    } else {
        emptyList()
    }
    val isArchived = thread.syncState == CodexThreadSyncState.archivedLocal
    val hasProjectSubtitle = !isArchived && !projectLabel.isNullOrBlank()
    val hasSupportingRow = isArchived || hasProjectSubtitle || activeTokens.isNotEmpty()

    val showQuestion = needsAnswer || hasQuestions
    val relativeTime = SidebarRelativeTimeFormatter.compactLabel(thread)
    val brand = remember(thread.id, thread.model, thread.metadata, activeMetadata?.model, selected) {
        resolveSidebarThreadBrand(thread, activeMetadata, selected)
    }

    val rowShape = RoundedCornerShape(12.dp)
    val containerColor by animateColorAsState(
        targetValue = if (selected) colors.selectedRow else Color.Transparent,
        animationSpec = tween(150),
        label = "SidebarRowBg",
    )
    val borderColor by animateColorAsState(
        targetValue = if (selected) colors.border.copy(alpha = 0.68f) else Color.Transparent,
        animationSpec = tween(150),
        label = "SidebarRowBorder",
    )
    val longPressAction = onActionsRequest ?: onRenameRequest

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = if (hasSupportingRow) 1.dp else 1.5.dp)
            .clip(rowShape)
            .background(containerColor, rowShape)
            .then(
                if (selected) {
                    Modifier.border(BorderStroke(0.75.dp, borderColor), rowShape)
                } else {
                    Modifier
                },
            )
            .combinedClickable(
                role = Role.Button,
                onClick = onSelect,
                onLongClickLabel = stringResource(R.string.sidebar_thread_actions_cd),
                onLongClick = longPressAction,
            )
            .semantics { this.selected = selected }
            .heightIn(min = if (hasSupportingRow) 52.dp else 48.dp)
            .padding(
                horizontal = 10.dp,
                vertical = if (hasSupportingRow) 8.dp else 12.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(2.5.dp, Alignment.CenterVertically),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SidebarThreadBrandIcon(
                brand = brand,
                selected = selected,
                colors = colors,
            )
            Text(
                text = thread.displayTitle,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = when {
                    selected || isUnread -> FontWeight.SemiBold
                    else -> FontWeight.Normal
                },
                color = if (selected || isUnread) colors.primaryText else colors.primaryText.copy(alpha = 0.90f),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
            if (relativeTime != null || showQuestion || isRunning || isUnread) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (showQuestion) QuestionReplyIndicator(onAnswerRequest ?: onSelect)
                    if (isRunning) SidebarThreadRunBadge(colors.secondaryText)
                    if (isUnread) {
                        val description = stringResource(R.string.sidebar_unread_badge)
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(colors.unread)
                                .semantics { contentDescription = description },
                        )
                    }
                    relativeTime?.let {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            color = if (selected) colors.secondaryText else colors.mutedText.copy(alpha = 0.80f),
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }

        if (hasSupportingRow) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 24.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                if (isArchived) {
                    Text(
                        text = stringResource(R.string.sidebar_thread_archived_hint),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.mutedText.copy(alpha = 0.82f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    if (hasProjectSubtitle) {
                        Icon(
                            painter = painterResource(
                                if (thread.isManagedWorktreeProject) {
                                    LucideR.drawable.lucide_ic_git_branch
                                } else {
                                    LucideR.drawable.lucide_ic_folder
                                },
                            ),
                            contentDescription = null,
                            tint = colors.mutedText.copy(alpha = 0.72f),
                            modifier = Modifier.size(11.dp),
                        )
                        Text(
                            text = projectLabel.orEmpty(),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.mutedText.copy(alpha = 0.86f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                    if (activeTokens.isNotEmpty()) {
                        val displayTokens = if (hasProjectSubtitle) activeTokens.take(3) else activeTokens.take(4)
                        displayTokens.forEachIndexed { idx, token ->
                            if (hasProjectSubtitle || idx > 0) {
                                Text(
                                    text = "·",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.mutedText.copy(alpha = 0.55f),
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                            Text(
                                text = token.text,
                                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                color = token.color,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SidebarThreadBrandIcon(
    brand: ModelBrand,
    selected: Boolean,
    colors: SidebarColorPalette,
) {
    val monoTint = if (selected) colors.primaryText.copy(alpha = 0.90f) else colors.mutedText.copy(alpha = 0.78f)
    Box(
        modifier = Modifier.size(16.dp),
        contentAlignment = Alignment.Center,
    ) {
        when (brand) {
            ModelBrand.Gemini -> {
                if (selected) {
                    Icon(
                        painter = painterResource(R.drawable.ic_model_gemini),
                        contentDescription = "Antigravity",
                        tint = Color.Unspecified,
                        modifier = Modifier.size(15.dp),
                    )
                } else {
                    Icon(
                        painter = painterResource(R.drawable.ic_model_gemini_mono),
                        contentDescription = "Antigravity",
                        tint = monoTint,
                        modifier = Modifier.size(14.5.dp),
                    )
                }
            }
            ModelBrand.Claude -> {
                Icon(
                    painter = painterResource(R.drawable.ic_model_claude),
                    contentDescription = "Claude",
                    tint = if (selected) Color.Unspecified else monoTint,
                    modifier = Modifier.size(14.5.dp),
                )
            }
            ModelBrand.OpenAi -> {
                Icon(
                    painter = painterResource(R.drawable.ic_model_openai),
                    contentDescription = "Codex",
                    tint = monoTint,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}

private data class SidebarMetadataToken(
    val text: String,
    val color: Color,
)

private fun CodexThread.activeMetadataTokens(
    colors: SidebarColorPalette,
    activeMetadata: SidebarActiveChatMetadata?,
): List<SidebarMetadataToken> {
    val tokens = mutableListOf<SidebarMetadataToken>()
    (
        activeMetadata?.branch?.trim()?.takeIf { it.isNotEmpty() }
            ?: firstMetadataString(
                "branch",
                "current",
                "currentBranch",
                "current_branch",
                "gitBranch",
                "git_branch",
                "headBranch",
                "head_branch",
            )
    )
        ?.let { tokens += SidebarMetadataToken(it, colors.secondaryText) }
    (
        activeMetadata?.additions
            ?: firstMetadataInt("additions", "added", "linesAdded", "lines_added", "insertions")
    )
        ?.takeIf { it > 0 }
        ?.let { tokens += SidebarMetadataToken("+$it", colors.green) }
    (
        activeMetadata?.deletions
            ?: firstMetadataInt("deletions", "deleted", "linesDeleted", "lines_deleted", "removals")
    )
        ?.takeIf { it > 0 }
        ?.let { tokens += SidebarMetadataToken("-$it", colors.red) }
    (
        activeMetadata?.model?.trim()?.takeIf { it.isNotEmpty() }
            ?: model?.trim()?.takeIf { it.isNotEmpty() }
            ?: firstMetadataString("model", "modelName", "model_name", "selectedModel", "selected_model")
    )?.let { tokens += SidebarMetadataToken(it.compactModelLabel(), colors.secondaryText) }
    return tokens
}

private fun CodexThread.firstMetadataString(vararg keys: String): String? {
    val meta = metadata ?: return null
    return keys.firstNotNullOfOrNull { key ->
        meta[key]?.stringValue?.trim()?.takeIf { it.isNotEmpty() }
    }
}

private fun CodexThread.firstMetadataInt(vararg keys: String): Int? {
    val meta = metadata ?: return null
    return keys.firstNotNullOfOrNull { key ->
        when (val value = meta[key]) {
            is JSONValue.NumLong -> value.value.toInt()
            is JSONValue.NumDouble -> value.value.toInt()
            is JSONValue.Str -> value.value.trim().toIntOrNull()
            else -> null
        }
    }
}

private fun String.compactModelLabel(): String {
    val cleaned =
        trim()
            .removePrefix("antigravity/")
            .removePrefix("gpt-")
            .replace("reasoning", "", ignoreCase = true)
            .trim('-', ' ')
    return cleaned.ifEmpty { trim() }
}
