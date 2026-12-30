package com.remodex.mobile.ui.turn

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.remodex.mobile.R
import com.remodex.mobile.ui.theme.composerToolColor
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Visual energy tier for reasoning effort levels, driving progressive animations and effects
 * from calm minimal/low up to blazing extra/max overdrive.
 */
internal enum class EffortVisualTier(
    val level: Int,
    val continuousMotion: Boolean,
    val particleCount: Int,
) {
    Calm(level = 0, continuousMotion = false, particleCount = 0),
    Balanced(level = 1, continuousMotion = false, particleCount = 0),
    Focused(level = 2, continuousMotion = true, particleCount = 0),
    Blazing(level = 3, continuousMotion = true, particleCount = 3),
    Overdrive(level = 4, continuousMotion = true, particleCount = 5),
}

internal fun resolveEffortVisualTier(
    effortId: String?,
    index: Int,
    totalCount: Int,
): EffortVisualTier {
    val normalized = effortId?.trim()?.lowercase()?.replace('-', '_')?.replace(' ', '_').orEmpty()
    when (normalized) {
        "none", "minimal", "low" -> return EffortVisualTier.Calm
        "medium", "mid" -> return EffortVisualTier.Balanced
        "high" -> return EffortVisualTier.Focused
        "xhigh", "extra_high", "extrahigh", "extra" -> return EffortVisualTier.Blazing
        "max", "ultra" -> return EffortVisualTier.Overdrive
    }
    if (totalCount <= 1) return EffortVisualTier.Balanced
    val fraction = (index.coerceIn(0, totalCount - 1).toFloat() / (totalCount - 1).toFloat())
    return when {
        fraction <= 0.22f -> EffortVisualTier.Calm
        fraction <= 0.52f -> EffortVisualTier.Balanced
        fraction <= 0.76f -> EffortVisualTier.Focused
        fraction < 0.96f -> EffortVisualTier.Blazing
        else -> EffortVisualTier.Overdrive
    }
}

private data class EffortEnergyPalette(
    val fillStart: Color,
    val fillMid: Color,
    val fillEnd: Color,
    val shimmerColor: Color,
    val glowColor: Color,
    val thumbColor: Color,
    val activeTickColor: Color,
    val labelAccent: Color,
)

