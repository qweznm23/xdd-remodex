package com.remodex.mobile.ui.turn

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.remodex.mobile.R
import com.remodex.mobile.core.model.AntigravityAccountSnapshot
import com.remodex.mobile.core.model.CodexRateLimitBucket
import com.remodex.mobile.ui.theme.composerToolColor
import com.composables.icons.lucide.R as LucideR
import kotlinx.coroutines.launch

/** Compact footnote / unified chip icon size. */
internal val ComposerFootnoteIconDp = 13.dp

internal fun compactModelStickerForUnifiedChip(option: TurnComposerRuntimeOption): String {
    val t = option.label.trim()
    val lowered = t.lowercase()
    if (lowered.startsWith("gpt-")) {
        val rest = t.drop(4).trimStart()
        return rest.substringBefore(' ').substringBefore('|').takeIf { it.isNotBlank() } ?: t
    }
    return if (t.length <= 16) {
        t
    } else {
        t.take(14) + "\u2026"
    }
}

internal fun reasoningOrSpeedCompactCaption(runtimeControls: TurnComposerRuntimeControlsState): String =
    when {
        runtimeControls.reasoningEffort.enabled || runtimeControls.reasoningEffort.selected.id != TURN_COMPOSER_RUNTIME_AUTO_ID -> runtimeControls.reasoningEffort.selected.label
        !runtimeControls.serviceTierKnown -> ""
        else -> runtimeControls.serviceTier.selected.label
    }.trim()

internal fun unifiedModelRuntimeChipLabel(runtimeControls: TurnComposerRuntimeControlsState): String {
    if (runtimeControls.model.selected.id.startsWith("antigravity/")) return runtimeControls.model.selected.label
    val m = compactModelStickerForUnifiedChip(runtimeControls.model.selected)
    val r = reasoningOrSpeedCompactCaption(runtimeControls)
    return if (r.isBlank()) m else "$m $r"
}

/** Only server-backed options are selectable; the chip may still show a historical model. */
internal fun composerModelPopupOptions(state: TurnComposerRuntimeSelectorState): List<TurnComposerRuntimeOption> =
    state.options.map { it.copy(enabled = it.enabled && state.enabled) }

