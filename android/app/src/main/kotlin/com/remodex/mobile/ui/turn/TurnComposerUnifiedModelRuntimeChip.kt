package com.remodex.mobile.ui.turn

import android.view.WindowManager.LayoutParams
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.composables.icons.lucide.R as LucideR
import com.remodex.mobile.R
import com.remodex.mobile.core.model.AntigravityAccountSnapshot
import com.remodex.mobile.core.model.CodexRateLimitBucket
import com.remodex.mobile.ui.theme.RemodexPopupChrome
import com.remodex.mobile.ui.theme.composerToolColor
import com.remodex.mobile.ui.theme.conversationColors
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.abs
import kotlin.math.roundToInt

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

internal data class QuickEffortContext(
    val isAntigravity: Boolean,
    val modelTitle: String,
    val brand: ModelBrand,
    val effortOptions: List<TurnComposerRuntimeOption>,
    val selectedEffortId: String?,
    val agyVariantByEffortId: Map<String, TurnComposerRuntimeOption>,
    val fastOption: TurnComposerRuntimeOption?,
    val normalOption: TurnComposerRuntimeOption?,
    val selectedTierId: String,
    val serviceTierKnown: Boolean,
    val hasFastToggle: Boolean,
) {
    val hasEffortSlider: Boolean
        get() = effortOptions.size >= 2

    val canShowPopup: Boolean
        get() = hasEffortSlider || hasFastToggle

    val selectedEffortIndex: Int
        get() = effortOptions.indexOfFirst { it.id == selectedEffortId }
}

internal fun resolveQuickEffortContext(runtime: TurnComposerRuntimeControlsState): QuickEffortContext {
    val model = runtime.model
    val selected = model.selected
    val isAgy = selected.id.startsWith("antigravity/")
    val brand = resolveModelBrand(selected.id, selected.label)
    if (isAgy) {
        val agyOptions = composerModelPopupOptions(model)
            .filter { it.id.startsWith("antigravity/") }
            .distinctBy { it.id }
        val families = groupAntigravityModelOptions(agyOptions)
        val family = families.firstOrNull { it.containsOption(selected.id) }
        val hasMultiVariants = family != null && family.variants.size >= 2 && family.variants.all { it.effortKey != null }
        val effortOpts = if (hasMultiVariants) {
            family!!.variants.map { variant ->
                TurnComposerRuntimeOption(
                    id = variant.effortKey.orEmpty(),
                    label = variant.effortLabel.orEmpty(),
                    enabled = variant.option.enabled,
                )
            }
        } else {
            emptyList()
        }
        val variantMap = if (hasMultiVariants) {
            family!!.variants.associate { it.effortKey.orEmpty() to it.option }
        } else {
            emptyMap()
        }
        return QuickEffortContext(
            isAntigravity = true,
            modelTitle = family?.displayName ?: selected.label,
            brand = brand,
            effortOptions = effortOpts,
            selectedEffortId = family?.effortKeyFor(selected.id),
            agyVariantByEffortId = variantMap,
            fastOption = null,
            normalOption = null,
            selectedTierId = TURN_COMPOSER_RUNTIME_AUTO_ID,
            serviceTierKnown = true,
            hasFastToggle = false,
        )
    }

    val codexEfforts = if (runtime.reasoningEffort.enabled) sliderEfforts(runtime.reasoningEffort) else emptyList()
    val tiers = runtime.serviceTier
    val fast = tiers.options.firstOrNull { it.id == "fast" }
    val normal = tiers.options.firstOrNull { it.id == TURN_COMPOSER_RUNTIME_AUTO_ID }
    val hasFast = tiers.enabled && fast != null && normal != null
    return QuickEffortContext(
        isAntigravity = false,
        modelTitle = selected.label.ifBlank { compactModelStickerForUnifiedChip(selected) },
        brand = brand,
        effortOptions = codexEfforts,
        selectedEffortId = runtime.reasoningEffort.selected.id,
        agyVariantByEffortId = emptyMap(),
        fastOption = fast,
        normalOption = normal,
        selectedTierId = tiers.selected.id,
        serviceTierKnown = runtime.serviceTierKnown,
        hasFastToggle = hasFast,
    )
}

