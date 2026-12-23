package com.remodex.mobile.ui.turn

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.remodex.mobile.R
import com.remodex.mobile.core.model.CodexPlanStep
import com.remodex.mobile.core.model.CodexPlanStepStatus
import kotlin.math.PI
import kotlin.math.cos

internal data class AntigravityStepsSummary(
    val completedCount: Int,
    val inProgressCount: Int,
    val totalCount: Int,
    val activeStepTitle: String?,
) {
    val isAllCompleted: Boolean get() = totalCount > 0 && completedCount == totalCount
    val hasInProgress: Boolean get() = inProgressCount > 0
    val progressFraction: Float
        get() = if (totalCount <= 0) 0f else (completedCount.toFloat() / totalCount.toFloat()).coerceIn(0f, 1f)
    val progressLabel: String get() = "$completedCount/$totalCount"
}

internal fun summarizeAntigravitySteps(steps: List<CodexPlanStep>): AntigravityStepsSummary {
    val completed = steps.count { it.status == CodexPlanStepStatus.completed }
    val inProgress = steps.count { it.status == CodexPlanStepStatus.inProgress }
    val activeTitle = steps.firstOrNull { it.status == CodexPlanStepStatus.inProgress }?.step?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?: steps.firstOrNull { it.status == CodexPlanStepStatus.pending }?.step?.trim()
            ?.takeIf { it.isNotEmpty() }
    return AntigravityStepsSummary(
        completedCount = completed,
        inProgressCount = inProgress,
        totalCount = steps.size,
        activeStepTitle = activeTitle,
    )
}

/**
 * Lightweight steps checklist used both inside the inline timeline history (frameless when done)
 * and inside the unified Step Plan Tray above the composer (shared by Codex and Antigravity).
 */
@Composable
internal fun AntigravityStepsCard(
    steps: List<CodexPlanStep>,
    modifier: Modifier = Modifier,
    isLive: Boolean = false,
) {
    if (steps.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    val summary = remember(steps) { summarizeAntigravitySteps(steps) }
    val defaultExpanded = isLive || !summary.isAllCompleted
    var expanded by rememberSaveable(isLive, summary.isAllCompleted, steps.firstOrNull()?.step) {
        mutableStateOf(defaultExpanded)
    }
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 90f else 0f,
        animationSpec = tween(durationMillis = 180),
        label = "stepsChevronRotation",
    )
    val headerTitle = when {
        summary.isAllCompleted -> stringResource(R.string.step_tray_completed_summary, summary.totalCount)
        !expanded && !summary.activeStepTitle.isNullOrBlank() ->
            "${summary.activeStepTitle} · ${summary.progressLabel}"
        else -> stringResource(R.string.step_tray_progress_summary, summary.completedCount, summary.totalCount)
    }

    if (summary.isAllCompleted && !isLive) {
        // Completed historical steps stay frameless & quiet in the conversation stream.
        Column(modifier = modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 36.dp)
                    .clickable(
                        role = Role.Button,
                        onClickLabel = stringResource(
                            if (expanded) R.string.agy_steps_collapse_cd else R.string.agy_steps_expand_cd,
                        ),
                    ) { expanded = !expanded }
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AntigravityStepStatusIcon(
                    status = CodexPlanStepStatus.completed,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = headerTitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant.copy(alpha = 0.78f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = stringResource(
                        if (expanded) R.string.agy_steps_collapse_cd else R.string.agy_steps_expand_cd,
                    ),
                    tint = colors.onSurfaceVariant.copy(alpha = 0.62f),
                    modifier = Modifier
                        .size(16.dp)
                        .graphicsLayer { rotationZ = chevronRotation },
                )
            }
            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(tween(200)) + fadeIn(tween(160)),
                exit = shrinkVertically(tween(180)) + fadeOut(tween(120)),
            ) {
                StepsChecklistBody(
                    steps = steps,
                    modifier = Modifier.padding(start = 6.dp, end = 4.dp, top = 4.dp, bottom = 6.dp),
                )
            }
        }
        return
    }

    // Active / incomplete steps: soft borderless tint, no duplicate pulsing icon in the header.
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = colors.surfaceContainerLow.copy(alpha = 0.72f),
        contentColor = colors.onSurface,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 40.dp)
                    .clickable(
                        role = Role.Button,
                        onClickLabel = stringResource(
                            if (expanded) R.string.agy_steps_collapse_cd else R.string.agy_steps_expand_cd,
                        ),
                    ) { expanded = !expanded }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!expanded) {
                    AntigravityStepStatusIcon(
                        status = if (summary.hasInProgress) CodexPlanStepStatus.inProgress else CodexPlanStepStatus.pending,
                        modifier = Modifier.size(16.dp),
                    )
                }
                Text(
                    text = headerTitle,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = stringResource(
                        if (expanded) R.string.agy_steps_collapse_cd else R.string.agy_steps_expand_cd,
                    ),
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier
                        .size(16.dp)
                        .graphicsLayer { rotationZ = chevronRotation },
                )
            }
            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(tween(200)) + fadeIn(tween(160)),
                exit = shrinkVertically(tween(180)) + fadeOut(tween(120)),
            ) {
                StepsChecklistBody(
                    steps = steps,
                    modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 2.dp, bottom = 10.dp),
                )
            }
        }
    }
}

