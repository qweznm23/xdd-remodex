package com.remodex.mobile.ui.turn

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.remodex.mobile.R
import com.remodex.mobile.core.error.CodexServiceError
import com.remodex.mobile.core.model.JSONValue
import com.remodex.mobile.data.CodexRepository
import com.remodex.mobile.ui.shared.DialogConfirmButton
import com.remodex.mobile.ui.theme.RemodexAlertDialog
import com.remodex.mobile.ui.theme.RemodexModalBottomSheet
import com.remodex.mobile.ui.theme.RemodexSheetDetent
import com.remodex.mobile.ui.theme.RemodexSheetScaffold
import com.remodex.mobile.ui.theme.conversationColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal enum class AntigravityTaskExecutionMode {
    Foreground,
    Background,
}

internal data class AntigravityRunningTask(
    val taskId: String,
    val stepIndex: Int?,
    val toolName: String,
    val toolSummary: String,
    val description: String,
    val startedAtMs: Long?,
    val isDaemon: Boolean,
    val mode: AntigravityTaskExecutionMode,
    val hasLog: Boolean,
) {
    val displayTitle: String
        get() =
            toolSummary.trim().takeIf { it.isNotEmpty() }
                ?: description.lineSequence().firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
                ?: toolName.ifBlank { "run_command" }

    fun effectiveMode(isThreadRunning: Boolean): AntigravityTaskExecutionMode =
        if (!isDaemon && isThreadRunning && mode == AntigravityTaskExecutionMode.Foreground) {
            AntigravityTaskExecutionMode.Foreground
        } else {
            AntigravityTaskExecutionMode.Background
        }
}

internal data class AntigravityRunningTasksSummary(
    val totalCount: Int,
    val foregroundCount: Int,
    val backgroundCount: Int,
    val leadTitle: String?,
)

internal fun parseAntigravityRunningTasks(raw: JSONValue?): List<AntigravityRunningTask> {
    val array = raw?.arrayValue ?: return emptyList()
    return array.mapNotNull { entry ->
        val obj = entry.objectValue ?: return@mapNotNull null
        val stepIndex = obj["stepIndex"]?.longValue?.toInt()
        val taskId =
            obj["taskId"]?.stringValue?.trim()?.takeIf { it.isNotEmpty() }
                ?: stepIndex?.let { "step-$it" }
                ?: return@mapNotNull null
        val isDaemon = obj["isDaemon"]?.boolValue == true
        val mode =
            when (obj["mode"]?.stringValue?.trim()?.lowercase()) {
                "foreground" -> if (isDaemon) AntigravityTaskExecutionMode.Background else AntigravityTaskExecutionMode.Foreground
                else -> AntigravityTaskExecutionMode.Background
            }
        AntigravityRunningTask(
            taskId = taskId,
            stepIndex = stepIndex,
            toolName = obj["toolName"]?.stringValue?.trim().orEmpty().ifBlank { "run_command" },
            toolSummary = obj["toolSummary"]?.stringValue?.trim().orEmpty(),
            description = obj["description"]?.stringValue?.trim().orEmpty(),
            startedAtMs = obj["startedAtMs"]?.longValue ?: obj["startedAtMs"]?.doubleValue?.toLong(),
            isDaemon = isDaemon,
            mode = mode,
            hasLog = obj["hasLog"]?.boolValue == true,
        )
    }
}

internal fun summarizeAntigravityRunningTasks(
    tasks: List<AntigravityRunningTask>,
    isThreadRunning: Boolean,
): AntigravityRunningTasksSummary {
    if (tasks.isEmpty()) {
        return AntigravityRunningTasksSummary(
            totalCount = 0,
            foregroundCount = 0,
            backgroundCount = 0,
            leadTitle = null,
        )
    }
    var foregroundCount = 0
    var backgroundCount = 0
    for (task in tasks) {
        if (task.effectiveMode(isThreadRunning) == AntigravityTaskExecutionMode.Foreground) {
            foregroundCount++
        } else {
            backgroundCount++
        }
    }
    val ordered =
        tasks.sortedBy { task ->
            if (task.effectiveMode(isThreadRunning) == AntigravityTaskExecutionMode.Foreground) 0 else 1
        }
    return AntigravityRunningTasksSummary(
        totalCount = tasks.size,
        foregroundCount = foregroundCount,
        backgroundCount = backgroundCount,
        leadTitle = ordered.firstOrNull()?.displayTitle?.takeIf { it.isNotBlank() },
    )
}

