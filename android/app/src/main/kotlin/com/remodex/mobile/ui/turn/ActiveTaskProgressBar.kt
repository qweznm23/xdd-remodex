package com.remodex.mobile.ui.turn

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.composables.icons.lucide.R as LucideR
import com.remodex.mobile.R
import com.remodex.mobile.core.model.CodexPlanStep
import com.remodex.mobile.core.model.CodexPlanStepStatus
import com.remodex.mobile.ui.theme.composerToolColor
import com.remodex.mobile.ui.theme.conversationColors
import kotlinx.coroutines.delay
import java.util.Locale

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
    turnId: String? = null,
    onJumpToLatest: () -> Unit,
    onStopTurn: () -> Unit,
    modifier: Modifier = Modifier,
    threadId: String = "",
    embedded: Boolean = false,
    initialExpanded: Boolean = false,
) {
    @Suppress("UNUSED_PARAMETER")
    val unusedStop = onStopTurn // Composer bar already provides the primary stop action.
    val visible = shouldShowActiveTaskProgressBar(
        isThreadRunning = isThreadRunning,
        footerInView = footerInView,
        hasActiveSteps = activeSteps.isNotEmpty(),
        waitingForAnswer = waitingForAnswer,
    )
    var trayExpanded by rememberSaveable(threadId, isThreadRunning) { mutableStateOf(initialExpanded) }

    // Keep the running turn's start timestamp sticky across transient timing refreshes or exit animation
    // so elapsed time never blinks out and pops back in abruptly.
    var cachedStartMs by remember(threadId, turnId) { mutableStateOf<Long?>(null) }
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
            summary != null && trayExpanded ->
                stringResource(R.string.step_tray_progress_summary, summary.completedCount, summary.totalCount)
            !summary?.activeStepTitle.isNullOrBlank() -> summary!!.activeStepTitle!!
            waitingForAnswer -> stringResource(R.string.active_task_bar_waiting)
            !statusLabel.isNullOrBlank() -> statusLabel
            else -> stringResource(R.string.active_task_bar_running)
        }
        val liveMeta = TaskMeta(
            progress = summary?.progressLabel?.takeUnless { trayExpanded },
            tokens = tokens?.takeIf { it > 0L },
            elapsed = elapsedMs?.let { formatActiveTaskElapsed(it) },
            turnId = turnId,
        )
        var renderedPrimaryText by remember(threadId) { mutableStateOf(livePrimaryText) }
        var renderedMeta by remember(threadId) { mutableStateOf(liveMeta) }
        if (isThreadRunning) {
            renderedPrimaryText = livePrimaryText
            renderedMeta = liveMeta
        }

        val chevronRotation by animateFloatAsState(
            targetValue = if (trayExpanded) 180f else 0f,
            animationSpec = tween(durationMillis = 200),
            label = "stepPlanChevron",
        )
        val showInlineJump = !footerInView
        val rowClickable = hasSteps || showInlineJump
        val startInset = if (embedded) 17.dp else 20.dp
        val endInset = if (embedded) 14.dp else 20.dp

        val trayContent: @Composable () -> Unit = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = if (embedded) 44.dp else 30.dp)
                        .then(
                            if (rowClickable) {
                                Modifier.clickable(role = Role.Button) {
                                    if (hasSteps) trayExpanded = !trayExpanded else onJumpToLatest()
                                }
                            } else {
                                Modifier
                            },
                        )
                        .padding(
                            start = startInset,
                            end = endInset,
                            top = if (embedded) 11.dp else 2.dp,
                            bottom = if (embedded) 9.dp else 6.dp,
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AntigravityStepStatusIcon(
                        status = when {
                            summary?.isAllCompleted == true -> CodexPlanStepStatus.completed
                            waitingForAnswer -> CodexPlanStepStatus.pending
                            else -> CodexPlanStepStatus.inProgress
                        },
                        modifier = Modifier.size(if (embedded) 16.dp else 14.dp),
                    )
                    Spacer(Modifier.width(if (embedded) 10.dp else 8.dp))
                    // Keep the jump and expand buttons outside the flexible area. Long counts
                    // can move below the status instead of squeezing it or hiding an action.
                    FlowRow(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.End,
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = renderedPrimaryText,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = if (embedded) FontWeight.Medium else FontWeight.Normal,
                            color = if (embedded) colors.onSurface else colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f).widthIn(min = 72.dp),
                        )
                        androidx.compose.animation.AnimatedVisibility(
                            visible = renderedMeta.hasContent,
                            enter = fadeIn(tween(180)) + expandHorizontally(tween(200), expandFrom = Alignment.End),
                            exit = fadeOut(tween(140)) + shrinkHorizontally(tween(180), shrinkTowards = Alignment.End),
                        ) {
                            key(threadId, renderedMeta.turnId) {
                                TaskMetaLabel(renderedMeta, embedded)
                            }
                        }
                    }
                    AnimatedVisibility(
                        visible = showInlineJump,
                        enter = fadeIn(tween(180)) +
                            scaleIn(tween(200), initialScale = 0.8f) +
                            expandHorizontally(tween(200), expandFrom = Alignment.End),
                        exit = fadeOut(tween(140)) +
                            scaleOut(tween(160), targetScale = 0.8f) +
                            shrinkHorizontally(tween(180), shrinkTowards = Alignment.End),
                    ) {
                        Box(modifier = Modifier.padding(start = 8.dp)) {
                            Surface(
                                onClick = onJumpToLatest,
                                shape = CircleShape,
                                color = colors.composerToolColor(),
                                contentColor = colors.onSurfaceVariant,
                                border = BorderStroke(0.5.dp, colors.outlineVariant.copy(alpha = 0.55f)),
                                modifier = Modifier.size(24.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        painter = painterResource(LucideR.drawable.lucide_ic_arrow_down),
                                        contentDescription = stringResource(R.string.step_tray_jump_latest),
                                        modifier = Modifier.size(14.dp),
                                    )
                                }
                            }
                        }
                    }
                    AnimatedVisibility(
                        visible = hasSteps,
                        enter = fadeIn(tween(180)) + expandHorizontally(tween(200), expandFrom = Alignment.End),
                        exit = fadeOut(tween(140)) + shrinkHorizontally(tween(180), shrinkTowards = Alignment.End),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = stringResource(
                                if (trayExpanded) R.string.agy_steps_collapse_cd else R.string.agy_steps_expand_cd,
                            ),
                            tint = colors.onSurfaceVariant,
                            modifier = Modifier
                                .padding(start = 6.dp)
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
                        HorizontalDivider(
                            color = colors.outlineVariant.copy(alpha = 0.35f),
                            modifier = Modifier.padding(horizontal = startInset),
                        )
                        CompositionLocalProvider(LocalOverscrollFactory provides null) {
                            StepsChecklistBody(
                                steps = activeSteps,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 232.dp)
                                    .verticalScroll(rememberScrollState())
                                    .padding(start = startInset, end = endInset, top = 10.dp, bottom = 10.dp),
                            )
                        }
                    }
                }
            }
        }

        // Embedded mode sits inside the unified composer shell (for Step Plan Tray);
        // non-embedded mode is a lightweight frameless status line directly over the reading background.
        trayContent()
    }
}