@Composable
private fun rememberEffortEnergyPalette(
    tier: EffortVisualTier,
    enabled: Boolean,
): EffortEnergyPalette {
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val targetStart: Color
    val targetMid: Color
    val targetEnd: Color
    val targetGlow: Color
    val targetLabel: Color
    val targetThumb: Color
    val targetTick: Color

    if (!enabled) {
        val disabledFill = colors.onSurface.copy(alpha = 0.26f)
        targetStart = disabledFill
        targetMid = disabledFill
        targetEnd = disabledFill
        targetGlow = Color.Transparent
        targetLabel = colors.onSurface.copy(alpha = 0.38f)
        targetThumb = colors.surface
        targetTick = colors.surface.copy(alpha = 0.7f)
    } else when (tier) {
        EffortVisualTier.Calm -> {
            if (isDark) {
                targetStart = Color(0xFF3E434F)
                targetMid = Color(0xFF495060)
                targetEnd = Color(0xFF555E72)
                targetGlow = Color(0xFF7D89A3).copy(alpha = 0.18f)
                targetLabel = colors.onSurfaceVariant
                targetThumb = Color(0xFFF4F6FA)
                targetTick = Color(0xFFDCE2EE)
            } else {
                targetStart = colors.primary.copy(alpha = 0.84f)
                targetMid = colors.primary.copy(alpha = 0.90f)
                targetEnd = colors.primary
                targetGlow = colors.primary.copy(alpha = 0.14f)
                targetLabel = colors.onSurfaceVariant
                targetThumb = Color(0xFFFFFFFF)
                targetTick = Color(0xFFF0F2F5)
            }
        }
        EffortVisualTier.Balanced -> {
            if (isDark) {
                targetStart = Color(0xFF3B4F7A)
                targetMid = Color(0xFF49649C)
                targetEnd = Color(0xFF5B7AC0)
                targetGlow = Color(0xFF6F90DB).copy(alpha = 0.26f)
                targetLabel = Color(0xFFC8D8FA)
                targetThumb = Color(0xFFF8FAFF)
                targetTick = Color(0xFFE6EEFF)
            } else {
                val tint = Color(0xFF2B4C96)
                targetStart = lerp(colors.primary, tint, 0.25f)
                targetMid = lerp(colors.primary, tint, 0.48f)
                targetEnd = lerp(colors.primary, tint, 0.68f)
                targetGlow = tint.copy(alpha = 0.24f)
                targetLabel = colors.onSurface
                targetThumb = Color(0xFFFFFFFF)
                targetTick = Color(0xFFF2F5FF)
            }
        }
        EffortVisualTier.Focused -> {
            if (isDark) {
                targetStart = Color(0xFF5B8CFF)
                targetMid = Color(0xFF7B6CFF)
                targetEnd = Color(0xFF9E7BFF)
                targetGlow = Color(0xFF8B7CFF)
                targetLabel = Color(0xFFB5C7FF)
                targetThumb = Color(0xFFF8FAFF)
                targetTick = Color(0xFFEAF0FF)
            } else {
                targetStart = Color(0xFF1F3B8A)
                targetMid = Color(0xFF3B4CCA)
                targetEnd = Color(0xFF5B4AE2)
                targetGlow = Color(0xFF4E54E8)
                targetLabel = Color(0xFF3946B8)
                targetThumb = Color(0xFFFFFFFF)
                targetTick = Color(0xFFF2F5FF)
            }
        }
        EffortVisualTier.Blazing -> {
            if (isDark) {
                targetStart = Color(0xFF4F7CFF)
                targetMid = Color(0xFF8E54FF)
                targetEnd = Color(0xFFE056FD)
                targetGlow = Color(0xFFC864FF)
                targetLabel = Color(0xFFE2A8FF)
                targetThumb = Color(0xFFFFFBFF)
                targetTick = Color(0xFFFCEEFF)
            } else {
                targetStart = Color(0xFF2742A6)
                targetMid = Color(0xFF6B3FA0)
                targetEnd = Color(0xFFB83280)
                targetGlow = Color(0xFF9F3E9E)
                targetLabel = Color(0xFF7E2D8A)
                targetThumb = Color(0xFFFFFFFF)
                targetTick = Color(0xFFFFF2FA)
            }
        }
        EffortVisualTier.Overdrive -> {
            if (isDark) {
                targetStart = Color(0xFF5E60CE)
                targetMid = Color(0xFFC74B9B)
                targetEnd = Color(0xFFFF8A3D)
                targetGlow = Color(0xFFFF964F)
                targetLabel = Color(0xFFFFB273)
                targetThumb = Color(0xFFFFFDF9)
                targetTick = Color(0xFFFFF5EB)
            } else {
                targetStart = Color(0xFF363399)
                targetMid = Color(0xFF9E2A7E)
                targetEnd = Color(0xFFD95B16)
                targetGlow = Color(0xFFE06424)
                targetLabel = Color(0xFFB8470F)
                targetThumb = Color(0xFFFFFFFF)
                targetTick = Color(0xFFFFF7F0)
            }
        }
    }

    val spec = tween<Color>(durationMillis = 280, easing = FastOutSlowInEasing)
    val fillStart by animateColorAsState(targetStart, spec, label = "EffortFillStart")
    val fillMid by animateColorAsState(targetMid, spec, label = "EffortFillMid")
    val fillEnd by animateColorAsState(targetEnd, spec, label = "EffortFillEnd")
    val glowColor by animateColorAsState(targetGlow, spec, label = "EffortGlow")
    val thumbColor by animateColorAsState(targetThumb, spec, label = "EffortThumb")
    val activeTickColor by animateColorAsState(targetTick, spec, label = "EffortTick")
    val labelAccent by animateColorAsState(targetLabel, spec, label = "EffortLabel")
    val shimmerAlpha = when (tier) {
        EffortVisualTier.Calm, EffortVisualTier.Balanced -> 0f
        EffortVisualTier.Focused -> if (isDark) 0.20f else 0.24f
        EffortVisualTier.Blazing -> if (isDark) 0.30f else 0.34f
        EffortVisualTier.Overdrive -> if (isDark) 0.38f else 0.42f
    }

    return EffortEnergyPalette(
        fillStart = fillStart,
        fillMid = fillMid,
        fillEnd = fillEnd,
        shimmerColor = Color.White.copy(alpha = shimmerAlpha),
        glowColor = glowColor,
        thumbColor = thumbColor,
        activeTickColor = activeTickColor,
        labelAccent = labelAccent,
    )
}

