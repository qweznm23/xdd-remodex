package com.remodex.mobile.ui.shell

import android.content.ClipData
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.GppMaybe
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.toClipEntry
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.remodex.mobile.R
import com.remodex.mobile.core.model.JSONValue
import com.remodex.mobile.core.model.PendingApprovalDecision
import com.remodex.mobile.core.model.PendingApprovalRequest
import com.remodex.mobile.ui.theme.CodeFontFamily
import com.remodex.mobile.ui.theme.RemodexModalBottomSheet
import com.remodex.mobile.ui.theme.RemodexSheetDetent
import com.remodex.mobile.ui.theme.RemodexSheetScaffold
import com.remodex.mobile.ui.theme.chatLayers
import com.remodex.mobile.ui.theme.isAgentLightChrome
import com.remodex.mobile.ui.turn.CodeSyntaxHighlighter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal enum class ApprovalVisualCategory {
    Command,
    FileChange,
    Browser,
    Mcp,
    Tool,
    Generic,
}

internal fun classifyApprovalVisualCategory(
    method: String,
    command: String?,
    interactionKind: String? = null,
): ApprovalVisualCategory {
    val kind = interactionKind?.trim()?.lowercase().orEmpty()
    if (kind == "mcp") return ApprovalVisualCategory.Mcp
    if (kind.contains("browser") || kind == "readurlcontent" || kind == "openbrowserurl") {
        return ApprovalVisualCategory.Browser
    }
    val normalized = method.trim().lowercase().replace("_", "").replace("-", "")
    return when {
        !command.isNullOrBlank() ||
            ((normalized.contains("commandexecution") || normalized.contains("command")) && normalized.contains("requestapproval")) ->
            ApprovalVisualCategory.Command
        (normalized.contains("filechange") || normalized.contains("applypatch")) && normalized.contains("requestapproval") ->
            ApprovalVisualCategory.FileChange
        normalized.endsWith("requestapproval") -> ApprovalVisualCategory.Tool
        else -> ApprovalVisualCategory.Generic
    }
}

internal fun sanitizeDenyInstructions(raw: String): String? =
    raw.trim().takeIf { it.isNotEmpty() }