@Composable
internal fun AntigravityBackgroundTasksAccessory(
    repository: CodexRepository,
    threadId: String,
    ready: Boolean,
    isThreadRunning: Boolean,
    modifier: Modifier = Modifier,
) {
    if (!threadId.startsWith("antigravity:")) return

    val scope = rememberCoroutineScope()
    var tasks by remember(repository, threadId) { mutableStateOf<List<AntigravityRunningTask>>(emptyList()) }
    var unsupported by remember(repository, threadId) { mutableStateOf(false) }
    var showSheet by remember(threadId) { mutableStateOf(false) }
    var refreshRevision by remember(repository, threadId) { mutableIntStateOf(0) }
    var taskLogs by remember(repository, threadId) { mutableStateOf<Map<String, TaskLogPreview>>(emptyMap()) }
    var loadingLogTaskId by remember(threadId) { mutableStateOf<String?>(null) }
    var stoppingTaskId by remember(threadId) { mutableStateOf<String?>(null) }
    var sheetError by remember(threadId) { mutableStateOf<String?>(null) }

    suspend fun refreshTasks(logTaskId: String? = null) {
        if (!ready || unsupported) return
        try {
            val params = buildMap<String, JSONValue> {
                put("threadId", JSONValue.Str(threadId))
                if (!logTaskId.isNullOrBlank()) {
                    put("logTaskId", JSONValue.Str(logTaskId))
                }
            }
            val result = repository.sendRequest("remodex/antigravity/backgroundTasks/read", JSONValue.Obj(params))
                .result?.objectValue ?: return
            tasks = parseAntigravityRunningTasks(result["tasks"])
            val activeIds = tasks.mapTo(hashSetOf()) { it.taskId }
            taskLogs = taskLogs.filterKeys { it in activeIds }
            val logObj = result["taskLog"]?.objectValue
            if (logObj != null && !logTaskId.isNullOrBlank()) {
                val resolvedId = logObj["taskId"]?.stringValue?.trim()?.takeIf { it.isNotEmpty() } ?: logTaskId
                taskLogs = taskLogs + (
                    resolvedId to TaskLogPreview(
                        content = logObj["content"]?.stringValue.orEmpty(),
                        truncated = logObj["truncated"]?.boolValue == true,
                    )
                )
            }
            if (logTaskId != null) sheetError = null
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: Exception) {
            val rpc = (failure as? CodexServiceError.RpcFailure)?.rpcError
            val errorCode = rpc?.data?.objectValue?.get("errorCode")?.stringValue
            if (rpc?.code == -32601 || errorCode == "UNSUPPORTED_METHOD") {
                unsupported = true
            } else if (logTaskId != null) {
                sheetError = formatTurnSendError(failure)
            }
        }
    }

    LaunchedEffect(repository, threadId, ready, unsupported) {
        if (!ready || unsupported) return@LaunchedEffect
        val listener = launch {
            repository.conversationEvents.collect { (method, params) ->
                if (params["threadId"]?.stringValue != threadId) return@collect
                when (method) {
                    "thread/backgroundTasks/updated" -> {
                        refreshRevision++
                        tasks = parseAntigravityRunningTasks(params["tasks"])
                        val activeIds = tasks.mapTo(hashSetOf()) { it.taskId }
                        taskLogs = taskLogs.filterKeys { it in activeIds }
                    }
                    "turn/started", "turn/completed" -> {
                        refreshTasks()
                    }
                }
            }
        }
        val initialRevision = refreshRevision
        refreshTasks()
        if (refreshRevision == initialRevision && tasks.isEmpty()) {
            sheetError = null
        }
        listener.join()
    }

    LaunchedEffect(ready, isThreadRunning, unsupported, showSheet) {
        if (ready && !unsupported) {
            refreshTasks()
        }
    }

    if (tasks.isNotEmpty()) {
        val summary = remember(tasks, isThreadRunning) {
            summarizeAntigravityRunningTasks(tasks, isThreadRunning)
        }
        val summaryLabel =
            when {
                summary.foregroundCount > 0 && summary.backgroundCount > 0 ->
                    stringResource(
                        R.string.agy_bg_tasks_mixed_summary,
                        summary.totalCount,
                        summary.foregroundCount,
                        summary.backgroundCount,
                    )
                summary.foregroundCount == 1 && !summary.leadTitle.isNullOrBlank() ->
                    stringResource(R.string.agy_bg_tasks_foreground_with_title, summary.foregroundCount, summary.leadTitle)
                summary.foregroundCount > 0 ->
                    stringResource(R.string.agy_bg_tasks_foreground_single, summary.foregroundCount)
                summary.backgroundCount == 1 && !summary.leadTitle.isNullOrBlank() ->
                    stringResource(R.string.agy_bg_tasks_background_with_title, summary.backgroundCount, summary.leadTitle)
                else ->
                    stringResource(R.string.agy_bg_tasks_background_single, summary.backgroundCount)
            }
        val colors = MaterialTheme.colorScheme
        val dotColor = if (summary.foregroundCount > 0) colors.primary else colors.tertiary
        val singleElapsedStart = if (tasks.size == 1) tasks.firstOrNull()?.startedAtMs else null

        Surface(
            onClick = {
                sheetError = null
                showSheet = true
            },
            modifier =
                modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 2.dp)
                    .semantics { role = Role.Button },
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
                    text = summaryLabel,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (singleElapsedStart != null) {
                    TaskElapsedLabel(startedAtMs = singleElapsedStart)
                }
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = colors.onSurfaceVariant,
                )
            }
        }
    }

    if (showSheet && tasks.isNotEmpty()) {
        AntigravityBackgroundTasksSheet(
            tasks = tasks,
            isThreadRunning = isThreadRunning,
            taskLogs = taskLogs,
            loadingLogTaskId = loadingLogTaskId,
            stoppingTaskId = stoppingTaskId,
            error = sheetError,
            onDismiss = { showSheet = false },
            onToggleLog = { task ->
                if (task.taskId in taskLogs) {
                    taskLogs = taskLogs - task.taskId
                } else {
                    loadingLogTaskId = task.taskId
                    scope.launch {
                        try {
                            refreshTasks(logTaskId = task.taskId)
                        } finally {
                            if (loadingLogTaskId == task.taskId) loadingLogTaskId = null
                        }
                    }
                }
            },
            onRefreshLog = { task ->
                loadingLogTaskId = task.taskId
                scope.launch {
                    try {
                        refreshTasks(logTaskId = task.taskId)
                    } finally {
                        if (loadingLogTaskId == task.taskId) loadingLogTaskId = null
                    }
                }
            },
            onStopTask = { task ->
                val stepIdx = task.stepIndex ?: return@AntigravityBackgroundTasksSheet
                stoppingTaskId = task.taskId
                sheetError = null
                scope.launch {
                    try {
                        val params = JSONValue.Obj(
                            mapOf(
                                "threadId" to JSONValue.Str(threadId),
                                "taskId" to JSONValue.Str(task.taskId),
                                "stepIndex" to JSONValue.NumLong(stepIdx.toLong()),
                            ),
                        )
                        val result = repository.sendRequest("remodex/antigravity/backgroundTasks/stop", params)
                            .result?.objectValue
                        if (result != null) {
                            tasks = parseAntigravityRunningTasks(result["tasks"])
                            if (tasks.isEmpty()) {
                                showSheet = false
                            }
                        }
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (failure: Exception) {
                        sheetError = formatTurnSendError(failure)
                    } finally {
                        if (stoppingTaskId == task.taskId) stoppingTaskId = null
                    }
                }
            },
        )
    }
}

