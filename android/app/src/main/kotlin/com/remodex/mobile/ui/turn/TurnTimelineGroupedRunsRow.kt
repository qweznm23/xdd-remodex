package com.remodex.mobile.ui.turn

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.remodex.mobile.R
import com.remodex.mobile.core.model.CodexMessage
import com.remodex.mobile.core.model.CommandExecutionDetails

/**
 * Collapsed header + optional stack of [TurnMessageRow] for a long run of identical tool rows.
 */
@Composable
internal fun TurnTimelineGroupedRunsRow(
    groupKey: String,
    collapsedTitle: String,
    messages: List<CodexMessage>,
    commandExecutionDetailsByItemId: Map<String, CommandExecutionDetails>,
    modifier: Modifier = Modifier,
) {
    var expanded by rememberSaveable(groupKey) { mutableStateOf(false) }
    val expandLabel = stringResource(R.string.turn_timeline_group_toggle_expand_cd, messages.size)
    val collapseLabel = stringResource(R.string.turn_timeline_group_toggle_collapse_cd)
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        TimelineDisclosureButton(collapsedTitle, expanded, { expanded = !expanded }, if (expanded) collapseLabel else expandLabel)
        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                for (msg in messages) {
                    TurnMessageRow(
                        message = msg,
                        commandExecutionDetails = msg.itemId?.let { commandExecutionDetailsByItemId[it] },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Composable
internal fun CommandGroupRow(
    groupKey: String,
    messages: List<CodexMessage>,
    commandExecutionDetailsByItemId: Map<String, CommandExecutionDetails>,
) {
    var open by rememberSaveable(groupKey) { mutableStateOf(false) }
    val summary = remember(messages) { commandSummary(messages) }
    val title = summary?.title() ?: stringResource(R.string.turn_timeline_group_executed_commands)
    CommandSummaryRow(summary, title, onClick = { open = true })
    if (open) {
        ChatDetailSheet(title, onDismiss = { open = false }) {
            LazyColumn(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
                items(messages, key = { it.id }) { message ->
                    TurnCommandExecutionCard(
                        message = message,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        details = message.itemId?.let(commandExecutionDetailsByItemId::get),
                    )
                }
            }
        }
    }
}

@Composable
internal fun CommandSummaryRow(
    summary: CommandSummary?,
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    TimelineActionRow(
        modifier = modifier,
        onClick = onClick,
        leading = {
            Icon(summary?.icon ?: Icons.Outlined.Terminal, null, Modifier.size(18.dp),
                tint = if ((summary?.failures ?: 0) > 0) colors.error else colors.onSurfaceVariant)
        },
        trailing = { Icon(Icons.Rounded.ChevronRight, null, Modifier.size(18.dp)) },
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(title, modifier = Modifier.align(Alignment.CenterVertically), style = MaterialTheme.typography.bodyMedium)
            if (summary != null && summary.counts.size > 1) {
                FlowRow(
                    modifier = Modifier.align(Alignment.CenterVertically),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    for ((type, count) in summary.counts) {
                        val label = stringResource(type.label)
                        Row(
                            Modifier.clearAndSetSemantics { contentDescription = "$label $count" },
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(type.icon, null, Modifier.size(14.dp), tint = colors.onSurfaceVariant)
                            Text(count.toString(), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}
