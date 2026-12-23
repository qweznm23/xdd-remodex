package com.remodex.mobile.ui.turn

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.remodex.mobile.R
import com.remodex.mobile.core.model.JSONValue
import com.remodex.mobile.data.CodexRepository
import com.remodex.mobile.services.WorkspaceTextFileService
import com.remodex.mobile.ui.shell.GitPatchHighlightedBlock
import com.remodex.mobile.ui.theme.CodeFontFamily
import com.remodex.mobile.ui.theme.RemodexModalBottomSheet
import com.remodex.mobile.ui.theme.RemodexSheetDetent
import com.remodex.mobile.ui.theme.RemodexSheetHeightTier
import com.remodex.mobile.ui.theme.RemodexSheetScaffold
import com.remodex.mobile.ui.theme.isAgentLightChrome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal data class AntigravityArtifactEntry(
    val name: String,
    val path: String,
    val reviewState: String? = null,
    val sizeBytes: Long? = null,
)

internal data class AntigravityFileDiffEntry(
    val path: String,
    val status: String,
    val additions: Int,
    val deletions: Int,
    val unifiedDiff: String,
    val isArtifactFile: Boolean = false,
)

internal data class AntigravityArtifactsPayload(
    val artifacts: List<AntigravityArtifactEntry> = emptyList(),
    val diffs: List<AntigravityFileDiffEntry> = emptyList(),
    val totalAdditions: Int = 0,
    val totalDeletions: Int = 0,
    val partialErrors: List<String> = emptyList(),
)

internal fun decodeAntigravityArtifactsPayload(result: JSONValue?): AntigravityArtifactsPayload {
    val obj = result?.objectValue ?: return AntigravityArtifactsPayload()
    val artifacts = obj["artifacts"]?.arrayValue.orEmpty().mapNotNull { entry ->
        val m = entry.objectValue ?: return@mapNotNull null
        val path = m["path"]?.stringValue?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        val name = m["name"]?.stringValue?.trim()?.takeIf { it.isNotEmpty() } ?: path.substringAfterLast('/')
        AntigravityArtifactEntry(
            name = name,
            path = path,
            reviewState = m["reviewState"]?.stringValue?.trim()?.takeIf { it.isNotEmpty() },
            sizeBytes = m["sizeBytes"]?.doubleValue?.toLong(),
        )
    }
    val diffs = obj["diffs"]?.arrayValue.orEmpty().mapNotNull { entry ->
        val m = entry.objectValue ?: return@mapNotNull null
        val path = m["path"]?.stringValue?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        AntigravityFileDiffEntry(
            path = path,
            status = m["status"]?.stringValue?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: "modified",
            additions = m["additions"]?.intValue ?: 0,
            deletions = m["deletions"]?.intValue ?: 0,
            unifiedDiff = m["unifiedDiff"]?.stringValue.orEmpty(),
            isArtifactFile = m["isArtifactFile"]?.boolValue == true,
        )
    }
    val partialErrors = obj["partialErrors"]?.arrayValue.orEmpty().mapNotNull { entry ->
        entry.objectValue?.get("message")?.stringValue?.trim()?.takeIf { it.isNotEmpty() }
    }
    val totalAdditions = obj["totalAdditions"]?.intValue ?: diffs.sumOf { it.additions }
    val totalDeletions = obj["totalDeletions"]?.intValue ?: diffs.sumOf { it.deletions }
    return AntigravityArtifactsPayload(
        artifacts = artifacts,
        diffs = diffs,
        totalAdditions = totalAdditions,
        totalDeletions = totalDeletions,
        partialErrors = partialErrors,
    )
}