private data class TaskLogPreview(
    val content: String,
    val truncated: Boolean,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AntigravityBackgroundTasksSheet(
    tasks: List<AntigravityRunningTask>,
    isThreadRunning: Boolean,
    taskLogs: Map<String, TaskLogPreview>,
    loadingLogTaskId: String?,
    stoppingTaskId: String?,
    error: String?,
    onDismiss: () -> Unit,
    onToggleLog: (AntigravityRunningTask) -> Unit,
    onRefreshLog: (AntigravityRunningTask) -> Unit,
    onStopTask: (AntigravityRunningTask) -> Unit,
) {
    var confirmStopTarget by remember { mutableStateOf<AntigravityRunningTask?>(null) }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()

    RemodexModalBottomSheet(
        onDismissRequest = onDismiss,
        detent = RemodexSheetDetent.Expandable,
    ) {
        RemodexSheetScaffold(
            title = stringResource(R.string.agy_bg_tasks_sheet_title, tasks.size),
            showHeaderDivider = listState.canScrollBackward,
        ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            error?.takeIf { it.isNotBlank() }?.let { message ->
                item(key = "bg-tasks-error") {
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            items(tasks, key = { it.taskId }) { task ->
                val effectiveMode = task.effectiveMode(isThreadRunning)
                val badgeText =
                    when {
                        effectiveMode == AntigravityTaskExecutionMode.Foreground ->
                            stringResource(R.string.agy_bg_tasks_mode_foreground)
                        task.isDaemon ->
                            stringResource(R.string.agy_bg_tasks_mode_daemon)
                        else ->
                            stringResource(R.string.agy_bg_tasks_mode_background)
                    }
                val colors = MaterialTheme.colorScheme
                val (badgeContainer, badgeContent) =
                    if (effectiveMode == AntigravityTaskExecutionMode.Foreground) {
                        colors.primaryContainer to colors.onPrimaryContainer
                    } else {
                        colors.secondaryContainer to colors.onSecondaryContainer
                    }
                val logPreview = taskLogs[task.taskId]
                val isLoadingLog = loadingLogTaskId == task.taskId
                val isStopping = stoppingTaskId == task.taskId

                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = colors.surfaceContainerLow,
                    border = BorderStroke(0.5.dp, colors.outlineVariant.copy(alpha = 0.45f)),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = badgeContainer,
                                contentColor = badgeContent,
                            ) {
                                Text(
                                    text = badgeText,
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                            if (task.startedAtMs != null) {
                                TaskElapsedLabel(startedAtMs = task.startedAtMs)
                            }
                        }
                        Text(
                            text = task.displayTitle,
                            style = MaterialTheme.typography.titleSmall,
                            color = colors.onSurface,
                        )
                        if (task.description.isNotBlank() && task.description != task.displayTitle) {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(8.dp),
                                color = colors.surfaceContainerHighest.copy(alpha = 0.6f),
                            ) {
                                Text(
                                    text = task.description,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    color = colors.onSurfaceVariant,
                                )
                            }
                        }
                        if (isLoadingLog) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                        if (logPreview != null) {
                            Surface(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .heightIn(max = 220.dp),
                                shape = RoundedCornerShape(8.dp),
                                color = colors.surfaceContainerHighest,
                            ) {
                                Box(
                                    modifier =
                                        Modifier
                                            .horizontalScroll(rememberScrollState())
                                            .padding(horizontal = 10.dp, vertical = 8.dp),
                                ) {
                                    Text(
                                        text = logPreview.content.ifBlank { stringResource(R.string.agy_bg_tasks_output_empty) },
                                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                        color = colors.onSurface,
                                    )
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (task.hasLog) {
                                if (logPreview != null) {
                                    TextButton(
                                        enabled = !isLoadingLog && !isStopping,
                                        onClick = { onRefreshLog(task) },
                                    ) {
                                        Text(stringResource(R.string.agy_bg_tasks_refresh_output))
                                    }
                                    TextButton(
                                        enabled = !isLoadingLog && !isStopping,
                                        onClick = { onToggleLog(task) },
                                    ) {
                                        Text(stringResource(R.string.agy_bg_tasks_hide_output))
                                    }
                                } else {
                                    TextButton(
                                        enabled = !isLoadingLog && !isStopping,
                                        onClick = { onToggleLog(task) },
                                    ) {
                                        Text(stringResource(R.string.agy_bg_tasks_view_output))
                                    }
                                }
                            }
                            if (task.stepIndex != null) {
                                TextButton(
                                    enabled = stoppingTaskId == null,
                                    onClick = { confirmStopTarget = task },
                                ) {
                                    Text(
                                        text = stringResource(
                                            if (isStopping) R.string.agy_bg_tasks_stopping else R.string.agy_bg_tasks_stop,
                                        ),
                                        color = if (stoppingTaskId == null) colors.error else colors.onSurfaceVariant,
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

    confirmStopTarget?.let { target ->
        RemodexAlertDialog(
            onDismissRequest = { confirmStopTarget = null },
            title = { Text(stringResource(R.string.agy_bg_tasks_stop_confirm_title)) },
            text = {
                Text(stringResource(R.string.agy_bg_tasks_stop_confirm_body, target.displayTitle))
            },
            confirmButton = {
                DialogConfirmButton(
                    destructive = true,
                    onClick = {
                        confirmStopTarget = null
                        onStopTask(target)
                    },
                ) {
                    Text(stringResource(R.string.agy_bg_tasks_stop_confirm_action))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmStopTarget = null }) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }
}

@Composable
private fun TaskElapsedLabel(startedAtMs: Long, modifier: Modifier = Modifier) {
    val visible = LocalTimelineRenderingEnabled.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val elapsedMs by produceState(
        initialValue = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L),
        startedAtMs,
        visible,
        lifecycle,
    ) {
        if (!visible) return@produceState
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = (System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L)
                delay(1000L)
            }
        }
    }
    val seconds = elapsedMs / 1000L
    val label =
        when {
            seconds < 60 -> stringResource(R.string.turn_elapsed_seconds, seconds)
            seconds < 3600 -> stringResource(R.string.turn_elapsed_minutes, seconds / 60, seconds % 60)
            else -> stringResource(R.string.turn_elapsed_hours, seconds / 3600, seconds / 60 % 60, seconds % 60)
        }
    Text(
        text = label,
        modifier = modifier,
        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        softWrap = false,
    )
}
