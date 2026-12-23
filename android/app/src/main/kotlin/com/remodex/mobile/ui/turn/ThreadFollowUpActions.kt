package com.remodex.mobile.ui.turn

import com.remodex.mobile.ui.theme.RemodexAlertDialog
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.remodex.mobile.R
import com.remodex.mobile.data.CodexRepository
import com.remodex.mobile.data.ThreadFollowUp
import com.remodex.mobile.ui.theme.conversationColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@Composable
internal fun ThreadFollowUpActions(repository: CodexRepository, threadId: String, onError: (String) -> Unit) {
    val flow = remember(repository, threadId) { repository.threadFollowUps.map { it[threadId].orEmpty() }.distinctUntilChanged() }
    val rows by flow.collectAsStateWithLifecycle(emptyList())
    var selected by remember(threadId) { mutableStateOf<String?>(null) }
    var busy by remember(threadId) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun perform(row: ThreadFollowUp) {
        if (busy) return
        busy = true
        scope.launch {
            try { repository.performFollowUp(threadId, row); selected = null }
            catch (cancel: CancellationException) { throw cancel }
            catch (failure: Exception) {
                android.util.Log.e("RemodexFollowUp", if (row.review) "guardian retry" else "stream continuation", failure)
                onError(formatTurnSendError(failure))
            } finally { busy = false }
        }
    }
    val visible = rows.filter { it.status != "approved" && (it.review || it.canAct) }
    val colors = MaterialTheme.colorScheme
    for (row in visible) {
        val title = stringResource(when (row.status) {
            "denied" -> R.string.review_denied
            "inProgress" -> R.string.review_running
            "timedOut", "aborted" -> R.string.review_stopped
            "failed" -> R.string.stream_interrupted
            else -> R.string.review_details
        })
        val dotColor = when (row.status) {
            "denied", "failed" -> colors.error
            "inProgress" -> colors.primary
            else -> colors.onSurfaceVariant
        }
        Surface(
            onClick = { selected = row.id },
            enabled = !busy,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 2.dp),
            shape = RoundedCornerShape(14.dp),
            color = colors.conversationColors().dialog,
            contentColor = colors.onSurface,
            border = BorderStroke(0.75.dp, colors.outlineVariant.copy(alpha = 0.65f)),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 40.dp)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    modifier = Modifier.size(8.dp),
                    shape = CircleShape,
                    color = dotColor,
                ) {}
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        if (selected == row.id) RemodexAlertDialog(onDismissRequest = { selected = null },
            title = { Text(title) }, text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (row.actionText.isNotEmpty()) Text(row.actionText)
                    if (row.detail.isNotEmpty()) Text(row.detail)
                }
            }, confirmButton = {
                if (row.canAct) TextButton(enabled = !busy, onClick = { perform(row) }) {
                    Text(stringResource(if (row.review) R.string.review_allow_retry else R.string.stream_continue))
                }
            }, dismissButton = { TextButton(onClick = { selected = null }) { Text(stringResource(android.R.string.cancel)) } })
    }
}
