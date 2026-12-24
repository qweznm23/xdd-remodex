package com.remodex.mobile.ui.turn

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import com.composables.icons.lucide.R as LucideR
import com.remodex.mobile.R
import com.remodex.mobile.core.model.AntigravityAccountSnapshot
import com.remodex.mobile.core.model.CodexRateLimitBucket
import com.remodex.mobile.ui.settings.AccountProviderSegmentedBar
import com.remodex.mobile.ui.theme.RemodexSheetHeightTier
import com.remodex.mobile.ui.theme.composerToolColor
import java.time.Instant

internal enum class ModelBrand {
    Gemini,
    Claude,
    OpenAi,
}

/** Preserve the service's ordering if it introduces an unfamiliar level. */
internal fun sliderEfforts(state: TurnComposerRuntimeSelectorState): List<TurnComposerRuntimeOption> {
    val choices = state.options.filter { it.enabled && it.id != TURN_COMPOSER_RUNTIME_AUTO_ID }.distinctBy { it.id }
    val ranks = listOf("none", "minimal", "low", "medium", "high", "xhigh", "max", "ultra")
    fun rank(id: String) = ranks.indexOf(when (val key = id.lowercase().replace('-', '_').replace(' ', '_')) {
        "mid" -> "medium"
        "extra_high", "extrahigh", "extra" -> "xhigh"
        else -> key
    })
    return if (choices.all { rank(it.id) >= 0 }) choices.sortedBy { rank(it.id) } else choices
}

internal fun resolveModelBrand(id: String, label: String): ModelBrand {
    val haystack = "${id.lowercase()} ${label.lowercase()}"
    return when {
        haystack.contains("claude") || haystack.contains("anthropic") ||
            haystack.contains("sonnet") || haystack.contains("opus") ||
            haystack.contains("haiku") -> ModelBrand.Claude
        haystack.contains("gemini") || haystack.contains("neon") ||
            haystack.contains("carbon") || haystack.contains("helium") ||
            haystack.contains("hydrogen") || haystack.contains("argon") ||
            haystack.contains("orchestrator") -> ModelBrand.Gemini
        else -> ModelBrand.OpenAi
    }
}

/**
 * Match official Antigravity badge policy: suppress noisy marketing tags such as "New" or "Default",
 * keeping only meaningful channel badges (Beta / Preview / Devs / Teamfood).
 */
internal fun filterModelBadge(rawBadge: String?): String? {
    val cleaned = rawBadge?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return when (cleaned.lowercase()) {
        "beta", "preview", "devs", "teamfood" -> cleaned
        else -> null
    }
}

internal data class AntigravityModelVariant(
    val effortKey: String?,
    val effortLabel: String?,
    val option: TurnComposerRuntimeOption,
)

internal data class AntigravityModelFamily(
    val key: String,
    val displayName: String,
    val variants: List<AntigravityModelVariant>,
) {
    val isOrchestrator: Boolean
        get() = displayName.startsWith("Orchestrator", ignoreCase = true)

    val shortOrchestratorLabel: String
        get() = displayName
            .removePrefix("Orchestrator")
            .trim()
            .removeSurrounding("(", ")")
            .ifBlank { displayName }

    val badge: String?
        get() = variants.firstNotNullOfOrNull { filterModelBadge(it.option.badge) }

    val detail: String?
        get() = variants.firstNotNullOfOrNull { it.option.detail }

    val isDefault: Boolean
        get() = variants.any { it.option.isDefault }

    fun containsOption(optionId: String): Boolean = variants.any { it.option.id == optionId }

    fun effortKeyFor(optionId: String): String? = variants.firstOrNull { it.option.id == optionId }?.effortKey

    fun effortLabelFor(optionId: String): String? = variants.firstOrNull { it.option.id == optionId }?.effortLabel

    fun pickOptionForEffort(preferredEffortKey: String?): TurnComposerRuntimeOption {
        if (preferredEffortKey != null) {
            variants.firstOrNull { it.effortKey == preferredEffortKey }?.let { return it.option }
        }
        return variants.firstOrNull { it.effortKey == "high" }?.option
            ?: variants.firstOrNull { it.effortKey == "medium" }?.option
            ?: variants.first().option
    }
}

internal data class AntigravityModelQuotaStatus(
    val remainingPercent: Int,
    val isExhausted: Boolean,
    val isLow: Boolean,
    val resetAt: Instant?,
    val groupShortLabel: String = "",
    val bindingIsWeekly: Boolean = false,
    val bindingIsFiveHour: Boolean = false,
)

private val AGY_EFFORT_LABEL_REGEX = Regex(
    """^(.+?)\s*\((Minimal|Low|Medium|High|XHigh|Extra\s*High|Extra|Max)\)$""",
    RegexOption.IGNORE_CASE,
)
private val AGY_EFFORT_ORDER = listOf("minimal", "low", "medium", "high", "xhigh", "max")