/**
 * Codex-style progressive draggable capsule slider for reasoning effort, enhanced with
 * level-reactive spring physics, impulse ripples, flowing energy sheen, and orbiting sparks.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ComposerEffortSlider(
    title: String,
    options: List<TurnComposerRuntimeOption>,
    selectedId: String?,
    savingId: String?,
    enabled: Boolean,
    onSelect: (TurnComposerRuntimeOption) -> Unit,
    modifier: Modifier = Modifier,
    externalDragValue: Float? = null,
    headerLeading: (@Composable () -> Unit)? = null,
    headerExtra: (@Composable () -> Unit)? = null,
) {
    if (options.size < 2) return
    val colors = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl

    val optionIdsKey = remember(options) { options.map { it.id } }
    var dragValue by remember(optionIdsKey) { mutableStateOf<Float?>(null) }
    var settledId by remember(optionIdsKey) { mutableStateOf<String?>(null) }
    LaunchedEffect(selectedId) {
        if (settledId != null && selectedId == settledId) {
            settledId = null
        }
    }
    val liveDrag = externalDragValue ?: dragValue
    val effectiveSelectedId = settledId ?: selectedId
    val selectedIndex = options.indexOfFirst { it.id == effectiveSelectedId }
    val activeIndexFloat = liveDrag ?: selectedIndex.coerceAtLeast(0).toFloat()
    val highlightedIndex = activeIndexFloat.roundToInt().coerceIn(0, options.lastIndex)
    val currentOption = options.getOrNull(highlightedIndex)
    val hasSelection = selectedIndex >= 0 || liveDrag != null
    val visualTier = resolveEffortVisualTier(
        effortId = currentOption?.id,
        index = highlightedIndex,
        totalCount = options.size,
    )
    val palette = rememberEffortEnergyPalette(tier = visualTier, enabled = enabled)

    // Haptic tick + single impulse shockwave when crossing discrete effort stops.
    var previousHighlighted by remember(optionIdsKey) { mutableIntStateOf(highlightedIndex) }
    val impulseProgress = remember { Animatable(1f) }
    LaunchedEffect(highlightedIndex) {
        if (highlightedIndex != previousHighlighted) {
            if (liveDrag != null) {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }
            previousHighlighted = highlightedIndex
            impulseProgress.snapTo(0f)
            impulseProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 480, easing = LinearOutSlowInEasing),
            )
        }
    }

    val animatedPosition by animateFloatAsState(
        targetValue = activeIndexFloat.coerceIn(0f, options.lastIndex.toFloat()),
        animationSpec = if (liveDrag != null) {
            spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessHigh,
            )
        } else {
            spring(
                dampingRatio = 0.72f,
                stiffness = Spring.StiffnessMedium,
            )
        },
        label = "EffortSliderPosition",
    )

    val thumbScale by animateFloatAsState(
        targetValue = when {
            liveDrag != null -> 1.14f + visualTier.level * 0.02f
            visualTier == EffortVisualTier.Overdrive -> 1.05f
            visualTier == EffortVisualTier.Blazing -> 1.02f
            else -> 1f
        },
        animationSpec = spring(
            dampingRatio = 0.56f,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "EffortThumbScale",
    )

    // Only run continuous frame clock animations for High / Extra / Max tiers while enabled.
    val phase: Float
    val pulse: Float
    if (enabled && visualTier.continuousMotion) {
        val infinite = rememberInfiniteTransition(label = "EffortEnergyMotion")
        val cycleMs = when (visualTier) {
            EffortVisualTier.Focused -> 2600
            EffortVisualTier.Blazing -> 1850
            EffortVisualTier.Overdrive -> 1350
            else -> 2600
        }
        val animatedPhase by infinite.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = cycleMs, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "EffortShimmerPhase",
        )
        val animatedPulse by infinite.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = (cycleMs * 0.62f).roundToInt(), easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "EffortGlowPulse",
        )
        phase = animatedPhase
        pulse = animatedPulse
    } else {
        phase = 0f
        pulse = 0f
    }

    val last = options.lastIndex
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val trackBackground = colors.composerToolColor()
    val trackBorder = colors.outlineVariant.copy(alpha = 0.72f)
    val inactiveTickColor = colors.onSurfaceVariant.copy(alpha = 0.46f)

    fun commit(index: Int) {
        val target = options.getOrNull(index.coerceIn(0, last)) ?: return
        if (enabled && target.enabled) {
            if (target.id != selectedId) {
                settledId = target.id
                onSelect(target)
            } else {
                settledId = null
            }
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            headerLeading?.invoke()
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = colors.onSurface,
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
            headerExtra?.invoke()
            if (savingId != null) {
                CircularProgressIndicator(
                    modifier = Modifier.size(13.dp),
                    strokeWidth = 1.8.dp,
                    color = palette.labelAccent,
                )
            } else {
                EffortTierEmblem(
                    tier = visualTier,
                    color = palette.labelAccent,
                    phase = phase,
                    pulse = pulse,
                )
            }
            AnimatedContent(
                targetState = highlightedIndex to (currentOption?.label ?: stringResource(R.string.composer_effort_unavailable)),
                transitionSpec = {
                    val movingUp = targetState.first >= initialState.first
                    (slideInVertically { h -> if (movingUp) h / 2 else -h / 2 } + fadeIn(tween(160)))
                        .togetherWith(
                            slideOutVertically { h -> if (movingUp) -h / 2 else h / 2 } + fadeOut(tween(120)),
                        )
                        .using(SizeTransform(clip = false))
                },
                label = "EffortValueLabel",
            ) { (_, labelText) ->
                Text(
                    text = labelText,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (visualTier.level >= 2) FontWeight.SemiBold else FontWeight.Medium,
                    color = palette.labelAccent,
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(44.dp),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.matchParentSize()) {
                val trackHeight = min(40.dp.toPx(), size.width)
                val trackTop = center.y - trackHeight / 2f
                val startCenter = trackHeight / 2f
                val endCenter = size.width - trackHeight / 2f
                fun xAt(fraction: Float): Float {
                    val f = if (rtl) 1f - fraction else fraction
                    return startCenter + (endCenter - startCenter) * f.coerceIn(0f, 1f)
                }

                // Outer capsule track + crisp border (never invisible on monochrome dialog chrome).
                drawRoundRect(
                    color = trackBackground,
                    topLeft = Offset(0f, trackTop),
                    size = Size(size.width, trackHeight),
                    cornerRadius = CornerRadius(trackHeight / 2f),
                )
                val outerStroke = if (focused) 1.8.dp.toPx() else 0.75.dp.toPx()
                val outerBorderColor = when {
                    focused -> colors.primary
                    visualTier == EffortVisualTier.Overdrive && enabled ->
                        lerp(trackBorder, palette.glowColor.copy(alpha = 0.62f), 0.45f + 0.35f * pulse)
                    visualTier == EffortVisualTier.Blazing && enabled ->
                        lerp(trackBorder, palette.glowColor.copy(alpha = 0.48f), 0.3f + 0.25f * pulse)
                    else -> trackBorder
                }
                drawRoundRect(
                    color = outerBorderColor,
                    topLeft = Offset(outerStroke / 2f, trackTop + outerStroke / 2f),
                    size = Size(size.width - outerStroke, trackHeight - outerStroke),
                    cornerRadius = CornerRadius((trackHeight - outerStroke) / 2f),
                    style = Stroke(width = outerStroke),
                )

                val innerPad = 3.5.dp.toPx()
                val fillRadius = trackHeight / 2f - innerPad
                val anchorX = xAt(0f)
                val thumbX = xAt(if (last > 0) animatedPosition / last.toFloat() else 0f)
                val fillLeft = min(anchorX, thumbX) - fillRadius
                val fillWidth = abs(anchorX - thumbX) + fillRadius * 2f

                if (hasSelection) {
                    val fillRect = Rect(
                        left = fillLeft,
                        top = center.y - fillRadius,
                        right = fillLeft + fillWidth,
                        bottom = center.y + fillRadius,
                    )
                    val fillBrush = Brush.horizontalGradient(
                        colors = if (rtl) {
                            listOf(palette.fillEnd, palette.fillMid, palette.fillStart)
                        } else {
                            listOf(palette.fillStart, palette.fillMid, palette.fillEnd)
                        },
                        startX = fillRect.left,
                        endX = fillRect.right.coerceAtLeast(fillRect.left + 1f),
                    )
                    drawRoundRect(
                        brush = fillBrush,
                        topLeft = fillRect.topLeft,
                        size = fillRect.size,
                        cornerRadius = CornerRadius(fillRadius),
                    )

                    // Flowing energy shimmer beam clipped inside the active fill capsule.
                    if (enabled && visualTier.continuousMotion && fillWidth > fillRadius * 1.4f) {
                        val clipPath = Path().apply {
                            addRoundRect(RoundRect(fillRect, CornerRadius(fillRadius)))
                        }
                        clipPath(clipPath) {
                            drawFlowingEnergySheen(
                                fillRect = fillRect,
                                shimmerColor = palette.shimmerColor,
                                phase = phase,
                                rtl = rtl,
                                dualBeam = visualTier == EffortVisualTier.Overdrive,
                            )
                        }
                    }
                }

                // Discrete stop tick dots along the capsule centerline.
                val dotRadius = 2.1.dp.toPx()
                for (i in 0..last) {
                    val tickX = xAt(i.toFloat() / last.toFloat())
                    val covered = hasSelection && i <= animatedPosition + 0.05f
                    drawCircle(
                        color = if (covered) palette.activeTickColor else inactiveTickColor,
                        radius = dotRadius,
                        center = Offset(tickX, center.y),
                    )
                }

                if (hasSelection) {
                    val thumbCenter = Offset(thumbX, center.y)
                    val baseThumbRadius = fillRadius * 0.70f
                    val liveThumbRadius = baseThumbRadius * thumbScale

                    // Breathing radial aura around thumb for Focused / Blazing / Overdrive.
                    if (enabled && visualTier.level >= 2) {
                        val auraMultiplier = when (visualTier) {
                            EffortVisualTier.Focused -> 1.42f + 0.16f * pulse
                            EffortVisualTier.Blazing -> 1.62f + 0.24f * pulse
                            EffortVisualTier.Overdrive -> 1.82f + 0.30f * pulse
                            else -> 1.25f
                        }
                        val auraAlpha = when (visualTier) {
                            EffortVisualTier.Focused -> 0.22f + 0.10f * pulse
                            EffortVisualTier.Blazing -> 0.30f + 0.14f * pulse
                            EffortVisualTier.Overdrive -> 0.38f + 0.16f * pulse
                            else -> 0.15f
                        }
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(
                                    palette.glowColor.copy(alpha = auraAlpha),
                                    palette.glowColor.copy(alpha = 0f),
                                ),
                                center = thumbCenter,
                                radius = liveThumbRadius * auraMultiplier,
                            ),
                            radius = liveThumbRadius * auraMultiplier,
                            center = thumbCenter,
                        )
                    }

                    // Single-shot impulse ripple ring when stepping between levels.
                    val impulse = impulseProgress.value
                    if (enabled && impulse < 0.99f) {
                        val maxBurstScale = 1.45f + visualTier.level * 0.22f
                        val ringRadius = liveThumbRadius * (1f + impulse * (maxBurstScale - 1f))
                        val ringAlpha = (1f - impulse) * (0.28f + visualTier.level * 0.10f)
                        drawCircle(
                            color = palette.thumbColor.copy(alpha = ringAlpha.coerceIn(0f, 0.75f)),
                            radius = ringRadius,
                            center = thumbCenter,
                            style = Stroke(width = (2.dp.toPx() * (1f - impulse * 0.5f)).coerceAtLeast(0.8f)),
                        )
                    }

                    // Orbiting micro-sparks for Blazing (Extra) and Overdrive (Max/Ultra).
                    if (enabled && visualTier.particleCount > 0) {
                        drawOrbitingSparks(
                            center = thumbCenter,
                            orbitRadius = liveThumbRadius * (1.28f + 0.08f * pulse),
                            count = visualTier.particleCount,
                            phase = phase,
                            sparkColor = palette.thumbColor,
                            glowColor = palette.glowColor,
                        )
                    }

                    // Crisp high-contrast thumb disc.
                    drawCircle(
                        color = palette.thumbColor,
                        radius = liveThumbRadius,
                        center = thumbCenter,
                    )
                }
            }

            Slider(
                value = activeIndexFloat.coerceIn(0f, last.toFloat()),
                onValueChange = { raw ->
                    dragValue = raw.coerceIn(0f, last.toFloat())
                },
                onValueChangeFinished = {
                    val targetIdx = dragValue?.roundToInt()?.coerceIn(0, last)
                    dragValue = null
                    if (targetIdx != null) commit(targetIdx)
                },
                interactionSource = interaction,
                enabled = enabled,
                valueRange = 0f..last.toFloat(),
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics {
                        contentDescription = title
                        stateDescription = currentOption?.label.orEmpty()
                        progressBarRangeInfo = ProgressBarRangeInfo(
                            current = highlightedIndex.toFloat(),
                            range = 0f..last.toFloat(),
                            steps = (last - 1).coerceAtLeast(0),
                        )
                        if (enabled) {
                            setProgress { desired ->
                                commit(desired.roundToInt().coerceIn(0, last))
                                true
                            }
                        }
                    }
                    .onPreviewKeyEvent { event ->
                        val delta = when (event.key) {
                            Key.DirectionRight -> if (rtl) -1 else 1
                            Key.DirectionLeft -> if (rtl) 1 else -1
                            Key.DirectionUp -> 1
                            Key.DirectionDown -> -1
                            else -> return@onPreviewKeyEvent false
                        }
                        if (!enabled) return@onPreviewKeyEvent false
                        if (event.type == KeyEventType.KeyDown) {
                            val base = if (selectedIndex >= 0) selectedIndex else highlightedIndex
                            commit((base + delta).coerceIn(0, last))
                        }
                        true
                    },
                thumb = { Spacer(Modifier.size(40.dp)) },
                track = { Spacer(Modifier.fillMaxWidth().height(38.dp)) },
            )
        }
    }
}

private fun DrawScope.drawFlowingEnergySheen(
    fillRect: Rect,
    shimmerColor: Color,
    phase: Float,
    rtl: Boolean,
    dualBeam: Boolean,
) {
    val bandWidth = (fillRect.width * 0.48f).coerceAtLeast(28.dp.toPx())
    fun drawBeam(p: Float, alphaScale: Float) {
        val travel = fillRect.width + bandWidth * 2f
        val progress = if (rtl) 1f - p else p
        val beamCenter = fillRect.left - bandWidth + travel * progress
        drawRect(
            brush = Brush.horizontalGradient(
                colors = listOf(
                    Color.Transparent,
                    shimmerColor.copy(alpha = shimmerColor.alpha * alphaScale),
                    Color.Transparent,
                ),
                startX = beamCenter - bandWidth / 2f,
                endX = beamCenter + bandWidth / 2f,
            ),
            topLeft = fillRect.topLeft,
            size = fillRect.size,
        )
    }
    drawBeam(phase, 1f)
    if (dualBeam) {
        drawBeam((phase + 0.5f) % 1f, 0.65f)
    }
}

private fun DrawScope.drawOrbitingSparks(
    center: Offset,
    orbitRadius: Float,
    count: Int,
    phase: Float,
    sparkColor: Color,
    glowColor: Color,
) {
    val twoPi = (PI * 2.0).toFloat()
    for (i in 0 until count) {
        val seedOffset = i.toFloat() / count.toFloat()
        val angle = (phase + seedOffset) * twoPi
        val wobble = 1f + 0.10f * sin((phase * 2f + seedOffset) * twoPi)
        val pos = Offset(
            x = center.x + cos(angle) * orbitRadius * wobble,
            y = center.y + sin(angle) * orbitRadius * 0.86f * wobble,
        )
        val twinkle = 0.55f + 0.45f * (0.5f + 0.5f * sin((phase * 3f + seedOffset * 1.7f) * twoPi))
        val r = (1.5.dp.toPx() + (i % 2) * 0.45.dp.toPx()) * twinkle
        drawCircle(
            color = glowColor.copy(alpha = 0.42f * twinkle),
            radius = r * 1.9f,
            center = pos,
        )
        drawCircle(
            color = sparkColor.copy(alpha = (0.78f * twinkle).coerceIn(0.25f, 0.96f)),
            radius = r,
            center = pos,
        )
    }
}

@Composable
private fun EffortTierEmblem(
    tier: EffortVisualTier,
    color: Color,
    phase: Float,
    pulse: Float,
) {
    val emblemScale by animateFloatAsState(
        targetValue = 0.86f + tier.level * 0.06f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMedium),
        label = "EffortEmblemScale",
    )
    Canvas(modifier = Modifier.size(14.dp)) {
        val c = center
        val r = (size.minDimension / 2f) * emblemScale
        if (tier.level == 0) {
            // Calm: clean subtle soft dot
            drawCircle(color = color.copy(alpha = 0.72f), radius = r * 0.42f, center = c)
            return@Canvas
        }

        if (tier.level >= 2) {
            val glowRadius = r * (1.15f + 0.25f * pulse)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        color.copy(alpha = 0.30f + 0.16f * pulse),
                        color.copy(alpha = 0f),
                    ),
                    center = c,
                    radius = glowRadius,
                ),
                radius = glowRadius,
                center = c,
            )
        }

        // 4-point spark star scaling in sharpness and energy with tier.
        val outer = r * (if (tier.level >= 3) 0.86f + 0.10f * pulse else 0.74f)
        val inner = outer * 0.30f
        val starPath = Path().apply {
            moveTo(c.x, c.y - outer)
            quadraticTo(c.x + inner * 0.35f, c.y - inner * 0.35f, c.x + outer, c.y)
            quadraticTo(c.x + inner * 0.35f, c.y + inner * 0.35f, c.x, c.y + outer)
            quadraticTo(c.x - inner * 0.35f, c.y + inner * 0.35f, c.x - outer, c.y)
            quadraticTo(c.x - inner * 0.35f, c.y - inner * 0.35f, c.x, c.y - outer)
            close()
        }
        drawPath(path = starPath, color = color)

        if (tier.level >= 3) {
            val angle = phase * (PI * 2.0).toFloat()
            val satDist = r * 0.78f
            val satPos = Offset(c.x + cos(angle) * satDist, c.y + sin(angle) * satDist)
            drawCircle(color = color.copy(alpha = 0.88f), radius = 1.3.dp.toPx(), center = satPos)
            if (tier == EffortVisualTier.Overdrive) {
                val satPos2 = Offset(c.x - cos(angle) * satDist, c.y - sin(angle) * satDist)
                drawCircle(color = color.copy(alpha = 0.78f), radius = 1.15.dp.toPx(), center = satPos2)
            }
        }
    }
}