internal class OptimisticRuntimeController(
    val effectiveRuntime: TurnComposerRuntimeControlsState,
    val slowSaving: Boolean,
    val refreshing: Boolean,
    val pendingEffort: String?,
    val pendingOptionId: String?,
    val error: String?,
    val onRefresh: (() -> Unit)?,
    val selectModel: (TurnComposerRuntimeOption) -> Unit,
    val selectEffort: (TurnComposerRuntimeOption) -> Unit,
    val selectTier: (TurnComposerRuntimeOption) -> Unit,
    val resetOptimistic: () -> Unit,
)

@Composable
internal fun rememberOptimisticRuntimeController(
    runtimeControls: TurnComposerRuntimeControlsState,
    onRefreshModels: (suspend () -> Unit)?,
    onSelectModel: suspend (TurnComposerRuntimeOption) -> Unit,
    onSelectReasoningEffort: suspend (TurnComposerRuntimeOption) -> Unit,
    onSelectServiceTier: suspend (TurnComposerRuntimeOption) -> Unit,
): OptimisticRuntimeController {
    var saving by remember { mutableStateOf(false) }
    var slowSaving by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var pendingEffort by remember { mutableStateOf<String?>(null) }
    var pendingOptionId by remember { mutableStateOf<String?>(null) }
    var optimisticModelId by remember { mutableStateOf<String?>(null) }
    var optimisticEffortId by remember { mutableStateOf<String?>(null) }
    var optimisticTierId by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var modelGen by remember { mutableIntStateOf(0) }
    var effortGen by remember { mutableIntStateOf(0) }
    var tierGen by remember { mutableIntStateOf(0) }
    var saveGeneration by remember { mutableIntStateOf(0) }
    val saveQueueMutex = remember { Mutex() }
    val scope = rememberCoroutineScope()

    val effectiveRuntime = remember(runtimeControls, optimisticModelId, optimisticEffortId, optimisticTierId) {
        var next = runtimeControls
        optimisticModelId?.let { targetId ->
            runtimeControls.model.options.firstOrNull { it.id == targetId }?.let { opt ->
                next = next.copy(model = next.model.copy(selected = opt))
            }
        }
        optimisticEffortId?.let { targetId ->
            runtimeControls.reasoningEffort.options.firstOrNull { it.id == targetId }?.let { opt ->
                next = next.copy(reasoningEffort = next.reasoningEffort.copy(selected = opt))
            }
        }
        optimisticTierId?.let { targetId ->
            runtimeControls.serviceTier.options.firstOrNull { it.id == targetId }?.let { opt ->
                next = next.copy(
                    serviceTier = next.serviceTier.copy(selected = opt),
                    serviceTierKnown = true,
                )
            }
        }
        next
    }

    fun select(
        option: TurnComposerRuntimeOption,
        kind: RuntimeSelectionKind,
        change: suspend (TurnComposerRuntimeOption) -> Unit,
    ) {
        if (!option.enabled) return
        val gen = ++saveGeneration
        val kindGen = when (kind) {
            RuntimeSelectionKind.Model -> {
                optimisticModelId = option.id
                pendingOptionId = option.id
                pendingEffort = null
                ++modelGen
            }
            RuntimeSelectionKind.Effort -> {
                optimisticEffortId = option.id
                pendingEffort = option.id
                pendingOptionId = null
                ++effortGen
            }
            RuntimeSelectionKind.Tier -> {
                optimisticTierId = option.id
                pendingOptionId = null
                pendingEffort = null
                ++tierGen
            }
        }
        saving = true
        slowSaving = false
        error = null
        scope.launch {
            val slowIndicatorJob = launch {
                delay(380L)
                if (gen == saveGeneration && saving) {
                    slowSaving = true
                }
            }
            try {
                saveQueueMutex.withLock {
                    val stillLatestForKind = when (kind) {
                        RuntimeSelectionKind.Model -> kindGen == modelGen
                        RuntimeSelectionKind.Effort -> kindGen == effortGen
                        RuntimeSelectionKind.Tier -> kindGen == tierGen
                    }
                    if (stillLatestForKind) {
                        reportSettingFailure({ msg -> error = msg }) { change(option) }
                    }
                }
                withFrameNanos { }
                withFrameNanos { }
            } finally {
                slowIndicatorJob.cancel()
                when (kind) {
                    RuntimeSelectionKind.Model -> if (kindGen == modelGen) optimisticModelId = null
                    RuntimeSelectionKind.Effort -> if (kindGen == effortGen) optimisticEffortId = null
                    RuntimeSelectionKind.Tier -> if (kindGen == tierGen) optimisticTierId = null
                }
                if (gen == saveGeneration) {
                    saving = false
                    slowSaving = false
                    pendingEffort = null
                    pendingOptionId = null
                }
            }
        }
    }

    fun triggerRefresh() {
        val action = onRefreshModels ?: return
        if (refreshing) return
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

    return OptimisticRuntimeController(
        effectiveRuntime = effectiveRuntime,
        slowSaving = slowSaving,
        refreshing = refreshing,
        pendingEffort = pendingEffort.takeIf { slowSaving },
        pendingOptionId = pendingOptionId.takeIf { slowSaving },
        error = error,
        onRefresh = if (onRefreshModels != null) ({ triggerRefresh() }) else null,
        selectModel = { select(it, RuntimeSelectionKind.Model, onSelectModel) },
        selectEffort = { select(it, RuntimeSelectionKind.Effort, onSelectReasoningEffort) },
        selectTier = { select(it, RuntimeSelectionKind.Tier, onSelectServiceTier) },
        resetOptimistic = {
            optimisticModelId = null
            optimisticEffortId = null
            optimisticTierId = null
        },
    )
}

@Composable
internal fun UnifiedComposerModelRuntimeChip(
    runtimeControls: TurnComposerRuntimeControlsState,
    enabled: Boolean = true,
    onOpenModelPicker: () -> Unit,
    onQuickSelectModel: ((TurnComposerRuntimeOption) -> Unit)? = null,
    onQuickSelectEffort: ((TurnComposerRuntimeOption) -> Unit)? = null,
    onQuickSelectTier: ((TurnComposerRuntimeOption) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme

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

    val quickContext = remember(runtimeControls) { resolveQuickEffortContext(runtimeControls) }
    val supportsQuickGesture = !hasCatalogRetryState &&
        quickContext.canShowPopup &&
        (onQuickSelectModel != null || onQuickSelectEffort != null || onQuickSelectTier != null)

    var quickPopupOpen by remember { mutableStateOf(false) }
    var scrubDragFloat by remember { mutableStateOf<Float?>(null) }
    var autoDismissJob by remember { mutableStateOf<Job?>(null) }

    fun schedulePopupDismiss(delayMs: Long = 220L) {
        autoDismissJob?.cancel()
        autoDismissJob = scope.launch {
            delay(delayMs)
            quickPopupOpen = false
            scrubDragFloat = null
        }
    }

    fun commitQuickEffort(chosen: TurnComposerRuntimeOption, currentCtx: QuickEffortContext) {
        if (currentCtx.isAntigravity) {
            val targetModel = currentCtx.agyVariantByEffortId[chosen.id]
            if (targetModel != null && targetModel.id != runtimeControls.model.selected.id) {
                onQuickSelectModel?.invoke(targetModel)
            }
        } else if (chosen.id != currentCtx.selectedEffortId) {
            onQuickSelectEffort?.invoke(chosen)
        }
    }

    val updatedQuickContext by rememberUpdatedState(quickContext)
    val updatedSupportsQuick by rememberUpdatedState(supportsQuickGesture)
    val updatedOpenPicker by rememberUpdatedState(onOpenModelPicker)

    val containerColor = if (hasCatalogRetryState) {
        colors.errorContainer
    } else {
        colors.composerToolColor()
    }
    val contentColor = if (hasCatalogRetryState) {
        colors.onErrorContainer
    } else {
        colors.onSurface
    }
    val trailingColor = if (hasCatalogRetryState) {
        colors.onErrorContainer
    } else {
        colors.onSurfaceVariant
    }

    Box(modifier = modifier) {
        Surface(
            modifier = Modifier
                .widthIn(max = 228.dp)
                .heightIn(min = 32.dp)
                .clip(MaterialTheme.shapes.extraLarge)
                .then(
                    if (enabled) {
                        Modifier.pointerInput(rtl) {
                            val stepSpanPx = with(density) { 42.dp.toPx() }.coerceAtLeast(1f)
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                val downId = down.id
                                val startPos = down.position
                                var latestPos = startPos
                                var cancelledOrMovedAway = false
                                var releasedBeforeLongPress = false

                                val longPressTimeout = viewConfiguration.longPressTimeoutMillis
                                val slop = viewConfiguration.touchSlop

                                val endedEarly = withTimeoutOrNull(longPressTimeout) {
                                    while (true) {
                                        val event = awaitPointerEvent(PointerEventPass.Main)
                                        val change = event.changes.firstOrNull { it.id == downId } ?: event.changes.firstOrNull()
                                        if (change == null || !change.pressed) {
                                            releasedBeforeLongPress = true
                                            break
                                        }
                                        latestPos = change.position
                                        if (change.isConsumed || (latestPos - startPos).getDistance() > slop * 1.6f) {
                                            cancelledOrMovedAway = true
                                            break
                                        }
                                    }
                                    true
                                }

                                if (endedEarly == true) {
                                    if (releasedBeforeLongPress && !cancelledOrMovedAway) {
                                        quickPopupOpen = false
                                        scrubDragFloat = null
                                        keyboard?.hide()
                                        updatedOpenPicker()
                                    }
                                    return@awaitEachGesture
                                }

                                // Long-press threshold reached while finger is still pressing the chip.
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                if (!updatedSupportsQuick) {
                                    keyboard?.hide()
                                    updatedOpenPicker()
                                    // Drain remaining pointer events until release.
                                    while (true) {
                                        val ev = awaitPointerEvent(PointerEventPass.Main)
                                        if (ev.changes.none { it.pressed }) break
                                    }
                                    return@awaitEachGesture
                                }

                                autoDismissJob?.cancel()
                                quickPopupOpen = true
                                val ctxAtStart = updatedQuickContext
                                val baseIndex = ctxAtStart.selectedEffortIndex.coerceAtLeast(0)
                                val lastIndex = (ctxAtStart.effortOptions.size - 1).coerceAtLeast(0)
                                val anchorX = latestPos.x
                                var didScrub = false
                                if (ctxAtStart.hasEffortSlider) {
                                    scrubDragFloat = baseIndex.toFloat()
                                }

                                while (true) {
                                    val event = awaitPointerEvent(PointerEventPass.Main)
                                    val change = event.changes.firstOrNull { it.id == downId } ?: event.changes.firstOrNull()
                                    if (change == null || !change.pressed) break
                                    val rawDx = change.position.x - anchorX
                                    val dirDx = if (rtl) -rawDx else rawDx
                                    if (!didScrub && abs(rawDx) > slop * 0.75f) {
                                        didScrub = true
                                    }
                                    if (didScrub && ctxAtStart.hasEffortSlider && lastIndex > 0) {
                                        scrubDragFloat = (baseIndex.toFloat() + dirDx / stepSpanPx)
                                            .coerceIn(0f, lastIndex.toFloat())
                                    }
                                    change.consume()
                                }

                                val finalScrub = scrubDragFloat
                                scrubDragFloat = null
                                if (didScrub && finalScrub != null && ctxAtStart.hasEffortSlider) {
                                    val targetIdx = finalScrub.roundToInt().coerceIn(0, lastIndex)
                                    ctxAtStart.effortOptions.getOrNull(targetIdx)?.takeIf { it.enabled }?.let { chosen ->
                                        commitQuickEffort(chosen, updatedQuickContext)
                                    }
                                    schedulePopupDismiss(220L)
                                }
                            }
                        }
                    } else {
                        Modifier
                    },
                )
                .semantics {
                    role = Role.Button
                    contentDescription = accessibilityLabel
                    if (enabled) {
                        onClick {
                            quickPopupOpen = false
                            keyboard?.hide()
                            onOpenModelPicker()
                            true
                        }
                        if (supportsQuickGesture) {
                            onLongClick {
                                autoDismissJob?.cancel()
                                quickPopupOpen = true
                                true
                            }
                        }
                    }
                },
            shape = MaterialTheme.shapes.extraLarge,
            color = if (enabled) containerColor else containerColor.copy(alpha = 0.6f),
            contentColor = if (enabled) contentColor else contentColor.copy(alpha = 0.38f),
        ) {
            Row(
                modifier = Modifier.padding(start = 10.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (!hasCatalogRetryState) {
                    val selectedModel = runtimeControls.model.selected
                    val brand = remember(selectedModel.id, selectedModel.label) {
                        resolveModelBrand(selectedModel.id, selectedModel.label)
                    }
                    ChipBrandMicroIcon(brand = brand)
                }
                Row(
                    modifier = Modifier.weight(1f, fill = false),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = labelText,
                        style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp, lineHeight = 18.sp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (showFastModeIcon && !hasCatalogRetryState) {
                        Icon(
                            painter = painterResource(LucideR.drawable.lucide_ic_zap),
                            contentDescription = null,
                            modifier = Modifier.size(12.dp),
                            tint = trailingColor,
                        )
                    }
                }
                Icon(
                    painter = painterResource(LucideR.drawable.lucide_ic_chevron_down),
                    contentDescription = null,
                    modifier = Modifier.size(ComposerFootnoteIconDp),
                    tint = trailingColor,
                )
            }
        }

        if (quickPopupOpen && supportsQuickGesture) {
            ComposerQuickEffortPopup(
                context = quickContext,
                scrubDragValue = scrubDragFloat,
                isHoldingScrub = scrubDragFloat != null,
                onSelectEffort = { chosen ->
                    commitQuickEffort(chosen, quickContext)
                    schedulePopupDismiss(220L)
                },
                onToggleFast = { targetTier ->
                    autoDismissJob?.cancel()
                    onQuickSelectTier?.invoke(targetTier)
                },
                onDismiss = {
                    autoDismissJob?.cancel()
                    quickPopupOpen = false
                    scrubDragFloat = null
                },
            )
        }
    }
}

@Composable
private fun ChipBrandMicroIcon(brand: ModelBrand, sizeDp: Dp = 14.dp) {
    when (brand) {
        ModelBrand.Gemini -> Icon(
            painter = painterResource(R.drawable.ic_model_gemini),
            contentDescription = null,
            tint = Color.Unspecified,
            modifier = Modifier.size(sizeDp),
        )
        ModelBrand.Claude -> Icon(
            painter = painterResource(R.drawable.ic_model_claude),
            contentDescription = null,
            tint = Color.Unspecified,
            modifier = Modifier.size(sizeDp),
        )
        ModelBrand.OpenAi -> Icon(
            painter = painterResource(R.drawable.ic_model_openai),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f),
            modifier = Modifier.size(sizeDp - 0.5.dp),
        )
    }
}

/**
 * Floating quick-effort & fast-mode capsule card anchored directly above the composer model pill.
 */
@Composable
internal fun ComposerQuickEffortPopup(
    context: QuickEffortContext,
    scrubDragValue: Float?,
    isHoldingScrub: Boolean,
    onSelectEffort: (TurnComposerRuntimeOption) -> Unit,
    onToggleFast: (TurnComposerRuntimeOption) -> Unit,
    onDismiss: () -> Unit,
) {
    val density = LocalDensity.current
    val screenWidthDp = LocalConfiguration.current.screenWidthDp.dp
    val cardWidth = minOf(304.dp, (screenWidthDp - 24.dp).coerceAtLeast(220.dp))
    val marginPx = with(density) { 12.dp.roundToPx() }
    val gapPx = with(density) { 10.dp.roundToPx() }

    val positionProvider = remember(marginPx, gapPx) {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect,
                windowSize: IntSize,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize,
            ): IntOffset {
                val rawX = if (layoutDirection == LayoutDirection.Ltr) {
                    anchorBounds.left
                } else {
                    anchorBounds.right - popupContentSize.width
                }
                val x = rawX.coerceIn(
                    marginPx,
                    (windowSize.width - popupContentSize.width - marginPx).coerceAtLeast(marginPx),
                )
                val aboveY = anchorBounds.top - popupContentSize.height - gapPx
                val y = if (aboveY >= marginPx) {
                    aboveY
                } else {
                    (anchorBounds.bottom + gapPx).coerceAtMost(
                        (windowSize.height - popupContentSize.height - marginPx).coerceAtLeast(marginPx),
                    )
                }
                return IntOffset(x, y)
            }
        }
    }

    var entered by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { entered = true }
    val popScale by animateFloatAsState(
        targetValue = if (entered) 1f else 0.90f,
        animationSpec = spring(dampingRatio = 0.70f, stiffness = Spring.StiffnessMedium),
        label = "QuickEffortPopupScale",
    )
    val popAlpha by animateFloatAsState(
        targetValue = if (entered) 1f else 0f,
        animationSpec = tween(durationMillis = 130),
        label = "QuickEffortPopupAlpha",
    )

    val flags = LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
        if (isHoldingScrub) (LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCHABLE) else LayoutParams.FLAG_NOT_FOCUSABLE

    Popup(
        popupPositionProvider = positionProvider,
        onDismissRequest = { if (!isHoldingScrub) onDismiss() },
        properties = PopupProperties(
            flags = flags,
            dismissOnBackPress = !isHoldingScrub,
            dismissOnClickOutside = !isHoldingScrub,
            inheritSecurePolicy = true,
        ),
    ) {
        ComposerQuickEffortCardContent(
            context = context,
            scrubDragValue = scrubDragValue,
            onSelectEffort = onSelectEffort,
            onToggleFast = onToggleFast,
            modifier = Modifier
                .width(cardWidth)
                .graphicsLayer {
                    scaleX = popScale
                    scaleY = popScale
                    alpha = popAlpha
                    transformOrigin = TransformOrigin(0.18f, 1f)
                },
        )
    }
}