@Composable
internal fun StepsChecklistBody(
    steps: List<CodexPlanStep>,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        steps.forEachIndexed { index, step ->
            AntigravityStepRow(
                step = step,
                showConnectorBelow = index < steps.lastIndex,
            )
        }
    }
}

@Composable
private fun AntigravityStepRow(
    step: CodexPlanStep,
    showConnectorBelow: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    val statusText = when (step.status) {
        CodexPlanStepStatus.completed -> stringResource(R.string.turn_plan_status_completed)
        CodexPlanStepStatus.inProgress -> stringResource(R.string.turn_plan_status_in_progress)
        CodexPlanStepStatus.pending -> stringResource(R.string.turn_plan_status_pending)
    }
    val textColor = when (step.status) {
        CodexPlanStepStatus.completed -> colors.onSurfaceVariant.copy(alpha = 0.72f)
        CodexPlanStepStatus.inProgress -> colors.onSurface
        CodexPlanStepStatus.pending -> colors.onSurface.copy(alpha = 0.80f)
    }
    val fontWeight = when (step.status) {
        CodexPlanStepStatus.inProgress -> FontWeight.Medium
        else -> FontWeight.Normal
    }
    val connectorColor = if (step.status == CodexPlanStepStatus.completed) {
        colors.outlineVariant.copy(alpha = 0.65f)
    } else {
        colors.outlineVariant.copy(alpha = 0.35f)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .semantics(mergeDescendants = true) {
                contentDescription = "$statusText: ${step.step}"
            },
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Column(
            modifier = Modifier
                .width(18.dp)
                .fillMaxHeight()
                .drawBehind {
                    if (showConnectorBelow) {
                        val x = size.width / 2f
                        val startY = 20.dp.toPx()
                        if (size.height > startY) {
                            drawLine(
                                color = connectorColor,
                                start = Offset(x, startY),
                                end = Offset(x, size.height),
                                strokeWidth = 1.2.dp.toPx(),
                                cap = StrokeCap.Round,
                            )
                        }
                    }
                },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            AntigravityStepStatusIcon(
                status = step.status,
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(16.dp),
            )
        }
        Text(
            text = step.step,
            modifier = Modifier
                .weight(1f)
                .padding(bottom = if (showConnectorBelow) 10.dp else 2.dp),
            style = MaterialTheme.typography.bodySmall,
            fontWeight = fontWeight,
            color = textColor,
        )
    }
}

@Composable
internal fun AntigravityStepStatusIcon(
    status: CodexPlanStepStatus,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    when (status) {
        CodexPlanStepStatus.completed -> {
            val tint = colors.onSurfaceVariant.copy(alpha = 0.72f)
            Canvas(modifier = modifier) {
                val strokePx = 1.25.dp.toPx()
                val radius = (size.minDimension - strokePx) / 2f
                drawCircle(
                    color = tint,
                    radius = radius,
                    style = Stroke(width = strokePx),
                )
                val check = Path().apply {
                    moveTo(size.width * 0.30f, size.height * 0.52f)
                    lineTo(size.width * 0.44f, size.height * 0.66f)
                    lineTo(size.width * 0.71f, size.height * 0.37f)
                }
                drawPath(
                    path = check,
                    color = tint,
                    style = Stroke(
                        width = strokePx,
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round,
                    ),
                )
            }
        }
        CodexPlanStepStatus.inProgress -> {
            val transition = rememberInfiniteTransition(label = "AgyStepDots")
            val phase by transition.animateFloat(
                initialValue = 0f,
                targetValue = 4f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 1200, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart,
                ),
                label = "AgyStepDotsPhase",
            )
            val dotColor = colors.onSurface
            Canvas(modifier = modifier) {
                val cx = size.width / 2f
                val cy = size.height / 2f
                val gap = size.minDimension * 0.21f
                val dotRadius = size.minDimension * 0.13f
                // Clockwise 2x2 dot positions: top-left, top-right, bottom-right, bottom-left.
                val offsets = arrayOf(
                    Offset(cx - gap, cy - gap),
                    Offset(cx + gap, cy - gap),
                    Offset(cx + gap, cy + gap),
                    Offset(cx - gap, cy + gap),
                )
                offsets.forEachIndexed { index, center ->
                    val angle = ((phase - index) / 4f) * (2.0 * PI)
                    val wave = ((cos(angle) + 1.0) / 2.0).toFloat()
                    val alpha = 0.28f + 0.67f * wave
                    drawCircle(
                        color = dotColor.copy(alpha = alpha),
                        radius = dotRadius,
                        center = center,
                    )
                }
            }
        }
        CodexPlanStepStatus.pending -> {
            val tint = colors.onSurfaceVariant.copy(alpha = 0.56f)
            Canvas(modifier = modifier) {
                val strokePx = 1.25.dp.toPx()
                val radius = (size.minDimension - strokePx) / 2f
                drawCircle(
                    color = tint,
                    radius = radius,
                    style = Stroke(width = strokePx),
                )
            }
        }
    }
}