internal fun normalizeAntigravityEffort(raw: String): Pair<String, String> {
    val compact = raw.trim().lowercase().replace(Regex("""[\s_-]+"""), "")
    return when (compact) {
        "minimal" -> "minimal" to "Minimal"
        "low" -> "low" to "Low"
        "medium", "mid" -> "medium" to "Medium"
        "high" -> "high" to "High"
        "xhigh", "extrahigh", "extra" -> "xhigh" to "Extra"
        "max" -> "max" to "Max"
        else -> compact to raw.trim()
    }
}

internal fun groupAntigravityModelOptions(options: List<TurnComposerRuntimeOption>): List<AntigravityModelFamily> {
    val grouped = LinkedHashMap<String, MutableList<AntigravityModelVariant>>()
    val names = LinkedHashMap<String, String>()
    for (option in options) {
        val match = AGY_EFFORT_LABEL_REGEX.matchEntire(option.label.trim())
        if (match != null) {
            val baseName = match.groupValues[1].trim()
            val (effortKey, effortLabel) = normalizeAntigravityEffort(match.groupValues[2])
            val key = baseName.lowercase()
            names.putIfAbsent(key, baseName)
            grouped.getOrPut(key) { mutableListOf() }.add(AntigravityModelVariant(effortKey, effortLabel, option))
        } else {
            val key = option.id
            names[key] = option.label
            grouped[key] = mutableListOf(AntigravityModelVariant(null, null, option))
        }
    }
    return grouped.map { (key, list) ->
        val sorted = if (list.size > 1 && list.all { it.effortKey != null }) {
            list.sortedBy { AGY_EFFORT_ORDER.indexOf(it.effortKey).let { idx -> if (idx >= 0) idx else Int.MAX_VALUE } }
        } else {
            list
        }
        AntigravityModelFamily(key = key, displayName = names[key].orEmpty(), variants = sorted)
    }
}

internal fun resolveAntigravityModelQuotaStatus(
    snapshot: AntigravityAccountSnapshot?,
    modelId: String,
): AntigravityModelQuotaStatus? {
    if (snapshot == null || !snapshot.enabled || snapshot.groups.isEmpty()) return null
    val group = snapshot.groupForModel(modelId) ?: return null
    val bindingBucket = group.bindingBucket ?: return null
    return AntigravityModelQuotaStatus(
        remainingPercent = bindingBucket.remainingPercent,
        isExhausted = bindingBucket.remaining <= 0.0001,
        isLow = bindingBucket.remaining <= 0.20,
        resetAt = bindingBucket.resetAt,
        groupShortLabel = group.shortLabel,
        bindingIsWeekly = bindingBucket.isWeekly,
        bindingIsFiveHour = bindingBucket.isFiveHour,
    )
}

internal fun estimateModelSheetTier(
    visibleItemCount: Int,
    hasBothProviders: Boolean,
    hasBottomAdjustments: Boolean,
): RemodexSheetHeightTier = when {
    visibleItemCount <= 3 && !hasBothProviders && !hasBottomAdjustments -> RemodexSheetHeightTier.Small
    visibleItemCount <= 6 -> RemodexSheetHeightTier.Medium
    else -> RemodexSheetHeightTier.Large
}

internal fun resolveCodexActiveEffortLabel(
    reasoningEffort: TurnComposerRuntimeSelectorState,
    pendingEffort: String?,
): String? {
    val activeId = pendingEffort ?: reasoningEffort.selected.id
    if (activeId == TURN_COMPOSER_RUNTIME_AUTO_ID) return null
    return reasoningEffort.options.firstOrNull { it.id == activeId }?.label?.takeIf { it.isNotBlank() }
        ?: reasoningEffort.selected.label.takeIf { it.isNotBlank() && reasoningEffort.selected.id == activeId }
}