@Composable
internal fun UnifiedComposerModelRuntimeChip(
    runtimeControls: TurnComposerRuntimeControlsState,
    enabled: Boolean = true,
    onOpenModelPicker: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val showFastModeIcon = runtimeControls.serviceTier.selected.id != TURN_COMPOSER_RUNTIME_AUTO_ID
    val hasCatalogRetryState = runtimeControls.modelCatalogError != null &&
        runtimeControls.model.selected.id == TURN_COMPOSER_RUNTIME_AUTO_ID &&
        !runtimeControls.isLoadingModels
    val labelText = if (hasCatalogRetryState) {
        stringResource(R.string.composer_model_pill_retry)
    } else {
        unifiedModelRuntimeChipLabel(runtimeControls)
    }
    val effortCaption = reasoningOrSpeedCompactCaption(runtimeControls)
    val accessibilityLabel = if (effortCaption.isNotBlank() && !runtimeControls.model.selected.id.startsWith("antigravity/")) {
        stringResource(R.string.composer_model_pill_with_effort_cd, runtimeControls.model.selected.label, effortCaption)
    } else {
        stringResource(R.string.composer_model_pill_cd, labelText)
    }
    AssistChip(
        enabled = enabled,
        onClick = {
            keyboard?.hide()
            onOpenModelPicker()
        },
        modifier = modifier
            .widthIn(max = 228.dp)
            .semantics { contentDescription = accessibilityLabel },
        shape = MaterialTheme.shapes.extraLarge,
        border = null,
        colors = AssistChipDefaults.assistChipColors(
            containerColor = if (hasCatalogRetryState) {
                MaterialTheme.colorScheme.errorContainer
            } else {
                MaterialTheme.colorScheme.composerToolColor()
            },
            labelColor = if (hasCatalogRetryState) {
                MaterialTheme.colorScheme.onErrorContainer
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            leadingIconContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            trailingIconContentColor = if (hasCatalogRetryState) {
                MaterialTheme.colorScheme.onErrorContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        ),
        label = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    labelText,
                    style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp, lineHeight = 18.sp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (showFastModeIcon && !hasCatalogRetryState) {
                    Icon(
                        painterResource(LucideR.drawable.lucide_ic_zap),
                        contentDescription = null,
                        modifier = Modifier.size(12.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        leadingIcon = if (!hasCatalogRetryState) {
            {
                val selectedModel = runtimeControls.model.selected
                val brand = remember(selectedModel.id, selectedModel.label) {
                    resolveModelBrand(selectedModel.id, selectedModel.label)
                }
                when (brand) {
                    ModelBrand.Gemini -> Icon(
                        painter = painterResource(R.drawable.ic_model_gemini),
                        contentDescription = null,
                        tint = Color.Unspecified,
                        modifier = Modifier.size(14.dp),
                    )
                    ModelBrand.Claude -> Icon(
                        painter = painterResource(R.drawable.ic_model_claude),
                        contentDescription = null,
                        tint = Color.Unspecified,
                        modifier = Modifier.size(14.dp),
                    )
                    ModelBrand.OpenAi -> Icon(
                        painter = painterResource(R.drawable.ic_model_openai),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f),
                        modifier = Modifier.size(13.5.dp),
                    )
                }
            }
        } else null,
        trailingIcon = {
            Icon(painterResource(LucideR.drawable.lucide_ic_chevron_down), null, Modifier.size(ComposerFootnoteIconDp))
        },
    )
}

@Composable
internal fun ComposerModelSheetHost(
    expanded: Boolean,
    onDismiss: () -> Unit,
    runtimeControls: TurnComposerRuntimeControlsState,
    antigravityAccount: AntigravityAccountSnapshot? = null,
    codexRateLimitBuckets: List<CodexRateLimitBucket> = emptyList(),
    onRefreshModels: (suspend () -> Unit)? = null,
    onSelectModel: suspend (TurnComposerRuntimeOption) -> Unit,
    onSelectReasoningEffort: suspend (TurnComposerRuntimeOption) -> Unit,
    onSelectServiceTier: suspend (TurnComposerRuntimeOption) -> Unit,
) {
    var saving by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var pendingEffort by remember { mutableStateOf<String?>(null) }
    var pendingOptionId by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun select(option: TurnComposerRuntimeOption, effort: Boolean = false, change: suspend (TurnComposerRuntimeOption) -> Unit) {
        if (saving || !option.enabled) return
        saving = true
        pendingEffort = option.id.takeIf { effort }
        pendingOptionId = option.id.takeIf { !effort }
        error = null
        scope.launch {
            try {
                reportSettingFailure({ error = it }) { change(option) }
            } finally {
                saving = false
                pendingEffort = null
                pendingOptionId = null
            }
        }
    }
    fun triggerRefresh() {
        val action = onRefreshModels ?: return
        if (refreshing || saving) return
        refreshing = true
        error = null
        scope.launch {
            try {
                reportSettingFailure({ error = it }, stage = "model/list") { action() }
            } finally {
                refreshing = false
            }
        }
    }

    if (expanded) {
        ComposerModelSheet(
            runtime = runtimeControls,
            enabled = !saving,
            pendingEffort = pendingEffort,
            pendingOptionId = pendingOptionId,
            saving = saving,
            refreshing = refreshing,
            error = error,
            antigravityAccount = antigravityAccount,
            codexRateLimitBuckets = codexRateLimitBuckets,
            onRefreshModels = if (onRefreshModels != null) ({ triggerRefresh() }) else null,
            onSelectModel = { select(it, change = onSelectModel) },
            onSelectEffort = { select(it, effort = true, change = onSelectReasoningEffort) },
            onSelectTier = { select(it, change = onSelectServiceTier) },
            onDismiss = onDismiss,
        )
    }
}
