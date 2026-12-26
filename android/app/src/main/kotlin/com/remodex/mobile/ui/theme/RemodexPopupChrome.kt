package com.remodex.mobile.ui.theme

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.remodex.mobile.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

object RemodexPopupChrome {
    val PopupShape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp)
    val PanelShape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp)

    @Composable
    fun surfaceColor(): Color =
        if (isAgentLightChrome()) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.surfaceContainerHigh

    @Composable
    fun borderWidth(): Dp = 1.dp

    @Composable
    fun borderColor(accent: Boolean = false): Color =
        if (accent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)

    @Composable
    fun borderStroke(accent: Boolean = false): BorderStroke =
        BorderStroke(borderWidth(), borderColor(accent))

    @Composable
    fun shadowElevation(panel: Boolean = false) =
        if (isAgentLightChrome()) {
            if (panel) 10.dp else 8.dp
        } else {
            if (panel) 4.dp else 3.dp
        }

    @Composable
    fun tonalElevation() = 0.dp
}

@Composable
fun RemodexPopupSurface(
    modifier: Modifier = Modifier,
    panel: Boolean = false,
    accentBorder: Boolean = false,
    content: @Composable () -> Unit,
) {
    val shape = if (panel) RemodexPopupChrome.PanelShape else RemodexPopupChrome.PopupShape
    Surface(
        modifier = modifier.border(RemodexPopupChrome.borderStroke(accentBorder), shape),
        shape = shape,
        color = RemodexPopupChrome.surfaceColor(),
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = RemodexPopupChrome.tonalElevation(),
        shadowElevation = RemodexPopupChrome.shadowElevation(panel),
        content = content,
    )
}

@Composable
internal fun RemodexDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    panelWidth: Dp? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val visibility = remember { MutableTransitionState(false) }
    visibility.targetState = expanded
    if (!expanded && visibility.isIdle) return
    RemodexAnchoredMenu(
        transition = rememberTransition(visibility, label = "Action menu"),
        onDismiss = onDismissRequest,
        panelWidth = panelWidth,
        content = content,
    )
}

/**
 * Detent tiers modeled after Material 3 / official Antigravity mobile sheets:
 * - [Compact]: fits content directly without stopping at a half detent.
 * - [Expandable]: opens at half height and expands smoothly to near full height on drag.
 * - [FullHeight]: skips partial detent for long documents or diff viewers.
 */
enum class RemodexSheetDetent(val skipPartiallyExpanded: Boolean, val maxHeightFraction: Float) {
    Compact(skipPartiallyExpanded = true, maxHeightFraction = 0.88f),
    Expandable(skipPartiallyExpanded = false, maxHeightFraction = 0.92f),
    FullHeight(skipPartiallyExpanded = true, maxHeightFraction = 0.94f),
}

/**
 * Discrete bottom-sheet height tiers so preview sheets open directly at a predictable height
 * matching content size (with tolerance) and never jitter or jump mid-animation.
 */
enum class RemodexSheetHeightTier(val heightFraction: Float) {
    Small(0.40f),
    Medium(0.64f),
    Large(0.88f),
}

internal fun estimateCodeSheetTier(lineCount: Int, charCount: Int): RemodexSheetHeightTier = when {
    lineCount <= 10 && charCount <= 600 -> RemodexSheetHeightTier.Small
    lineCount <= 26 && charCount <= 2200 -> RemodexSheetHeightTier.Medium
    else -> RemodexSheetHeightTier.Large
}

internal fun estimateMarkdownSheetTier(charCount: Int, lineCount: Int): RemodexSheetHeightTier = when {
    charCount <= 350 && lineCount <= 8 -> RemodexSheetHeightTier.Small
    charCount <= 1200 && lineCount <= 24 -> RemodexSheetHeightTier.Medium
    else -> RemodexSheetHeightTier.Large
}

internal fun estimateTableSheetTier(rowCount: Int, columnCount: Int, isCardMode: Boolean): RemodexSheetHeightTier {
    if (isCardMode) {
        val cells = rowCount * columnCount.coerceAtLeast(1)
        return when {
            rowCount <= 2 && cells <= 10 -> RemodexSheetHeightTier.Small
            rowCount <= 5 && cells <= 28 -> RemodexSheetHeightTier.Medium
            else -> RemodexSheetHeightTier.Large
        }
    }
    return when {
        rowCount <= 4 -> RemodexSheetHeightTier.Small
        rowCount <= 10 -> RemodexSheetHeightTier.Medium
        else -> RemodexSheetHeightTier.Large
    }
}