@Composable
internal fun ComposerModelSheet(
    runtime: TurnComposerRuntimeControlsState,
    enabled: Boolean,
    pendingEffort: String?,
    pendingOptionId: String? = null,
    saving: Boolean,
    refreshing: Boolean = false,
    error: String?,
    antigravityAccount: AntigravityAccountSnapshot? = null,
    codexRateLimitBuckets: List<CodexRateLimitBucket> = emptyList(),
    onRefreshModels: (() -> Unit)? = null,
    onSelectModel: (TurnComposerRuntimeOption) -> Unit,
    onSelectEffort: (TurnComposerRuntimeOption) -> Unit,
    onSelectTier: (TurnComposerRuntimeOption) -> Unit,
    onDismiss: () -> Unit,
) {
    val model = runtime.model
    val rawOptions = remember(model.options, model.enabled) {
        composerModelPopupOptions(model)
            .filterNot { it.id == TURN_COMPOSER_RUNTIME_AUTO_ID && !it.enabled }
            .distinctBy { it.id }
    }
    val codexOptions = remember(rawOptions) { rawOptions.filterNot { it.id.startsWith("antigravity/") } }
    val agyOptions = remember(rawOptions) { rawOptions.filter { it.id.startsWith("antigravity/") } }
    val agyFamilies = remember(agyOptions) { groupAntigravityModelOptions(agyOptions) }
    val agyPrimaryFamilies = remember(agyFamilies) { agyFamilies.filterNot { it.isOrchestrator } }
    val agyOrchestratorFamilies = remember(agyFamilies) { agyFamilies.filter { it.isOrchestrator } }
    val hasSeparateOrchestrators = agyPrimaryFamilies.isNotEmpty() && agyOrchestratorFamilies.isNotEmpty()
    val mainAgyFamilies = if (hasSeparateOrchestrators) agyPrimaryFamilies else agyFamilies

    val hasBothProviders = codexOptions.isNotEmpty() && agyOptions.isNotEmpty()
    val selectedIsAgy = model.selected.id.startsWith("antigravity/")
    var showingAgy by remember(hasBothProviders, selectedIsAgy) {
        mutableStateOf(
            when {
                selectedIsAgy -> true
                codexOptions.isEmpty() && agyOptions.isNotEmpty() -> true
                else -> false
            },
        )
    }

    val selectedAgyFamily = remember(agyFamilies, model.selected.id) {
        agyFamilies.firstOrNull { it.containsOption(model.selected.id) }
    }
    val selectedAgyEffortKey = remember(selectedAgyFamily, model.selected.id) {
        selectedAgyFamily?.effortKeyFor(model.selected.id)
    }

    val agyEffortOptions = remember(selectedAgyFamily) {
        val fam = selectedAgyFamily
        if (fam != null && fam.variants.size >= 2 && fam.variants.all { it.effortKey != null }) {
            fam.variants.map { variant ->
                TurnComposerRuntimeOption(
                    id = variant.effortKey.orEmpty(),
                    label = variant.effortLabel.orEmpty(),
                    enabled = variant.option.enabled,
                )
            }
        } else {
            emptyList()
        }
    }
    val codexEffortOptions = remember(runtime.reasoningEffort) {
        sliderEfforts(runtime.reasoningEffort)
    }
    val isViewingActiveProvider = !hasBothProviders || (showingAgy == selectedIsAgy)
    val activeEffortChoices = if (showingAgy) agyEffortOptions else codexEffortOptions
    val hasEffortCapsules = isViewingActiveProvider && activeEffortChoices.size >= 2

    val tiers = runtime.serviceTier
    val fast = tiers.options.firstOrNull { it.id == "fast" }
    val normal = tiers.options.firstOrNull { it.id == TURN_COMPOSER_RUNTIME_AUTO_ID }
    val hasFastToggle = !showingAgy && isViewingActiveProvider && fast != null && normal != null
    val hasOrchestratorCapsules = showingAgy && hasSeparateOrchestrators
    val hasFooterControls = hasEffortCapsules || hasOrchestratorCapsules || hasFastToggle

    val maxMainCount = maxOf(codexOptions.size, mainAgyFamilies.size)
    val sheetTier = remember(maxMainCount, hasBothProviders, hasFooterControls) {
        estimateModelSheetTier(
            visibleItemCount = maxMainCount,
            hasBothProviders = hasBothProviders,
            hasBottomAdjustments = hasFooterControls,
        )
    }

    // Unambiguous quota summary in sheet header subtitle.
    val codexQuotaRows = remember(codexRateLimitBuckets) {
        CodexRateLimitBucket.visibleDisplayRows(codexRateLimitBuckets)
    }
    val codexQuotaSubtitle = if (!showingAgy && codexQuotaRows.isNotEmpty()) {
        val accountRows = codexQuotaRows.filter { it.isAccountPool }.ifEmpty { codexQuotaRows }
        val parts = accountRows.take(2).map { row -> codexQuotaRowCompactText(row) }
        "Codex · ${parts.joinToString(" · ")}"
    } else null
    val agyActiveGroup = remember(antigravityAccount, model.selected.id, showingAgy, selectedIsAgy) {
        if (showingAgy && selectedIsAgy && antigravityAccount?.enabled == true) {
            antigravityAccount.groupForModelExact(model.selected.id)
        } else null
    }
    val agyQuotaSubtitle = if (showingAgy && antigravityAccount?.enabled == true && antigravityAccount.groups.isNotEmpty()) {
        if (agyActiveGroup != null) {
            "${agyActiveGroup.shortLabel} · ${agyGroupCompactWindows(agyActiveGroup)}"
        } else {
            val exhaustedText = stringResource(R.string.quota_pool_exhausted)
            antigravityAccount.groups.joinToString(" · ") { group ->
                val weekly = group.weeklyBucket ?: group.bindingBucket
                when {
                    weekly == null -> group.shortLabel
                    weekly.remaining <= 0.0001 -> "${group.shortLabel} $exhaustedText"
                    else -> "${group.shortLabel} ${weekly.remainingPercent}%"
                }
            }
        }
    } else null
    val busy = saving || refreshing || runtime.isLoadingModels

    ChatDetailSheet(
        title = stringResource(R.string.composer_model_list_title),
        subtitle = if (showingAgy) agyQuotaSubtitle else codexQuotaSubtitle,
        onDismiss = onDismiss,
        heightTier = sheetTier,
        showHeaderDivider = true,
        action = {
            if (busy && pendingOptionId == null && pendingEffort == null) {
                Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                }
            } else if (onRefreshModels != null) {
                IconButton(onClick = onRefreshModels) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = stringResource(R.string.composer_model_refresh_cd),
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        },
        footer = if (hasFooterControls || !isViewingActiveProvider) {
            {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (!isViewingActiveProvider) {
                        Text(
                            text = stringResource(R.string.composer_model_select_provider_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        if (hasEffortCapsules) {
                            val selectedEffortId = if (showingAgy) {
                                val pendingAgyEffort = pendingOptionId?.let { selectedAgyFamily?.effortKeyFor(it) }
                                pendingAgyEffort ?: selectedAgyEffortKey
                            } else {
                                pendingEffort ?: runtime.reasoningEffort.selected.id
                            }
                            val savingEffortId = if (showingAgy) {
                                pendingOptionId?.let { selectedAgyFamily?.effortKeyFor(it) }
                            } else {
                                pendingEffort
                            }
                            EffortPillStrip(
                                title = stringResource(R.string.composer_effort_label),
                                options = activeEffortChoices,
                                selectedId = selectedEffortId,
                                savingId = savingEffortId,
                                enabled = enabled && model.enabled,
                                onSelect = { chosen ->
                                    if (showingAgy) {
                                        val target = selectedAgyFamily?.variants
                                            ?.firstOrNull { it.effortKey == chosen.id }?.option
                                        if (target != null && target.id != model.selected.id) {
                                            onSelectModel(target)
                                        }
                                    } else {
                                        onSelectEffort(chosen)
                                    }
                                },
                            )
                        }
                        if (hasOrchestratorCapsules) {
                            OrchestratorPillStrip(
                                title = stringResource(R.string.composer_model_orchestrator_title),
                                families = agyOrchestratorFamilies,
                                selectedModelId = model.selected.id,
                                pendingOptionId = pendingOptionId,
                                enabled = enabled && model.enabled,
                                onSelect = onSelectModel,
                            )
                        }
                        if (hasFastToggle) {
                            FastModePillRow(
                                fast = fast!!,
                                normal = normal!!,
                                selectedTierId = tiers.selected.id,
                                serviceTierKnown = runtime.serviceTierKnown,
                                enabled = enabled && tiers.enabled,
                                onSelect = onSelectTier,
                            )
                        }
                    }
                }
            }
        } else null,
    ) {
        val visibleError = error ?: runtime.modelCatalogError
        if (visibleError != null) {
            Surface(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = visibleError,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    if (onRefreshModels != null) {
                        TextButton(
                            onClick = onRefreshModels,
                            enabled = !busy,
                            colors = ButtonDefaults.textButtonColors(
                                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                            ),
                        ) {
                            Text(stringResource(R.string.composer_model_retry))
                        }
                    }
                }
            }
        }

        if (hasBothProviders) {
            AccountProviderSegmentedBar(
                antigravitySelected = showingAgy,
                onSelectAntigravity = { showingAgy = it },
                inSheet = true,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }

        val currentListEmpty = if (showingAgy) mainAgyFamilies.isEmpty() else codexOptions.isEmpty()
        if (currentListEmpty) {
            ModelEmptyOrLoadingState(
                loading = runtime.isLoadingModels || refreshing,
                busy = busy,
                onRefreshModels = onRefreshModels,
                modifier = Modifier.fillMaxWidth().weight(1f),
            )
        } else {
            val selectedIndex = remember(showingAgy, codexOptions, mainAgyFamilies, model.selected.id) {
                if (showingAgy) mainAgyFamilies.indexOfFirst { it.containsOption(model.selected.id) }
                else codexOptions.indexOfFirst { it.id == model.selected.id }
            }
            val listState = rememberLazyListState(initialFirstVisibleItemIndex = selectedIndex.coerceAtLeast(0))
            val now = remember(antigravityAccount?.observedAt) { Instant.now() }
            val locale = LocalConfiguration.current.locales[0]
            CompositionLocalProvider(LocalOverscrollFactory provides null) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (model.selected.enabled && selectedIndex < 0 &&
                        selectedIsAgy == showingAgy &&
                        agyOrchestratorFamilies.none { it.containsOption(model.selected.id) }
                    ) {
                        item(key = "current-model-fallback") {
                            Text(
                                text = stringResource(R.string.composer_current_model, model.selected.label),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
                    }
                    if (showingAgy) {
                        val agyAccountActive = antigravityAccount?.takeIf { it.enabled && it.groups.isNotEmpty() }
                        if (agyAccountActive != null && agyAccountActive.groups.size > 1) {
                            val groupedFamilies = LinkedHashMap<String, Pair<com.remodex.mobile.core.model.AntigravityQuotaGroup?, MutableList<AntigravityModelFamily>>>()
                            for (family in mainAgyFamilies) {
                                val group = agyAccountActive.groupForModelExact(family.variants.first().option.id)
                                val bucketKey = group?.name ?: "__other__"
                                groupedFamilies.getOrPut(bucketKey) { group to mutableListOf() }.second.add(family)
                            }
                            groupedFamilies.forEach { (bucketKey, entry) ->
                                val (group, familiesInGroup) = entry
                                if (group != null) {
                                    item(key = "agy-pool-header-$bucketKey", contentType = "pool-header") {
                                        AntigravityPoolSectionHeader(
                                            group = group,
                                            modifier = Modifier.padding(
                                                start = 10.dp,
                                                end = 10.dp,
                                                top = if (groupedFamilies.keys.first() == bucketKey) 2.dp else 10.dp,
                                                bottom = 2.dp,
                                            ),
                                        )
                                    }
                                }
                                items(familiesInGroup, key = { it.key }, contentType = { "model" }) { family ->
                                    val isFamilySwitching = pendingOptionId != null &&
                                        family.containsOption(pendingOptionId) &&
                                        !family.containsOption(model.selected.id)
                                    AntigravityFamilyRow(
                                        family = family,
                                        selectedModelId = model.selected.id,
                                        selectedAgyEffortKey = selectedAgyEffortKey,
                                        savingThisRow = isFamilySwitching,
                                        enabled = enabled,
                                        antigravityAccount = antigravityAccount,
                                        now = now,
                                        locale = locale,
                                        onSelectModel = onSelectModel,
                                        onTapAlreadySelected = onDismiss,
                                    )
                                }
                            }
                        } else {
                            items(mainAgyFamilies, key = { it.key }, contentType = { "model" }) { family ->
                                val isFamilySwitching = pendingOptionId != null &&
                                    family.containsOption(pendingOptionId) &&
                                    !family.containsOption(model.selected.id)
                                AntigravityFamilyRow(
                                    family = family,
                                    selectedModelId = model.selected.id,
                                    selectedAgyEffortKey = selectedAgyEffortKey,
                                    savingThisRow = isFamilySwitching,
                                    enabled = enabled,
                                    antigravityAccount = antigravityAccount,
                                    now = now,
                                    locale = locale,
                                    onSelectModel = onSelectModel,
                                    onTapAlreadySelected = onDismiss,
                                )
                            }
                        }
                    } else {
                        items(codexOptions, key = { it.id }, contentType = { "model" }) { option ->
                            val isSelected = option.id == model.selected.id && option.id != TURN_COMPOSER_RUNTIME_AUTO_ID
                            ModelChoiceRow(
                                option = option,
                                selected = isSelected,
                                savingThisRow = pendingOptionId == option.id,
                                enabled = enabled && option.enabled,
                                onSelect = onSelectModel,
                                onTapAlreadySelected = onDismiss,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModelBrandIcon(
    brand: ModelBrand,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    when (brand) {
        ModelBrand.Gemini -> Icon(
            painter = painterResource(R.drawable.ic_model_gemini),
            contentDescription = null,
            tint = Color.Unspecified,
            modifier = modifier.size(20.dp),
        )
        ModelBrand.Claude -> Icon(
            painter = painterResource(R.drawable.ic_model_claude),
            contentDescription = null,
            tint = Color.Unspecified,
            modifier = modifier.size(20.dp),
        )
        ModelBrand.OpenAi -> Icon(
            painter = painterResource(R.drawable.ic_model_openai),
            contentDescription = null,
            tint = colors.onSurface.copy(alpha = 0.85f),
            modifier = modifier.size(19.dp),
        )
    }
}

/**
 * Unified capsule slider (one continuous pill track + sliding high-contrast thumb, supporting both
 * tap and horizontal drag) matching the top Codex/Antigravity segmented pill aesthetic.
 */
internal data class SegmentedCapsuleItem(
    val id: String,
    val label: String,
    val enabled: Boolean = true,
    val saving: Boolean = false,
    val leadingIcon: (@Composable (selected: Boolean, contentColor: Color) -> Unit)? = null,
)

@Composable
private fun SegmentedCapsuleSlider(
    items: List<SegmentedCapsuleItem>,
    selectedId: String?,
    enabled: Boolean,
    onSelect: (SegmentedCapsuleItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    val selectedIndex = items.indexOfFirst { it.id == selectedId }
    var dragIndex by remember(items) { mutableStateOf<Float?>(null) }
    var trackWidthPx by remember { mutableFloatStateOf(0f) }
    val activeFloat = dragIndex ?: selectedIndex.toFloat()
    val hasSelection = selectedIndex >= 0 || dragIndex != null
    val animatedIndex by animateFloatAsState(
        targetValue = activeFloat.coerceIn(0f, items.lastIndex.coerceAtLeast(0).toFloat()),
        animationSpec = if (dragIndex != null) {
            spring(stiffness = Spring.StiffnessHigh)
        } else {
            spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessMediumLow,
            )
        },
        label = "SegmentedCapsuleThumb",
    )
    val thumbColor = if (enabled) colors.primary else colors.onSurface.copy(alpha = 0.24f)

    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = colors.composerToolColor(),
        contentColor = colors.onSurface,
        border = BorderStroke(0.75.dp, colors.outlineVariant.copy(alpha = 0.65f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(3.dp)
                .onSizeChanged { trackWidthPx = it.width.toFloat() }
                .pointerInput(items, enabled, selectedIndex) {
                    if (!enabled || items.size < 2) return@pointerInput
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            if (trackWidthPx > 0f) {
                                val slot = trackWidthPx / items.size
                                val raw = ((offset.x / slot) - 0.5f).coerceIn(0f, items.lastIndex.toFloat())
                                dragIndex = raw
                            }
                        },
                        onHorizontalDrag = { change, _ ->
                            if (trackWidthPx > 0f) {
                                val slot = trackWidthPx / items.size
                                val raw = ((change.position.x / slot) - 0.5f).coerceIn(0f, items.lastIndex.toFloat())
                                dragIndex = raw
                            }
                        },
                        onDragCancel = { dragIndex = null },
                        onDragEnd = {
                            val targetIdx = dragIndex?.roundToInt()?.coerceIn(0, items.lastIndex)
                            dragIndex = null
                            if (targetIdx != null && targetIdx != selectedIndex) {
                                val target = items[targetIdx]
                                if (target.enabled) onSelect(target)
                            }
                        },
                    )
                }
                .selectableGroup()
                .drawBehind {
                    if (hasSelection && items.isNotEmpty()) {
                        val slotWidth = size.width / items.size.toFloat()
                        val radius = size.height / 2f
                        val pos = if (layoutDirection == LayoutDirection.Rtl) {
                            (items.lastIndex - animatedIndex) * slotWidth
                        } else {
                            animatedIndex * slotWidth
                        }
                        drawRoundRect(
                            color = thumbColor,
                            topLeft = Offset(x = pos, y = 0f),
                            size = Size(width = slotWidth, height = size.height),
                            cornerRadius = CornerRadius(radius, radius),
                        )
                    }
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val highlightedIndex = if (dragIndex != null) {
                dragIndex!!.roundToInt().coerceIn(0, items.lastIndex)
            } else {
                selectedIndex
            }
            items.forEachIndexed { index, item ->
                val isSelected = index == highlightedIndex
                val textColor by animateColorAsState(
                    targetValue = when {
                        !enabled || !item.enabled -> colors.onSurface.copy(alpha = 0.38f)
                        isSelected -> colors.onPrimary
                        else -> colors.onSurfaceVariant
                    },
                    label = "SegmentedCapsuleText",
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 36.dp)
                        .clip(CircleShape)
                        .selectable(
                            selected = index == selectedIndex,
                            enabled = enabled && item.enabled,
                            role = Role.RadioButton,
                            onClick = { if (index != selectedIndex) onSelect(item) },
                        )
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (item.saving) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(12.dp),
                                strokeWidth = 1.6.dp,
                                color = textColor,
                            )
                        } else {
                            item.leadingIcon?.invoke(isSelected, textColor)
                        }
                        Text(
                            text = item.label,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            color = textColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EffortPillStrip(
    title: String,
    options: List<TurnComposerRuntimeOption>,
    selectedId: String?,
    savingId: String?,
    enabled: Boolean,
    onSelect: (TurnComposerRuntimeOption) -> Unit,
) {
    if (options.size < 2) return
    val colors = MaterialTheme.colorScheme
    val capsuleItems = remember(options, savingId) {
        options.map { opt ->
            SegmentedCapsuleItem(
                id = opt.id,
                label = opt.label,
                enabled = opt.enabled,
                saving = opt.id == savingId,
            )
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelMedium,
            color = colors.onSurfaceVariant,
        )
        if (options.size <= 5) {
            SegmentedCapsuleSlider(
                items = capsuleItems,
                selectedId = selectedId,
                enabled = enabled,
                onSelect = { chosen ->
                    options.firstOrNull { it.id == chosen.id }?.let(onSelect)
                },
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            CompositionLocalProvider(LocalOverscrollFactory provides null) {
                Box(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                    SegmentedCapsuleSlider(
                        items = capsuleItems,
                        selectedId = selectedId,
                        enabled = enabled,
                        onSelect = { chosen ->
                            options.firstOrNull { it.id == chosen.id }?.let(onSelect)
                        },
                        modifier = Modifier.width((options.size * 76).dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun OrchestratorPillStrip(
    title: String,
    families: List<AntigravityModelFamily>,
    selectedModelId: String,
    pendingOptionId: String?,
    enabled: Boolean,
    onSelect: (TurnComposerRuntimeOption) -> Unit,
) {
    if (families.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    val selectedFamily = families.firstOrNull { it.containsOption(selectedModelId) }
    val items = families.map { family ->
        val target = family.variants.first().option
        SegmentedCapsuleItem(
            id = family.key,
            label = family.shortOrchestratorLabel,
            enabled = target.enabled,
            saving = pendingOptionId != null && family.containsOption(pendingOptionId),
            leadingIcon = { isSelected, _ ->
                Icon(
                    painter = painterResource(R.drawable.ic_model_gemini),
                    contentDescription = null,
                    tint = if (isSelected) colors.onPrimary else Color.Unspecified,
                    modifier = Modifier.size(14.dp),
                )
            },
        )
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelMedium,
            color = colors.onSurfaceVariant,
        )
        Spacer(Modifier.weight(1f))
        SegmentedCapsuleSlider(
            items = items,
            selectedId = selectedFamily?.key,
            enabled = enabled,
            onSelect = { chosen ->
                families.firstOrNull { it.key == chosen.id }?.variants?.firstOrNull()?.option?.let(onSelect)
            },
            modifier = Modifier.widthIn(min = 172.dp, max = 220.dp),
        )
    }
}

@Composable
private fun FastModePillRow(
    fast: TurnComposerRuntimeOption,
    normal: TurnComposerRuntimeOption,
    selectedTierId: String,
    serviceTierKnown: Boolean,
    enabled: Boolean,
    onSelect: (TurnComposerRuntimeOption) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = stringResource(R.string.onboarding_feature_fast_title),
            style = MaterialTheme.typography.labelMedium,
            color = colors.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        if (!serviceTierKnown) {
            Text(
                text = stringResource(R.string.composer_tier_unknown),
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
            )
            Surface(
                shape = CircleShape,
                color = colors.composerToolColor(),
                contentColor = colors.onSurface,
                border = BorderStroke(0.75.dp, colors.outlineVariant.copy(alpha = 0.65f)),
            ) {
                Row(
                    modifier = Modifier
                        .heightIn(min = 36.dp)
                        .clip(CircleShape)
                        .selectable(
                            selected = false,
                            enabled = enabled && fast.enabled,
                            role = Role.Button,
                            onClick = { onSelect(fast) },
                        )
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        painter = painterResource(LucideR.drawable.lucide_ic_zap),
                        contentDescription = null,
                        modifier = Modifier.size(13.dp),
                    )
                    Text(
                        text = stringResource(R.string.composer_enable_fast),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        } else {
            val tierItems = listOf(
                SegmentedCapsuleItem(id = normal.id, label = normal.label, enabled = normal.enabled),
                SegmentedCapsuleItem(
                    id = fast.id,
                    label = fast.label,
                    enabled = fast.enabled,
                    leadingIcon = { _, tint ->
                        Icon(
                            painter = painterResource(LucideR.drawable.lucide_ic_zap),
                            contentDescription = null,
                            tint = tint,
                            modifier = Modifier.size(13.dp),
                        )
                    },
                ),
            )
            SegmentedCapsuleSlider(
                items = tierItems,
                selectedId = if (selectedTierId == fast.id) fast.id else normal.id,
                enabled = enabled,
                onSelect = { chosen ->
                    onSelect(if (chosen.id == fast.id) fast else normal)
                },
                modifier = Modifier.widthIn(min = 172.dp, max = 210.dp),
            )
        }
    }
}

@Composable
private fun ModelEmptyOrLoadingState(
    loading: Boolean,
    busy: Boolean,
    onRefreshModels: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(horizontal = 24.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (loading) {
            CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.5.dp)
            Spacer(Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.composer_model_loading),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Text(
                text = stringResource(R.string.composer_model_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (onRefreshModels != null) {
                Spacer(Modifier.height(10.dp))
                FilledTonalButton(onClick = onRefreshModels, enabled = !busy) {
                    Text(stringResource(R.string.composer_model_retry))
                }
            }
        }
    }
}

@Composable
private fun AntigravityPoolSectionHeader(
    group: com.remodex.mobile.core.model.AntigravityQuotaGroup,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.quota_pool_label, group.shortLabel),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
            color = colors.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = agyGroupCompactWindows(group),
            style = MaterialTheme.typography.labelSmall,
            color = if (group.isExhausted) colors.error else colors.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun AntigravityFamilyRow(
    family: AntigravityModelFamily,
    selectedModelId: String,
    selectedAgyEffortKey: String?,
    savingThisRow: Boolean,
    enabled: Boolean,
    antigravityAccount: AntigravityAccountSnapshot?,
    now: Instant,
    locale: java.util.Locale,
    onSelectModel: (TurnComposerRuntimeOption) -> Unit,
    onTapAlreadySelected: () -> Unit,
) {
    val isSelected = family.containsOption(selectedModelId)
    val targetOption = remember(family, selectedAgyEffortKey) {
        family.pickOptionForEffort(selectedAgyEffortKey)
    }
    val quotaStatus = remember(antigravityAccount, targetOption.id) {
        resolveAntigravityModelQuotaStatus(antigravityAccount, targetOption.id)
    }
    val resetCaption = if (quotaStatus?.isExhausted == true) {
        quotaStatus.resetAt?.let { reset ->
            val minutes = remainingQuotaResetMinutes(reset, now)
            val countdown = quotaCountdownText(minutes)
            if (countdown.isNotBlank()) {
                stringResource(R.string.composer_model_quota_resets, countdown)
            } else {
                stringResource(R.string.composer_model_quota_resets, formatUsageCalendarTime(reset, now, locale = locale))
            }
        }
    } else null
    ModelChoiceRow(
        option = targetOption.copy(
            label = family.displayName,
            detail = null,
            badge = family.badge,
            isDefault = family.isDefault,
        ),
        selected = isSelected,
        savingThisRow = savingThisRow,
        enabled = enabled && targetOption.enabled,
        quotaStatus = quotaStatus,
        quotaResetCaption = resetCaption,
        onSelect = { onSelectModel(targetOption) },
        onTapAlreadySelected = onTapAlreadySelected,
    )
}

@Composable
private fun ModelBadgePill(
    text: String,
    containerColor: Color,
    contentColor: Color,
) {
    Surface(
        shape = CircleShape,
        color = containerColor,
        contentColor = contentColor,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun ModelChoiceRow(
    option: TurnComposerRuntimeOption,
    selected: Boolean,
    savingThisRow: Boolean = false,
    enabled: Boolean,
    quotaStatus: AntigravityModelQuotaStatus? = null,
    quotaResetCaption: String? = null,
    onSelect: (TurnComposerRuntimeOption) -> Unit,
    onTapAlreadySelected: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val selectedCd = stringResource(R.string.composer_model_selected_cd)
    val brand = remember(option.id, option.label) { resolveModelBrand(option.id, option.label) }
    val channelBadge = remember(option.badge) { filterModelBadge(option.badge) }
    val isExhausted = quotaStatus?.isExhausted == true
    val isLow = quotaStatus?.isLow == true && !isExhausted

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = CircleShape,
        color = if (selected) colors.composerToolColor() else Color.Transparent,
        contentColor = colors.onSurface,
        border = if (selected) BorderStroke(0.75.dp, colors.outlineVariant.copy(alpha = 0.72f)) else null,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(CircleShape)
                .selectable(selected = selected, enabled = enabled, role = Role.RadioButton) {
                    if (selected) onTapAlreadySelected?.invoke() else onSelect(option)
                }
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ModelBrandIcon(brand = brand)
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = option.label,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (!enabled) colors.onSurface.copy(alpha = 0.38f) else colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    when {
                        isExhausted -> ModelBadgePill(
                            text = stringResource(R.string.composer_model_out_of_quota),
                            containerColor = colors.errorContainer,
                            contentColor = colors.onErrorContainer,
                        )
                        isLow -> {
                            val windowPrefix = when {
                                quotaStatus?.bindingIsFiveHour == true -> stringResource(R.string.quota_window_5h_short)
                                quotaStatus?.bindingIsWeekly == true -> stringResource(R.string.quota_window_weekly_short)
                                else -> null
                            }
                            val lowText = if (windowPrefix != null) {
                                stringResource(R.string.quota_window_value, windowPrefix, quotaStatus!!.remainingPercent)
                            } else {
                                stringResource(R.string.composer_model_quota_remaining, quotaStatus!!.remainingPercent)
                            }
                            ModelBadgePill(
                                text = lowText,
                                containerColor = colors.errorContainer.copy(alpha = 0.75f),
                                contentColor = colors.onErrorContainer,
                            )
                        }
                        channelBadge != null -> ModelBadgePill(
                            text = channelBadge,
                            containerColor = colors.composerToolColor(),
                            contentColor = colors.onSurfaceVariant,
                        )
                    }
                }
                if (isExhausted && !quotaResetCaption.isNullOrBlank()) {
                    Text(
                        text = quotaResetCaption,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.error,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Box(Modifier.size(22.dp), contentAlignment = Alignment.Center) {
                if (savingThisRow) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = colors.primary,
                    )
                } else if (selected) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = selectedCd,
                        tint = colors.onSurface,
                        modifier = Modifier.size(19.dp),
                    )
                }
            }
        }
    }
}
