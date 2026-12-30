package com.remodex.mobile.ui.turn

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.remodex.mobile.R
import com.remodex.mobile.core.model.CodexMessage
import com.remodex.mobile.core.model.CodexMessageKind
import com.remodex.mobile.core.model.CommandActivity
import com.remodex.mobile.core.model.ExecutionStatus
import com.remodex.mobile.data.TurnTimelineRichContentCache

internal fun CodexMessage.isShellCommand(): Boolean {
    if (kind != CodexMessageKind.commandExecution || threadId.startsWith("antigravity:") ||
        itemId.orEmpty().endsWith(":compact")) return false
    val name = text.take(90).substringAfter('>').trim().lowercase()
    return name != "context compacted" && name != "context compaction" &&
        !name.startsWith("compacting context") && !name.startsWith("正在压缩上下文") && name != "已压缩上下文"
}

internal fun CodexMessage.displayActivity(): CommandActivity {
    commandActivity?.let { return it }
    // Older histories and rollout mirrors can lack parsed actions. Only use the executable.
    val line = CommandHumanizer.effectiveCommandLineForRules(text.take(512))
    return when (line.substringBefore(' ').substringAfterLast('/').lowercase()) {
        "cat", "head", "tail", "nl", "less", "more", "read_file", "get-content" -> CommandActivity.Read
        "ls", "dir", "tree", "list_dir", "get-childitem" -> CommandActivity.ListFiles
        "rg", "grep", "ag", "ack", "find", "fd", "select-string" -> CommandActivity.Search
        else -> CommandActivity.Run
    }
}

internal val CommandActivity.icon: ImageVector
    get() = when (this) {
        CommandActivity.Read -> Icons.Outlined.Description
        CommandActivity.Search -> Icons.Outlined.Search
        CommandActivity.ListFiles -> Icons.Outlined.FolderOpen
        CommandActivity.Run -> Icons.Outlined.Terminal
    }

internal val CommandActivity.label: Int
    get() = when (this) {
        CommandActivity.Read -> R.string.command_activity_read
        CommandActivity.Search -> R.string.command_activity_search
        CommandActivity.ListFiles -> R.string.command_activity_list
        CommandActivity.Run -> R.string.command_activity_run
    }

@Composable
internal fun CommandActivity.actionTitle(status: ExecutionStatus): String {
    if (status == ExecutionStatus.Completed || status == ExecutionStatus.Running) {
        val running = status == ExecutionStatus.Running
        return stringResource(when (this) {
            CommandActivity.Read -> if (running) R.string.command_reading else R.string.command_read
            CommandActivity.ListFiles -> if (running) R.string.command_listing else R.string.command_listed
            CommandActivity.Search -> if (running) R.string.command_searching else R.string.command_searched
            CommandActivity.Run -> if (running) R.string.turn_timeline_command_running else R.string.turn_timeline_command_completed
        })
    }
    val action = stringResource(label)
    val state = if (status == ExecutionStatus.Failed) R.string.turn_timeline_command_failed else R.string.turn_timeline_command_stopped
    return if (this == CommandActivity.Run) stringResource(state) else "$action · ${stringResource(state)}"
}

internal data class CommandSummary(
    val counts: Map<CommandActivity, Int>,
    val running: Int,
    val failures: Int,
    val stopped: Int,
) {
    val total = counts.values.sum()
    val icon get() = (counts.keys.singleOrNull() ?: CommandActivity.Run).icon
}

internal fun commandSummary(messages: List<CodexMessage>): CommandSummary? {
    val counts = linkedMapOf<CommandActivity, Int>()
    var running = 0
    var failures = 0
    var stopped = 0
    for (message in messages) {
        if (!message.isShellCommand()) continue
        val action = message.displayActivity()
        counts[action] = (counts[action] ?: 0) + 1
        when (mapExecutionStatusFromPreview(TurnTimelineRichContentCache.parseCommandExecution(message))) {
            ExecutionStatus.Running -> running++
            ExecutionStatus.Failed -> failures++
            ExecutionStatus.Cancelled -> stopped++
            ExecutionStatus.Completed -> Unit
        }
    }
    return if (counts.isEmpty()) null else CommandSummary(counts, running, failures, stopped)
}

@Composable
internal fun CommandSummary.title(): String {
    val count = if (running > 0) running else total
    val text = pluralStringResource(
        if (running > 0) R.plurals.command_activity_running else R.plurals.command_activity_finished,
        count, count,
    )
    return buildList {
        add(text)
        if (running in 1 until total) add(stringResource(R.string.command_activity_progress, total - running, total))
        if (failures > 0) add(stringResource(R.string.command_activity_failed, failures))
        if (stopped > 0) add(stringResource(R.string.command_activity_stopped, stopped))
    }.joinToString(" · ")
}