internal fun approvalBannerSummary(request: PendingApprovalRequest, threadTitle: String?): String {
    val target = request.command?.trim()?.takeIf { it.isNotEmpty() }
        ?: request.reason?.trim()?.takeIf { it.isNotEmpty() }
    return listOfNotNull(threadTitle?.trim()?.takeIf { it.isNotEmpty() }, target)
        .joinToString(" · ")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PendingApprovalSheet(
    request: PendingApprovalRequest,
    threadTitle: String?,
    onMinimize: () -> Unit,
    onResolve: suspend (PendingApprovalDecision, String?) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current
    val scrollState = rememberScrollState()
    val isAntigravityRequest = request.threadId?.startsWith("antigravity:") == true
    val permissionObj = request.permissions?.objectValue
    val interactionKind = permissionObj?.get("interactionKind")?.stringValue?.trim()?.takeIf { it.isNotEmpty() }
    val targetFilePath = permissionObj?.get("filePath")?.stringValue?.trim()?.takeIf { it.isNotEmpty() }
    val targetBrowserUrl = permissionObj?.get("browserUrl")?.stringValue?.trim()?.takeIf { it.isNotEmpty() }
    val targetToolName = permissionObj?.get("toolTarget")?.stringValue?.trim()?.takeIf { it.isNotEmpty() }
    val supportsSession = PendingRequestPresentation.supportsAcceptForSession(request.method, isAntigravityRequest)
    val category = remember(request.method, request.command, interactionKind) {
        classifyApprovalVisualCategory(request.method, request.command, interactionKind)
    }
    var busy by remember(request.id) { mutableStateOf(false) }
    var replyError by remember(request.id) { mutableStateOf<String?>(null) }
    var showDenyInstructions by rememberSaveable(request.id) { mutableStateOf(false) }
    var denyInstructions by rememberSaveable(request.id) { mutableStateOf("") }
    var copiedCommand by remember(request.id) { mutableStateOf(false) }

    val providerPrefix = if (isAntigravityRequest) "Antigravity" else "Codex"
    val kindLabel = stringResource(PendingRequestPresentation.approvalKindTitleRes(request.method, interactionKind))
    val subtitle = remember(providerPrefix, threadTitle, kindLabel) {
        listOfNotNull(
            providerPrefix,
            threadTitle?.trim()?.takeIf { it.isNotEmpty() },
            kindLabel,
        ).joinToString(" · ")
    }
    val leadingIcon: ImageVector = when (category) {
        ApprovalVisualCategory.Command -> Icons.Outlined.Terminal
        ApprovalVisualCategory.FileChange -> Icons.Outlined.Description
        ApprovalVisualCategory.Browser -> Icons.Outlined.Public
        ApprovalVisualCategory.Mcp -> Icons.Outlined.Extension
        ApprovalVisualCategory.Tool -> if (isAntigravityRequest) Icons.Outlined.AutoAwesome else Icons.Outlined.Tune
        ApprovalVisualCategory.Generic -> Icons.Outlined.GppMaybe
    }

    fun submit(decision: PendingApprovalDecision, instructions: String? = null) {
        if (busy) return
        busy = true
        replyError = null
        scope.launch {
            try {
                onResolve(decision, instructions)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: Exception) {
                android.util.Log.e("RemodexApproval", "reply id=${request.id} decision=$decision", failure)
                replyError = failure.message ?: failure.javaClass.name
            } finally {
                busy = false
            }
        }
    }

    RemodexModalBottomSheet(
        onDismissRequest = { if (!busy) onMinimize() },
        detent = RemodexSheetDetent.Expandable,
        sheetGesturesEnabled = !busy,
        showDragHandle = !busy,
    ) {
        RemodexSheetScaffold(
            title = stringResource(R.string.approval_dialog_title),
            subtitle = subtitle,
            headerLeading = {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                ) {
                    Icon(
                        imageVector = leadingIcon,
                        contentDescription = null,
                        modifier = Modifier.padding(8.dp).size(20.dp),
                    )
                }
            },
            showCloseButton = !busy,
            closeContentDescription = stringResource(R.string.approval_sheet_minimize),
            onCloseClick = onMinimize,
            showHeaderDivider = scrollState.canScrollBackward,
            maxHeightFraction = RemodexSheetDetent.Expandable.maxHeightFraction,
            footer = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (showDenyInstructions) {
                        val cleanedInstructions = sanitizeDenyInstructions(denyInstructions)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedButton(
                                onClick = { showDenyInstructions = false },
                                enabled = !busy,
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(stringResource(R.string.approval_sheet_cancel_instructions))
                            }
                            Button(
                                onClick = { submit(PendingApprovalDecision.Decline, cleanedInstructions) },
                                enabled = !busy && cleanedInstructions != null,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error,
                                    contentColor = MaterialTheme.colorScheme.onError,
                                ),
                                modifier = Modifier.weight(1.4f),
                            ) {
                                if (busy) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        color = LocalContentColor.current,
                                        strokeWidth = 2.dp,
                                    )
                                } else {
                                    Text(stringResource(R.string.approval_sheet_deny_and_send))
                                }
                            }
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedButton(
                                onClick = { submit(PendingApprovalDecision.Decline) },
                                enabled = !busy,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.55f)),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    contentColor = MaterialTheme.colorScheme.error,
                                ),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(stringResource(R.string.approval_sheet_deny))
                            }
                            Button(
                                onClick = { submit(PendingApprovalDecision.Accept) },
                                enabled = !busy,
                                modifier = Modifier.weight(1.35f),
                            ) {
                                if (busy) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(18.dp),
                                        color = LocalContentColor.current,
                                        strokeWidth = 2.dp,
                                    )
                                } else {
                                    Text(
                                        stringResource(
                                            if (supportsSession) R.string.approval_sheet_allow_once else R.string.approval_approve,
                                        ),
                                    )
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (supportsSession) {
                                FilledTonalButton(
                                    onClick = { submit(PendingApprovalDecision.AcceptForSession) },
                                    enabled = !busy,
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(
                                        text = stringResource(R.string.approval_sheet_allow_session),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            if (request.threadId != null) {
                                TextButton(
                                    onClick = { showDenyInstructions = true },
                                    enabled = !busy,
                                    modifier = if (supportsSession) Modifier else Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        text = stringResource(R.string.approval_sheet_deny_with_instructions),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(scrollState)
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                replyError?.let { errorMessage ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = errorMessage,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }

                val reasonText = request.reason?.trim()?.takeIf { it.isNotEmpty() }
                val commandText = request.command?.trim()?.takeIf { it.isNotEmpty() }

                if (reasonText != null && (commandText == null || reasonText != "Run command: $commandText")) {
                    Text(
                        text = reasonText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                } else if (commandText == null && request.permissions == null) {
                    Text(
                        text = stringResource(
                            if (isAntigravityRequest) R.string.agy_approval_default_body else R.string.approval_default_body,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }

                if (commandText != null) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.chatLayers(isAgentLightChrome()).outgoing,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 12.dp, end = 4.dp, top = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = stringResource(R.string.approval_kind_command),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f),
                                )
                                if (copiedCommand) {
                                    Text(
                                        text = stringResource(R.string.approval_sheet_command_copied),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.padding(end = 4.dp),
                                    )
                                }
                                IconButton(
                                    onClick = {
                                        scope.launch {
                                            clipboard.setClipEntry(
                                                ClipData.newPlainText("command", commandText).toClipEntry(),
                                            )
                                            copiedCommand = true
                                        }
                                    },
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.ContentCopy,
                                        contentDescription = stringResource(R.string.approval_sheet_copy_command),
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                            val isDark = !isAgentLightChrome()
                            val highlightedCommand = remember(commandText, isDark) {
                                CodeSyntaxHighlighter.highlight(commandText, "bash", isDark)
                            }
                            CompositionLocalProvider(LocalOverscrollFactory provides null) {
                                Text(
                                    text = highlightedCommand,
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = CodeFontFamily),
                                    softWrap = false,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(max = 180.dp)
                                        .horizontalScroll(rememberScrollState(), overscrollEffect = null)
                                        .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                                )
                            }
                        }
                    }
                }

                val structuredTargets = buildList {
                    targetFilePath?.let { add(stringResource(R.string.approval_target_path) to it) }
                    targetBrowserUrl?.let { add(stringResource(R.string.approval_target_url) to it) }
                    targetToolName?.takeIf { it != commandText }?.let { add(stringResource(R.string.approval_target_tool) to it) }
                }
                if (structuredTargets.isNotEmpty()) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            structuredTargets.forEach { (label, value) ->
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        text = value,
                                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = CodeFontFamily),
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                        }
                    }
                } else request.permissions?.let { permissions ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.approval_sheet_permissions_label),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = JSONValue.toJsonElement(permissions).toString(),
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = CodeFontFamily),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 160.dp)
                                    .verticalScroll(rememberScrollState()),
                            )
                        }
                    }
                }

                AnimatedVisibility(visible = showDenyInstructions) {
                    OutlinedTextField(
                        value = denyInstructions,
                        onValueChange = { denyInstructions = it },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = {
                            Text(
                                text = stringResource(R.string.approval_sheet_deny_placeholder),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        },
                        minLines = 2,
                        maxLines = 5,
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Sentences,
                            autoCorrectEnabled = true,
                        ),
                    )
                }
            }
        }
    }
}

@Composable
internal fun PendingApprovalMinimizedBanner(
    request: PendingApprovalRequest,
    threadTitle: String?,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val summary = remember(request, threadTitle) { approvalBannerSummary(request, threadTitle) }
    Surface(
        onClick = onOpen,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .semantics(mergeDescendants = true) {},
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        tonalElevation = 2.dp,
        shadowElevation = 4.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Outlined.GppMaybe,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.approval_sheet_minimized_title),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (summary.isNotBlank()) {
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.82f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.approval_sheet_minimized_action),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}