private data class TaskMeta(val progress: String?, val tokens: Long?, val elapsed: String?, val turnId: String?) {
    val hasContent get() = progress != null || tokens != null || elapsed != null
}

internal fun formatTurnTokenDigits(tokens: Long, locale: Locale): String = String.format(locale, "%,d", tokens)

@Composable
private fun TaskMetaLabel(meta: TaskMeta, embedded: Boolean) {
    val style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
    val color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (embedded) 1f else 0.85f)
    FlowRow(
        modifier = Modifier.padding(start = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(3.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        meta.progress?.let { Text(it, style = style, color = color) }
        meta.tokens?.let { TurnTokenCounter(it, style) }
        meta.elapsed?.let { elapsed ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                Icon(
                    painter = painterResource(LucideR.drawable.lucide_ic_clock),
                    contentDescription = null,
                    tint = color,
                    modifier = Modifier.size(12.dp),
                )
                Text(elapsed, style = style, color = color)
            }
        }
    }
}

@Composable
private fun TurnTokenCounter(tokens: Long, style: TextStyle) {
    val locale = LocalConfiguration.current.locales[0]
    val digits = remember(tokens, locale) { formatTurnTokenDigits(tokens, locale) }
    val description = stringResource(R.string.turn_tokens_exact, tokens)
    val color = MaterialTheme.colorScheme.onSurface
    Row(Modifier.clearAndSetSemantics { contentDescription = description }) {
        val initialLength = remember(locale) { digits.length }
        // Anchor places at the units digit. A carry from 999 to 1,000 must
        // roll all three nines upward even though their next glyph is zero.
        digits.forEachIndexed { index, glyph ->
            val place = digits.lastIndex - index
            key(locale, place) {
                val added = place >= initialLength
                if (glyph.isDigit() || added) {
                    RollingText(glyph.toString(), tokens, style, color, rollInOnEntry = added)
                } else {
                    Text(glyph.toString(), style = style, color = color)
                }
            }
        }
    }
}