private enum class ArtifactsSheetTab { Artifacts, Diffs }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AntigravityArtifactsSheet(
    repository: CodexRepository,
    threadId: String,
    cwd: String?,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val workspaceTextFileService = remember(repository) { WorkspaceTextFileService(repository) }
    val listState = rememberLazyListState()
    var reloadKey by remember(threadId) { mutableIntStateOf(0) }
    var loading by remember(threadId) { mutableStateOf(true) }
    var errorMessage by remember(threadId) { mutableStateOf<String?>(null) }
    var payload by remember(threadId) { mutableStateOf<AntigravityArtifactsPayload?>(null) }
    var selectedTab by remember(threadId) { mutableStateOf(ArtifactsSheetTab.Artifacts) }
    var autoPickedTab by remember(threadId) { mutableStateOf(false) }
    var expandedDiffPaths by remember(threadId) { mutableStateOf<Set<String>>(emptySet()) }
    var previewRequest by remember(threadId) { mutableStateOf<WorkspaceTextFilePreviewRequest?>(null) }

    LaunchedEffect(threadId, reloadKey) {
        loading = true
        errorMessage = null
        try {
            val response = repository.sendRequest(
                "remodex/antigravity/artifacts/read",
                JSONValue.Obj(mapOf("threadId" to JSONValue.Str(threadId))),
            )
            response.error?.let { err ->
                errorMessage = err.message
                return@LaunchedEffect
            }
            val decoded = decodeAntigravityArtifactsPayload(response.result)
            payload = decoded
            if (!autoPickedTab) {
                autoPickedTab = true
                if (decoded.artifacts.isEmpty() && decoded.diffs.isNotEmpty()) {
                    selectedTab = ArtifactsSheetTab.Diffs
                }
            }
            if (expandedDiffPaths.isEmpty() && decoded.diffs.size == 1) {
                expandedDiffPaths = setOf(decoded.diffs.first().path)
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (failure: Exception) {
            errorMessage = failure.message ?: failure.javaClass.name
        } finally {
            loading = false
        }
    }

    val currentPayload = payload
    val subtitle = remember(currentPayload) {
        if (currentPayload == null) null
        else if (currentPayload.totalAdditions > 0 || currentPayload.totalDeletions > 0) {
            "${currentPayload.artifacts.size} artifacts · ${currentPayload.diffs.size} files (+${currentPayload.totalAdditions} / -${currentPayload.totalDeletions})"
        } else {
            "${currentPayload.artifacts.size} artifacts · ${currentPayload.diffs.size} files"
        }
    }
    val useDark = !isAgentLightChrome()

    RemodexModalBottomSheet(
        onDismissRequest = onDismiss,
        detent = RemodexSheetDetent.Compact,
        sheetGesturesEnabled = true,
    ) {
        RemodexSheetScaffold(
            title = stringResource(R.string.agy_artifacts_sheet_title),
            subtitle = subtitle,
            maxHeightFraction = RemodexSheetDetent.Compact.maxHeightFraction,
            fixedHeightFraction = RemodexSheetHeightTier.Large.heightFraction,
            showHeaderDivider = listState.canScrollBackward,
            headerActions = {
                IconButton(enabled = !loading, onClick = { reloadKey++ }) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = stringResource(R.string.agy_artifacts_refresh),
                    )
                }
            },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val artifactCount = currentPayload?.artifacts?.size ?: 0
                    val diffCount = currentPayload?.diffs?.size ?: 0
                    FilterChip(
                        selected = selectedTab == ArtifactsSheetTab.Artifacts,
                        onClick = { selectedTab = ArtifactsSheetTab.Artifacts },
                        label = {
                            Text("${stringResource(R.string.agy_artifacts_tab_files)} ($artifactCount)")
                        },
                    )
                    FilterChip(
                        selected = selectedTab == ArtifactsSheetTab.Diffs,
                        onClick = { selectedTab = ArtifactsSheetTab.Diffs },
                        label = {
                            Text("${stringResource(R.string.agy_artifacts_tab_diffs)} ($diffCount)")
                        },
                    )
                }

                currentPayload?.partialErrors?.takeIf { it.isNotEmpty() }?.let { errs ->
                    Text(
                        text = stringResource(R.string.agy_artifacts_partial_notice, errs.joinToString("; ")),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                when {
                    loading && currentPayload == null -> {
                        Box(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator()
                        }
                    }
                    errorMessage != null && currentPayload == null -> {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = errorMessage.orEmpty(),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                            )
                            TextButton(onClick = { reloadKey++ }) {
                                Text(stringResource(R.string.agy_artifacts_retry))
                            }
                        }
                    }
                    selectedTab == ArtifactsSheetTab.Artifacts -> {
                        val artifacts = currentPayload?.artifacts.orEmpty()
                        if (artifacts.isEmpty()) {
                            Box(
                                modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = stringResource(R.string.agy_artifacts_empty_files),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        } else {
                            LazyColumn(
                                state = listState,
                                modifier = Modifier.fillMaxWidth().weight(1f),
                                contentPadding = PaddingValues(bottom = 16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                items(artifacts, key = { it.path }) { item ->
                                    Surface(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                previewRequest = WorkspaceTextFilePreviewRequest(
                                                    path = item.path,
                                                    cwd = cwd,
                                                )
                                            },
                                        shape = RoundedCornerShape(14.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Outlined.Description,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(20.dp),
                                            )
                                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                Text(
                                                    text = item.name,
                                                    style = MaterialTheme.typography.titleSmall,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                Text(
                                                    text = item.path,
                                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = CodeFontFamily),
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                                                contentDescription = stringResource(R.string.agy_artifacts_open_file),
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    else -> {
                        val diffs = currentPayload?.diffs.orEmpty()
                        if (diffs.isEmpty()) {
                            Box(
                                modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = stringResource(R.string.agy_artifacts_empty_diffs),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        } else {
                            LazyColumn(
                                state = listState,
                                modifier = Modifier.fillMaxWidth().weight(1f),
                                contentPadding = PaddingValues(bottom = 16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                items(diffs, key = { it.path }) { diff ->
                                    val expanded = diff.path in expandedDiffPaths
                                    val (statusText, statusColor) = when (diff.status) {
                                        "added" -> stringResource(R.string.agy_diff_status_added) to (if (useDark) Color(0xFF81C784) else Color(0xFF1B5E20))
                                        "deleted" -> stringResource(R.string.agy_diff_status_deleted) to (if (useDark) Color(0xFFE57373) else Color(0xFFB71C1C))
                                        else -> stringResource(R.string.agy_diff_status_modified) to (if (useDark) Color(0xFF90CAF9) else Color(0xFF1565C0))
                                    }
                                    val shortName = diff.path.substringAfterLast('/')
                                    Surface(
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(14.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
                                    ) {
                                        Column(modifier = Modifier.fillMaxWidth()) {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clickable {
                                                        expandedDiffPaths = if (expanded) {
                                                            expandedDiffPaths - diff.path
                                                        } else {
                                                            expandedDiffPaths + diff.path
                                                        }
                                                    }
                                                    .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                Surface(
                                                    shape = RoundedCornerShape(6.dp),
                                                    color = statusColor.copy(alpha = 0.14f),
                                                ) {
                                                    Text(
                                                        text = statusText,
                                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                                        color = statusColor,
                                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                    )
                                                }
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(
                                                        text = shortName,
                                                        style = MaterialTheme.typography.titleSmall,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                    Text(
                                                        text = "+${diff.additions} / -${diff.deletions} · ${diff.path}",
                                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = CodeFontFamily),
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                }
                                                IconButton(
                                                    onClick = {
                                                        previewRequest = WorkspaceTextFilePreviewRequest(
                                                            path = diff.path,
                                                            cwd = cwd,
                                                        )
                                                    },
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                                                        contentDescription = stringResource(R.string.agy_artifacts_open_file),
                                                        modifier = Modifier.size(18.dp),
                                                    )
                                                }
                                                Icon(
                                                    imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.padding(end = 8.dp).size(20.dp),
                                                )
                                            }
                                            AnimatedVisibility(visible = expanded && diff.unifiedDiff.isNotBlank()) {
                                                Column(modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 10.dp)) {
                                                    GitPatchHighlightedBlock(
                                                        patch = diff.unifiedDiff,
                                                        modifier = Modifier.fillMaxWidth(),
                                                        verticalScrollEnabled = false,
                                                        filePath = diff.path,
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
            }
        }
    }

    previewRequest?.let { req ->
        WorkspaceTextFilePreviewDialog(
            request = req,
            service = workspaceTextFileService,
            onDismiss = { previewRequest = null },
            onSubmitReview = { reviewPrompt ->
                previewRequest = null
                onDismiss()
                scope.launch {
                    runCatching {
                        repository.enqueueTurnDraft(
                            threadId = threadId,
                            text = reviewPrompt,
                        )
                    }
                }
            },
        )
    }
}
