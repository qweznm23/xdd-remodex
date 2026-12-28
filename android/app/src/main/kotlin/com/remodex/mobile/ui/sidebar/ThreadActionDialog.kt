package com.remodex.mobile.ui.sidebar

import android.util.Log
import com.remodex.mobile.core.error.CodexServiceError
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.remodex.mobile.R
import com.remodex.mobile.core.model.CodexThread
import com.remodex.mobile.data.CodexRepository
import com.remodex.mobile.data.ThreadHostAction
import com.remodex.mobile.services.ThreadBusyException
import com.remodex.mobile.services.ProjectArchiveFailure
import com.remodex.mobile.ui.shared.DialogConfirmButton
import com.remodex.mobile.ui.theme.RemodexAlertDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal data class PendingThreadAction(val thread: CodexThread, val action: ThreadHostAction)

internal data class ArchiveReport(val error: Exception, val titles: Map<String, String>)

@Composable
internal fun ArchiveReportContent(report: ArchiveReport) {
    val partial = report.error as? ProjectArchiveFailure
    if (partial != null) {
        Text(
            stringResource(R.string.archive_group_unknown, report.titles[partial.unconfirmed] ?: partial.unconfirmed),
            style = MaterialTheme.typography.titleSmall,
        )
    }
    Text(
        stringResource(threadActionError(partial?.cause ?: report.error)),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.error,
    )
    if (partial == null) return
    for ((label, ids) in listOf(R.string.archive_group_done to partial.confirmed,
        R.string.archive_group_remaining to partial.remaining)) {
        if (ids.isEmpty()) continue
        Text(stringResource(label, ids.size), style = MaterialTheme.typography.labelLarge)
        Text(
            ids.joinToString("\n") { "• " + (report.titles[it] ?: it) },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

internal fun threadActionError(error: Throwable): Int {
    val rpc = (error as? CodexServiceError.RpcFailure)?.rpcError
    val code = rpc?.data?.objectValue?.get("errorCode")?.stringValue
    return when {
        error is ThreadBusyException || code == "SESSION_BUSY" -> R.string.thread_action_running
        error is CodexServiceError.Disconnected || code == "NATIVE_OFFLINE" ||
            code == "NATIVE_OWNER_UNAVAILABLE" -> R.string.thread_action_offline
        code == "UNSUPPORTED_OPERATION" || rpc?.code == -32601 -> R.string.thread_action_unsupported
        code == "AMBIGUOUS_DESKTOP_OWNER" -> R.string.thread_action_owner
        code == "READ_STATE_CONFLICT" -> R.string.thread_action_stale
        code == "UNKNOWN_SESSION" || code == "NATIVE_SESSION_NOT_FOUND" ||
            error is CodexServiceError.ThreadRemovedOnServer -> R.string.thread_action_missing
        else -> R.string.thread_action_failed
    }
}

@Composable
internal fun ThreadActionDialog(
    repository: CodexRepository,
    pending: PendingThreadAction,
    deviceId: String?,
    running: Boolean,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var busy by remember(pending) { mutableStateOf(false) }
    var error by remember(pending) { mutableStateOf<Int?>(null) }
    val deleting = pending.action == ThreadHostAction.Delete
    RemodexAlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(if (deleting) R.string.thread_delete_title else R.string.thread_archive_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(pending.thread.displayTitle, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                Text(stringResource(if (deleting) R.string.thread_delete_message else R.string.thread_archive_message))
                val message = if (running) R.string.thread_action_running else error
                if (message != null) Text(stringResource(message), color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            DialogConfirmButton(
                destructive = deleting,
                enabled = deviceId != null && !busy && !running && error == null,
                onClick = {
                    if (busy || deviceId == null) return@DialogConfirmButton
                    busy = true
                    scope.launch {
                        try {
                            repository.performThreadAction(pending.thread.id, deviceId, pending.action)
                            onDismiss()
                        } catch (cancel: CancellationException) {
                            throw cancel
                        } catch (failure: Exception) {
                            Log.e("RemodexThread", "operation=${pending.action.method}", failure)
                            error = threadActionError(failure)
                        } finally {
                            busy = false
                        }
                    }
                },
            ) {
                Text(stringResource(when {
                    deleting && busy -> R.string.thread_deleting
                    deleting -> R.string.thread_delete_permanently
                    busy -> R.string.sidebar_project_archive_busy
                    else -> R.string.thread_archive
                }))
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) {
                Text(stringResource(if (error == null) android.R.string.cancel else android.R.string.ok))
            }
        },
    )
}