internal fun estimateFilePreviewSheetTier(
    text: String?,
    isMarkdown: Boolean,
    byteLength: Long?,
    previewKind: String? = null,
    downloadOnly: Boolean = false,
    hasError: Boolean = false,
    isPdf: Boolean = false,
): RemodexSheetHeightTier? {
    // Pure download / non-previewable files and error-only sheets should wrap their compact
    // transfer card naturally instead of stretching into a fixed S/M/L preview container.
    if (downloadOnly) return null
    if (isPdf) return RemodexSheetHeightTier.Large
    if (previewKind == "none") return null
    if (hasError && text == null && previewKind != "archive") return null
    if (previewKind == "archive") return RemodexSheetHeightTier.Large
    if (text != null) {
        val lineCount = if (text.isEmpty()) 0 else text.count { it == '\n' } + 1
        return if (isMarkdown) {
            estimateMarkdownSheetTier(text.length, lineCount)
        } else {
            estimateCodeSheetTier(lineCount, text.length)
        }
    }
    if (previewKind == "text" && byteLength != null) {
        return when {
            byteLength <= 600L -> RemodexSheetHeightTier.Small
            byteLength <= 2400L -> RemodexSheetHeightTier.Medium
            else -> RemodexSheetHeightTier.Large
        }
    }
    return if (isMarkdown) RemodexSheetHeightTier.Large else RemodexSheetHeightTier.Medium
}

internal val LocalSheetClose = staticCompositionLocalOf<() -> Unit> { error("Close action requires a modal sheet") }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun RemodexModalBottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    detent: RemodexSheetDetent = RemodexSheetDetent.Compact,
    sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = detent.skipPartiallyExpanded),
    sheetGesturesEnabled: Boolean = true,
    showDragHandle: Boolean = sheetGesturesEnabled,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scope = rememberCoroutineScope()
    val dismiss by rememberUpdatedState(onDismissRequest)
    var hideJob by remember(sheetState) { mutableStateOf<Job?>(null) }
    val close = {
        if (hideJob?.isActive != true) {
            hideJob = scope.launch {
                try {
                    sheetState.hide()
                } finally {
                    if (!sheetState.isVisible) dismiss()
                }
            }
        }
    }
    MaterialTheme(motionScheme = RemodexPopupMotion) {
        ModalBottomSheet(
            modifier = modifier,
            onDismissRequest = {
                // Native Back and scrim dismissal own their own hide operation.
                hideJob?.cancel()
                dismiss()
            },
            sheetState = sheetState,
            sheetGesturesEnabled = sheetGesturesEnabled,
            dragHandle = if (showDragHandle) {
                { BottomSheetDefaults.DragHandle() }
            } else {
                null
            },
            containerColor = MaterialTheme.colorScheme.conversationColors().dialog,
            scrimColor = MaterialTheme.colorScheme.scrim.copy(alpha = if (isAgentLightChrome()) 0.32f else 0.48f),
        ) {
            CompositionLocalProvider(
                LocalSheetClose provides close,
                LocalOverscrollFactory provides null,
            ) { content() }
        }
    }
}

/**
 * Standard 3-slot bottom sheet layout with sticky header, scroll-triggered divider,
 * bounded body, and IME + navigation-bar safe footer.
 */
@Composable
internal fun RemodexSheetScaffold(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    headerLeading: (@Composable () -> Unit)? = null,
    headerActions: (@Composable () -> Unit)? = null,
    showCloseButton: Boolean = true,
    closeContentDescription: String = stringResource(R.string.turn_preview_close),
    onCloseClick: (() -> Unit)? = null,
    showHeaderDivider: Boolean = false,
    maxHeightFraction: Float = 0.92f,
    fixedHeightFraction: Float? = null,
    footer: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val sheetClose = LocalSheetClose.current
    val density = LocalDensity.current
    val containerHeightPx = LocalWindowInfo.current.containerSize.height
    val maxHeightDp = remember(containerHeightPx, density, maxHeightFraction) {
        if (containerHeightPx > 0) {
            with(density) { (containerHeightPx * maxHeightFraction).toDp() }
        } else {
            Dp.Unspecified
        }
    }
    val targetFixedHeightDp = remember(containerHeightPx, density, fixedHeightFraction) {
        if (fixedHeightFraction != null && containerHeightPx > 0) {
            with(density) { (containerHeightPx * fixedHeightFraction).toDp() }
        } else {
            Dp.Unspecified
        }
    }
    val animatedFixedHeightDp by animateDpAsState(
        targetValue = if (targetFixedHeightDp != Dp.Unspecified) targetFixedHeightDp else 0.dp,
        animationSpec = tween(durationMillis = 210),
        label = "RemodexSheetTierHeight",
    )
    val heightModifier = when {
        targetFixedHeightDp != Dp.Unspecified -> Modifier.height(animatedFixedHeightDp)
        maxHeightDp != Dp.Unspecified -> Modifier.heightIn(max = maxHeightDp)
        else -> Modifier
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(heightModifier)
            .imePadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = if (showCloseButton) 8.dp else 20.dp, top = 2.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            headerLeading?.invoke()
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            headerActions?.invoke()
            if (showCloseButton) {
                IconButton(onClick = { onCloseClick?.invoke() ?: sheetClose() }) {
                    Icon(Icons.Default.Close, contentDescription = closeContentDescription)
                }
            }
        }
        AnimatedVisibility(
            visible = showHeaderDivider,
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = targetFixedHeightDp != Dp.Unspecified),
            content = content,
        )
        if (footer != null) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            ) {
                footer()
            }
        } else {
            Spacer(modifier = Modifier.navigationBarsPadding())
        }
    }
}