@Composable
internal fun ComposerQuickEffortCardContent(
    context: QuickEffortContext,
    scrubDragValue: Float?,
    onSelectEffort: (TurnComposerRuntimeOption) -> Unit,
    onToggleFast: (TurnComposerRuntimeOption) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(22.dp)
    Surface(
        modifier = modifier.border(RemodexPopupChrome.borderStroke(), shape),
        shape = shape,
        color = colors.conversationColors().dialog,
        contentColor = colors.onSurface,
        shadowElevation = RemodexPopupChrome.shadowElevation(panel = true),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (context.hasEffortSlider) {
                ComposerEffortSlider(
                    title = context.modelTitle,
                    options = context.effortOptions,
                    selectedId = context.selectedEffortId,
                    savingId = null,
                    enabled = true,
                    externalDragValue = scrubDragValue,
                    headerLeading = {
                        ChipBrandMicroIcon(brand = context.brand, sizeDp = 15.dp)
                    },
                    headerExtra = if (context.hasFastToggle && context.fastOption != null && context.normalOption != null) {
                        {
                            QuickFastMiniChip(
                                fast = context.fastOption,
                                normal = context.normalOption,
                                selectedTierId = context.selectedTierId,
                                serviceTierKnown = context.serviceTierKnown,
                                onSelect = onToggleFast,
                            )
                        }
                    } else null,
                    onSelect = onSelectEffort,
                )
            } else if (context.hasFastToggle && context.fastOption != null && context.normalOption != null) {
                FastModeSwitchRow(
                    fast = context.fastOption,
                    normal = context.normalOption,
                    selectedTierId = context.selectedTierId,
                    serviceTierKnown = context.serviceTierKnown,
                    enabled = true,
                    onSelect = onToggleFast,
                )
            }
        }
    }
}

