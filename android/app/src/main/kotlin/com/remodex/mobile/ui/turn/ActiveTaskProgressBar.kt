package com.remodex.mobile.ui.turn

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.remodex.mobile.R
import com.remodex.mobile.core.model.CodexPlanStep
import com.remodex.mobile.core.model.CodexPlanStepStatus
import com.remodex.mobile.core.model.formatTokenCount
import com.remodex.mobile.ui.theme.conversationColors
import kotlinx.coroutines.delay

/**
 * Single anchored live status & Step Plan Tray directly above the composer.
 * Replaces the duplicate status row previously rendered inside the scrolling message timeline:
 * - Visible whenever a turn is running (smoothly collapses to 0dp when idle).
 * - Shows live status (`Thinking…` / `Replying…`), token count, and elapsed time.
 * - Seamlessly evolves into a collapsible Step Plan Tray when structured steps arrive
 *   (shared by both Codex `update_plan` and Antigravity task steps).
 */
internal fun shouldShowActiveTaskProgressBar(
    isThreadRunning: Boolean,
    footerInView: Boolean,
    hasActiveSteps: Boolean,
    waitingForAnswer: Boolean,
): Boolean {
    @Suppress("UNUSED_PARAMETER")
    val ignored = footerInView to (hasActiveSteps || waitingForAnswer)
    return isThreadRunning
}

internal fun resolveStableTaskStartMs(
    isThreadRunning: Boolean,
    incomingStartMs: Long?,
    cachedStartMs: Long?,
): Long? = when {
    !isThreadRunning -> cachedStartMs
    incomingStartMs != null -> incomingStartMs
    else -> cachedStartMs
}

internal fun formatActiveTaskElapsed(millis: Long): String {
    val safeMs = millis.coerceAtLeast(0L)
    val totalSeconds = safeMs / 1000L
    return when {
        totalSeconds < 60L -> "${totalSeconds}s"
        totalSeconds < 3600L -> "${totalSeconds / 60L}m ${totalSeconds % 60L}s"
        else -> "${totalSeconds / 3600L}h ${(totalSeconds % 3600L) / 60L}m"
    }
}

