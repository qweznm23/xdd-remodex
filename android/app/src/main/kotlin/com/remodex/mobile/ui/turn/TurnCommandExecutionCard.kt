package com.remodex.mobile.ui.turn

import com.remodex.mobile.ui.theme.CodeFontFamily
import android.content.ClipData
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.remodex.mobile.R
import com.remodex.mobile.core.model.CodexMessage
import com.remodex.mobile.core.model.CommandExecutionDetails
import com.remodex.mobile.data.TurnCommandExecutionPresentation
import com.remodex.mobile.data.TurnCommandExecutionPreviewMerge
import com.remodex.mobile.data.TurnTimelineRichContentCache
import com.remodex.mobile.ui.theme.isAgentLightChrome
import kotlinx.coroutines.launch

@Composable
internal fun TurnCommandExecutionCard(
    message: CodexMessage,
    @Suppress("UNUSED_PARAMETER") contentColor: Color,
    details: CommandExecutionDetails? = null,
    modifier: Modifier = Modifier,
) {
    val parsed = TurnTimelineRichContentCache.parseCommandExecution(message)
    val preview = TurnCommandExecutionPreviewMerge.merge(parsed, details)
    var showDetailSheet by rememberSaveable(message.id) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val activity = remember(message) { if (message.isShellCommand()) message.displayActivity() else null }
    val base = remember(preview, details) {
        TurnMarkdownRenderCache.toolExecutionUi(preview, details, context.resources)
    }
    val ui = if (activity == null) base else base.copy(
        title = activity.actionTitle(base.status),
        isExpandable = base.isExpandable || preview.command.isNotBlank(),
    )
    val accent =
        when {
            preview.isFailure -> colors.error
            preview.isRunning -> colors.onSecondaryContainer
            else -> colors.onPrimaryContainer
        }
    val onOpenDetails: (() -> Unit)? =
        if (ui.isExpandable) {
            { showDetailSheet = true }
        } else {
            null
        }

    ToolExecutionCard(
        ui = ui,
        activityIcon = activity?.icon,
        onClick = onOpenDetails,
        modifier = modifier.fillMaxWidth(),
    )

    if (showDetailSheet) {
        CommandExecutionDetailSheet(
            preview = preview,
            phaseLabel = ui.title,
            commandPreview = ui.commandPreview,
            accent = accent,
            onDismiss = { showDetailSheet = false },
        )
    }
}

@Composable
private fun CommandOutputBlock(output: String, language: String? = null) {
    val colors = MaterialTheme.colorScheme
    val isDark = !isAgentLightChrome()
    val highlighted = remember(output, language, isDark) {
        if (language != null) {
            CodeSyntaxHighlighter.highlight(output, language, isDark)
        } else {
            androidx.compose.ui.text.AnnotatedString(output)
        }
    }
    CompositionLocalProvider(LocalOverscrollFactory provides null) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.extraSmall)
                    .background(colors.surfaceVariant.copy(alpha = 0.34f))
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            SelectionContainer {
                Text(
                    text = highlighted,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurface,
                    fontFamily = CodeFontFamily,
                    softWrap = false,
                )
            }
        }
    }
}

@Composable
private fun CommandExecutionDetailSheet(
    preview: TurnCommandExecutionPresentation,
    phaseLabel: String,
    commandPreview: String?,
    accent: Color,
    onDismiss: () -> Unit,
) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val fullCommand = preview.command.trim()
    val previewTrimmed = commandPreview?.trim().orEmpty()
    val showPreviewSection =
        previewTrimmed.isNotEmpty() &&
            !previewTrimmed.equals(fullCommand, ignoreCase = false)

    fun copy(label: String, value: String) {
        scope.launch {
            clipboard.setClipEntry(ClipData.newPlainText(label, value).toClipEntry())
        }
    }

    ChatDetailSheet(stringResource(R.string.turn_command_sheet_title), onDismiss) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 720.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp)
                    .padding(bottom = 26.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (showPreviewSection) {
                DetailSection(
                    title = stringResource(R.string.turn_command_sheet_section_command_preview),
                    actionLabel = stringResource(R.string.turn_command_sheet_copy),
                    onAction = { copy("command-preview", previewTrimmed) },
                ) {
                    CommandOutputBlock(output = previewTrimmed, language = "bash")
                }
            }
            DetailSection(
                title = stringResource(R.string.turn_command_sheet_section_command),
                actionLabel = stringResource(R.string.turn_command_sheet_copy),
                onAction = { copy("command", fullCommand) },
            ) {
                CommandOutputBlock(output = fullCommand, language = "bash")
            }
            DetailSection(title = stringResource(R.string.turn_command_sheet_section_metadata)) {
                MetadataRow(
                    label = stringResource(R.string.turn_command_sheet_label_status),
                    value = phaseLabel,
                    valueColor = accent,
                )
                preview.cwd?.takeIf { it.isNotBlank() }?.let {
                    MetadataRow(
                        label = stringResource(R.string.turn_command_sheet_label_directory),
                        value = it,
                    )
                }
                preview.exitCode?.let {
                    MetadataRow(
                        label = stringResource(R.string.turn_command_sheet_label_exit_code),
                        value = it.toString(),
                        valueColor =
                            if (it == 0) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.error
                            },
                    )
                }
                preview.durationMs?.let {
                    MetadataRow(
                        label = stringResource(R.string.turn_command_sheet_label_duration),
                        value = formatDuration(it),
                    )
                }
            }
            preview.outputText?.takeIf { it.isNotBlank() }?.let { output ->
                DetailSection(
                    title = stringResource(R.string.turn_command_sheet_section_output),
                    actionLabel = stringResource(R.string.turn_command_sheet_copy),
                    onAction = { copy("command-output", output) },
                ) {
                    CommandOutputBlock(output = output)
                }
            }
        }
    }
}

@Composable
private fun DetailSection(
    title: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (actionLabel != null && onAction != null) {
                TextButton(onClick = onAction) {
                    Text(actionLabel)
                }
            }
        }
        content()
    }
}

@Composable
private fun MetadataRow(
    label: String,
    value: String,
    valueColor: Color = MaterialTheme.colorScheme.onSurface,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(0.45f),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = valueColor,
            fontFamily = CodeFontFamily,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(0.55f),
        )
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
}

private fun formatDuration(ms: Int): String {
    if (ms < 1000) return "${ms}ms"
    val seconds = ms / 1000.0
    if (seconds < 60) return "${"%.1f".format(seconds)}s"
    val minutes = ms / 60_000
    val remainingSeconds = (ms / 1000) % 60
    return "${minutes}m ${remainingSeconds}s"
}