@Composable
private fun QuickFastMiniChip(
    fast: TurnComposerRuntimeOption,
    normal: TurnComposerRuntimeOption,
    selectedTierId: String,
    serviceTierKnown: Boolean,
    onSelect: (TurnComposerRuntimeOption) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val active = serviceTierKnown && selectedTierId == fast.id
    val target = if (active) normal else fast
    val amber = if (isDark) Color(0xFFFFB74D) else Color(0xFFD97706)
    val bgColor by animateColorAsState(
        targetValue = if (active) amber.copy(alpha = if (isDark) 0.20f else 0.14f) else colors.composerToolColor(),
        animationSpec = tween(160),
        label = "QuickFastChipBg",
    )
    val fgColor by animateColorAsState(
        targetValue = if (active) amber else colors.onSurfaceVariant,
        animationSpec = tween(160),
        label = "QuickFastChipFg",
    )

    Surface(
        shape = CircleShape,
        color = bgColor,
        contentColor = fgColor,
        border = BorderStroke(
            width = 0.75.dp,
            color = if (active) amber.copy(alpha = 0.55f) else colors.outlineVariant.copy(alpha = 0.65f),
        ),
    ) {
        Row(
            modifier = Modifier
                .clip(CircleShape)
                .clickable(enabled = target.enabled, role = Role.Switch) { onSelect(target) }
                .padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Icon(
                painter = painterResource(LucideR.drawable.lucide_ic_zap),
                contentDescription = null,
                tint = fgColor,
                modifier = Modifier.size(11.dp),
            )
            Text(
                text = fast.label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                color = fgColor,
                maxLines = 1,
            )
        }
    }
}

@Composable
internal fun ComposerModelSheetHost(
    expanded: Boolean,
    onDismiss: () -> Unit,
    controller: OptimisticRuntimeController,
    antigravityAccount: AntigravityAccountSnapshot? = null,
    codexRateLimitBuckets: List<CodexRateLimitBucket> = emptyList(),
) {
    LaunchedEffect(expanded) {
        if (!expanded) {
            controller.resetOptimistic()
        }
    }
    if (expanded) {
        ComposerModelSheet(
            runtime = controller.effectiveRuntime,
            enabled = true,
            pendingEffort = controller.pendingEffort,
            pendingOptionId = controller.pendingOptionId,
            saving = controller.slowSaving,
            refreshing = controller.refreshing,
            error = controller.error,
            antigravityAccount = antigravityAccount,
            codexRateLimitBuckets = codexRateLimitBuckets,
            onRefreshModels = controller.onRefresh,
            onSelectModel = controller.selectModel,
            onSelectEffort = controller.selectEffort,
            onSelectTier = controller.selectTier,
            onDismiss = onDismiss,
        )
    }
}

private enum class RuntimeSelectionKind {
    Model,
    Effort,
    Tier,
}
