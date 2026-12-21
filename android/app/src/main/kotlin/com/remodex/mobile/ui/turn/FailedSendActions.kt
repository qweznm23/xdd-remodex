package com.remodex.mobile.ui.turn

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.remodex.mobile.R
import com.remodex.mobile.core.model.CodexMessage
import com.remodex.mobile.core.model.CodexCollaborationModeKind
import com.remodex.mobile.ui.theme.RemodexAlertDialog

internal fun CodexMessage.unsentDraft(): MissingThreadDraft {
    val saved = retryContext
    return MissingThreadDraft(text, attachments, saved?.skills.orEmpty(), saved?.mentions.orEmpty(),
        plan = saved?.mode == CodexCollaborationModeKind.plan, composerText = saved?.composerText,
        files = saved?.files.orEmpty())
}

@Composable
internal fun FailedSendActions(
    message: CodexMessage,
    enabled: Boolean,
    onRetry: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    var confirming by remember(message.threadId, message.id) { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(enabled = enabled, onClick = onRetry) { Text(stringResource(R.string.failed_send_retry)) }
        IconButton(enabled = enabled, onClick = onEdit) {
            Icon(Icons.Outlined.Edit, stringResource(R.string.failed_send_edit), Modifier.size(19.dp))
        }
        IconButton(enabled = enabled, onClick = { confirming = true }) {
            Icon(Icons.Outlined.Delete, stringResource(R.string.failed_send_delete), Modifier.size(19.dp))
        }
    }
    if (confirming) RemodexAlertDialog(
        onDismissRequest = { confirming = false },
        title = { Text(stringResource(R.string.failed_send_delete_title)) },
        text = { Text(stringResource(R.string.failed_send_delete_detail)) },
        dismissButton = { TextButton(onClick = { confirming = false }) { Text(stringResource(R.string.turn_feedback_cancel)) } },
        confirmButton = {
            TextButton(
                enabled = enabled,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                onClick = { confirming = false; onDelete() },
            ) { Text(stringResource(R.string.failed_send_confirm)) }
        },
    )
}