@Composable
internal fun ActiveTaskProgressBar(
    isThreadRunning: Boolean,
    footerInView: Boolean,
    waitingForAnswer: Boolean,
    statusLabel: String?,
    activeSteps: List<CodexPlanStep>,
    startedAtMs: Long?,
    tokens: Long? = null,
    onJumpToLatest: () -> Unit,
    onStopTurn: () -> Unit,
    modifier: Modifier = Modifier,
    threadId: String = "",
) {
    @Suppress("UNUSED_PARAMETER")
    val unusedStop = onStopTurn // Composer bar already provides the primary stop action.
    val visible = shouldShowActiveTaskProgressBar(
        isThreadRunning = isThreadRunning,
        footerInView = footerInView,
        hasActiveSteps = activeSteps.isNotEmpty(),
        waitingForAnswer = waitingForAnswer,
    )
    var trayExpanded by rememberSaveable(threadId, isThreadRunning) { mutableStateOf(false) }

    // Keep the running turn's start timestamp sticky across transient timing refreshes or exit animation
    // so elapsed time never blinks out and pops back in abruptly.
    var cachedStartMs by remember(threadId) { mutableStateOf<Long?>(null) }
    var wasRunning by remember(threadId) { mutableStateOf(isThreadRunning) }
    if (isThreadRunning && !wasRunning) {
        cachedStartMs = startedAtMs
    } else if (isThreadRunning && startedAtMs != null && startedAtMs != cachedStartMs) {
        cachedStartMs = startedAtMs
    }
    wasRunning = isThreadRunning
    val effectiveStartMs = resolveStableTaskStartMs(
        isThreadRunning = isThreadRunning,
        incomingStartMs = startedAtMs,
        cachedStartMs = cachedStartMs,
    )

    AnimatedVisibility(
        visible = visible,
        enter = expandVertically(tween(200)) + fadeIn(tween(160)),
        exit = shrinkVertically(tween(180)) + fadeOut(tween(120)),
        modifier = modifier,
    ) {
        val colors = MaterialTheme.colorScheme
        val hasSteps = activeSteps.isNotEmpty()
        val summary = remember(activeSteps) {
            if (hasSteps) summarizeAntigravitySteps(activeSteps) else null
        }
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        val renderingEnabled = LocalTimelineRenderingEnabled.current
        val elapsedMs by produceState(
            initialValue = effectiveStartMs?.let { (System.currentTimeMillis() - it).coerceAtLeast(0L) },
            effectiveStartMs,
            renderingEnabled,
            isThreadRunning,
            lifecycle,
        ) {
            if (effectiveStartMs == null) {
                value = null
                return@produceState
            }
            if (!renderingEnabled || !isThreadRunning) {
                if (value == null) {
                    value = (System.currentTimeMillis() - effectiveStartMs).coerceAtLeast(0L)
                }
                return@produceState
            }
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    value = (System.currentTimeMillis() - effectiveStartMs).coerceAtLeast(0L)
                    delay(1000L)
                }
            }
        }

        val livePrimaryText = when {
            summary != null && summary.isAllCompleted ->
                stringResource(R.string.step_tray_completed_summary, summary.totalCount)
            !summary?.activeStepTitle.isNullOrBlank() -> summary!!.activeStepTitle!!
            waitingForAnswer -> stringResource(R.string.active_task_bar_waiting)
            !statusLabel.isNullOrBlank() -> statusLabel
            else -> stringResource(R.string.active_task_bar_running)
        }
        val tokenLabel = tokens?.takeIf { it > 0L }?.let { formatTokenCount(it) }
        val liveMetaText = buildList {
            summary?.let { add(it.progressLabel) }
            tokenLabel?.let { add(it) }
            elapsedMs?.let { add(formatActiveTaskElapsed(it)) }
        }.joinToString(" · ")

        var renderedPrimaryText by remember(threadId) { mutableStateOf(livePrimaryText) }
        var renderedMetaText by remember(threadId) { mutableStateOf(liveMetaText) }
        if (isThreadRunning) {
            renderedPrimaryText = livePrimaryText
            renderedMetaText = liveMetaText
        }

        val chevronRotation by animateFloatAsState(
            targetValue = if (trayExpanded) 180f else 0f,
            animationSpec = tween(durationMillis = 200),
            label = "stepPlanChevron",
        )
        val animatedProgress by animateFloatAsState(
            targetValue = summary?.progressFraction ?: 0f,
            animationSpec = tween(durationMillis = 240),
            label = "stepPlanProgress",
        )
        val rowClickable = hasSteps || !footerInView

        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 2.dp),
            shape = RoundedCornerShape(14.dp),
            color = colors.conversationColors().dialog,
            contentColor = colors.onSurface,
            border = BorderStroke(0.75.dp, colors.outlineVariant.copy(alpha = 0.65f)),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 40.dp)
                        .then(
                            if (rowClickable) {
                                Modifier.clickable(role = Role.Button) {
                                    if (hasSteps) trayExpanded = !trayExpanded else onJumpToLatest()
                                }
                            } else {
                                Modifier
                            },
                        )
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AntigravityStepStatusIcon(
                        status = when {
                            summary?.isAllCompleted == true -> CodexPlanStepStatus.completed
                            waitingForAnswer -> CodexPlanStepStatus.pending
                            else -> CodexPlanStepStatus.inProgress
                        },
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = renderedPrimaryText,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    AnimatedVisibility(
                        visible = renderedMetaText.isNotEmpty(),
                        enter = fadeIn(tween(180)),
                        exit = fadeOut(tween(140)),
                    ) {
                        Text(
                            text = renderedMetaText,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFeatureSettings = "tnum",
                            ),
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    if (hasSteps) {
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = stringResource(
                                if (trayExpanded) R.string.agy_steps_collapse_cd else R.string.agy_steps_expand_cd,
                            ),
                            tint = colors.onSurfaceVariant,
                            modifier = Modifier
                                .size(18.dp)
                                .graphicsLayer { rotationZ = chevronRotation },
                        )
                    }
                }

                AnimatedVisibility(
                    visible = hasSteps && trayExpanded,
                    enter = expandVertically(tween(200)) + fadeIn(tween(160)),
                    exit = shrinkVertically(tween(180)) + fadeOut(tween(120)),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.35f))
                        CompositionLocalProvider(LocalOverscrollFactory provides null) {
                            StepsChecklistBody(
                                steps = activeSteps,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 220.dp)
                                    .verticalScroll(rememberScrollState())
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                            )
                        }
                    }
                }

                if (summary != null && summary.totalCount > 0 && !summary.isAllCompleted) {
                    LinearProgressIndicator(
                        progress = { animatedProgress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp)
                            .padding(bottom = 5.dp)
                            .height(2.dp)
                            .clip(RoundedCornerShape(2.dp)),
                        color = colors.primary.copy(alpha = 0.85f),
                        trackColor = colors.outlineVariant.copy(alpha = 0.25f),
                        gapSize = 0.dp,
                        drawStopIndicator = {},
                    )
                }
            }
        }
    }
}
