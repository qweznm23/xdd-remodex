package com.remodex.mobile.ui.turn

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.AddComment
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.remodex.mobile.R
import com.remodex.mobile.ui.theme.CodeFontFamily
import com.remodex.mobile.ui.theme.LocalSheetClose
import com.remodex.mobile.ui.theme.RemodexModalBottomSheet
import com.remodex.mobile.ui.theme.RemodexSheetDetent
import com.remodex.mobile.ui.theme.RemodexSheetScaffold
import java.util.UUID

/**
 * Single staged review comment attached to a previewed file or artifact.
 */
data class ArtifactReviewComment(
    val id: String = UUID.randomUUID().toString(),
    val location: String = "",
    val comment: String,
)

/**
 * Formats staged comments into a single concise Markdown review prompt so the agent receives
 * all feedback in one turn instead of fragmented messages.
 */
internal fun formatBatchReviewMessage(
    filePath: String,
    comments: List<ArtifactReviewComment>,
): String {
    val cleanComments = comments.mapNotNull { entry ->
        val body = entry.comment.trim()
        if (body.isEmpty()) null else entry.copy(location = entry.location.trim(), comment = body)
    }
    if (cleanComments.isEmpty()) return ""
    val normalizedPath = filePath.trim().ifEmpty { "artifact" }
    return buildString {
        append("Review comments for `")
        append(normalizedPath)
        append("`:\n\n")
        cleanComments.forEachIndexed { index, entry ->
            append(index + 1)
            append(". ")
            if (entry.location.isNotEmpty()) {
                append("**[")
                append(entry.location)
                append("]** ")
            }
            append(entry.comment)
            if (index < cleanComments.lastIndex) append('\n')
        }
    }
}

@Composable
internal fun ArtifactReviewBar(
    comments: List<ArtifactReviewComment>,
    onReviewList: () -> Unit,
    onAddAnother: () -> Unit,
    onSendAll: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (comments.isEmpty()) return
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = if (comments.size == 1) {
                    stringResource(R.string.artifact_review_bar_count_single)
                } else {
                    stringResource(R.string.artifact_review_bar_count, comments.size)
                },
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onAddAnother, modifier = Modifier.size(34.dp)) {
                Icon(
                    imageVector = Icons.Outlined.AddComment,
                    contentDescription = stringResource(R.string.artifact_review_add_action),
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(18.dp),
                )
            }
            TextButton(onClick = onReviewList) {
                Text(stringResource(R.string.artifact_review_view_action))
            }
            Button(onClick = onSendAll) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.Send,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp).padding(end = 4.dp),
                )
                Text(stringResource(R.string.artifact_review_send_action))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ArtifactAddCommentSheet(
    filePath: String,
    onAdd: (ArtifactReviewComment) -> Unit,
    onDismiss: () -> Unit,
) {
    var location by remember { mutableStateOf("") }
    var comment by remember { mutableStateOf("") }
    RemodexModalBottomSheet(
        onDismissRequest = onDismiss,
        detent = RemodexSheetDetent.Compact,
    ) {
        val close = LocalSheetClose.current
        RemodexSheetScaffold(
            title = stringResource(R.string.artifact_review_dialog_title),
            subtitle = filePath.substringAfterLast('/'),
            footer = {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                ) {
                    TextButton(onClick = close) {
                        Text(stringResource(android.R.string.cancel))
                    }
                    Button(
                        enabled = comment.isNotBlank(),
                        onClick = {
                            val trimmed = comment.trim()
                            if (trimmed.isNotEmpty()) {
                                onAdd(ArtifactReviewComment(location = location.trim(), comment = trimmed))
                                close()
                            }
                        },
                    ) {
                        Text(stringResource(R.string.artifact_review_add_button))
                    }
                }
            },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = location,
                    onValueChange = { location = it },
                    label = { Text(stringResource(R.string.artifact_review_location_label)) },
                    placeholder = { Text(stringResource(R.string.artifact_review_location_placeholder)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = comment,
                    onValueChange = { comment = it },
                    label = { Text(stringResource(R.string.artifact_review_comment_label)) },
                    placeholder = { Text(stringResource(R.string.artifact_review_comment_placeholder)) },
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ArtifactReviewSummarySheet(
    filePath: String,
    comments: List<ArtifactReviewComment>,
    onRemove: (String) -> Unit,
    onClearAll: () -> Unit,
    onAddAnother: () -> Unit,
    onSendAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    val scrollState = rememberScrollState()
    RemodexModalBottomSheet(
        onDismissRequest = onDismiss,
        detent = RemodexSheetDetent.Expandable,
    ) {
        val close = LocalSheetClose.current
        RemodexSheetScaffold(
            title = stringResource(R.string.artifact_review_sheet_title),
            subtitle = filePath,
            showHeaderDivider = scrollState.value > 0,
            headerActions = if (comments.isNotEmpty()) {
                {
                    TextButton(onClick = {
                        onClearAll()
                        close()
                    }) {
                        Text(stringResource(R.string.artifact_review_clear_all))
                    }
                }
            } else {
                null
            },
            footer = {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                ) {
                    FilledTonalButton(onClick = onAddAnother) {
                        Icon(
                            Icons.Outlined.AddComment,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp).padding(end = 4.dp),
                        )
                        Text(stringResource(R.string.artifact_review_add_button))
                    }
                    Button(
                        enabled = comments.isNotEmpty(),
                        onClick = {
                            onSendAll()
                            close()
                        },
                    ) {
                        Text(
                            if (comments.size == 1) {
                                stringResource(R.string.artifact_review_send_single)
                            } else {
                                stringResource(R.string.artifact_review_send_all, comments.size)
                            },
                        )
                    }
                }
            },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(scrollState)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                comments.forEachIndexed { index, entry ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                val heading = if (entry.location.isNotBlank()) {
                                    "#${index + 1} · ${entry.location}"
                                } else {
                                    "#${index + 1}"
                                }
                                Text(
                                    text = heading,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Text(
                                    text = entry.comment,
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                            IconButton(
                                onClick = { onRemove(entry.id) },
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.DeleteOutline,
                                    contentDescription = stringResource(R.string.artifact_review_remove_cd),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
