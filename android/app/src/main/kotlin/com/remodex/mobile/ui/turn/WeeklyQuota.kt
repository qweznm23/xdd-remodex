package com.remodex.mobile.ui.turn

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.composables.icons.lucide.R as LucideR
import com.remodex.mobile.R
import com.remodex.mobile.core.model.AntigravityAccountSnapshot
import com.remodex.mobile.core.model.AntigravityQuotaGroup
import com.remodex.mobile.core.model.CodexRateLimitWindow
import com.remodex.mobile.core.model.accountFiveHourQuota
import com.remodex.mobile.core.model.accountWeeklyQuota
import com.remodex.mobile.ui.LocalCodexRepository
import com.remodex.mobile.ui.sidebar.RemodexCircleIconButton
import com.remodex.mobile.ui.theme.RemodexAnchoredMenu
import com.remodex.mobile.ui.theme.conversationColors
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.delay

internal const val QUOTA_FIVE_HOUR_ALERT_PERCENT = 20

internal data class QuotaBadgeDisplay(
    val percent: Int?,
    val secondaryWeeklyPercent: Int? = null,
    val brand: ModelBrand,
    val isExhausted: Boolean,
    val isLow: Boolean,
) {
    val isDualCapsule: Boolean
        get() = percent != null && secondaryWeeklyPercent != null
}

internal fun resolveBrandForAgyGroup(group: AntigravityQuotaGroup?, modelId: String?): ModelBrand {
    if (!modelId.isNullOrBlank()) return resolveModelBrand(modelId, modelId)
    val name = group?.name?.lowercase().orEmpty()
    return when {
        name.contains("claude") || name.contains("3p") -> ModelBrand.Claude
        else -> ModelBrand.Gemini
    }
}

internal fun resolveWindowedQuotaDisplay(
    weeklyPercent: Int?,
    fiveHourPercent: Int?,
    brand: ModelBrand,
): QuotaBadgeDisplay {
    val showFiveHourAlertDual = weeklyPercent != null &&
        weeklyPercent > 0 &&
        fiveHourPercent != null &&
        fiveHourPercent <= QUOTA_FIVE_HOUR_ALERT_PERCENT
    if (showFiveHourAlertDual) {
        return QuotaBadgeDisplay(
            percent = fiveHourPercent,
            secondaryWeeklyPercent = weeklyPercent,
            brand = brand,
            isExhausted = fiveHourPercent <= 0,
            isLow = fiveHourPercent in 1..QUOTA_FIVE_HOUR_ALERT_PERCENT,
        )
    }
    val primary = weeklyPercent ?: fiveHourPercent
    return QuotaBadgeDisplay(
        percent = primary,
        secondaryWeeklyPercent = null,
        brand = brand,
        isExhausted = primary != null && primary <= 0,
        isLow = primary != null && primary in 1..QUOTA_FIVE_HOUR_ALERT_PERCENT,
    )
}

internal fun resolveChatQuotaBadgeDisplay(
    isAntigravity: Boolean,
    activeAgyModelId: String?,
    agySnapshot: AntigravityAccountSnapshot?,
    codexWeekly: CodexRateLimitWindow?,
    codexFiveHour: CodexRateLimitWindow?,
): QuotaBadgeDisplay {
    if (isAntigravity) {
        val activeSnapshot = agySnapshot?.takeIf { it.enabled }
        val group = activeSnapshot?.groupForModel(activeAgyModelId)
        val weeklyPct = group?.weeklyBucket?.takeUnless { it.disabled }?.remainingPercent
            ?: group?.takeIf { it.fiveHourBucket == null }?.bindingBucket?.remainingPercent
        val fiveHourPct = group?.fiveHourBucket?.takeUnless { it.disabled }?.remainingPercent
        val brand = resolveBrandForAgyGroup(group, activeAgyModelId)
        return resolveWindowedQuotaDisplay(
            weeklyPercent = weeklyPct,
            fiveHourPercent = fiveHourPct,
            brand = brand,
        )
    }
    return resolveWindowedQuotaDisplay(
        weeklyPercent = codexWeekly?.remainingPercent,
        fiveHourPercent = codexFiveHour?.remainingPercent,
        brand = ModelBrand.OpenAi,
    )
}

@Composable
internal fun currentWeeklyQuota(): CodexRateLimitWindow? {
    val buckets by LocalCodexRepository.current.rateLimitBuckets.collectAsStateWithLifecycle()
    val window = remember(buckets) { accountWeeklyQuota(buckets) }
    val reset = window?.resetsAt ?: return window
    return key(reset) {
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        var expired by remember { mutableStateOf(!Instant.now().isBefore(reset)) }
        LaunchedEffect(reset, lifecycle) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                delay(Duration.between(Instant.now(), reset).toMillis().coerceAtLeast(0))
                expired = true
            }
        }
        window.takeUnless { expired }
    }
}

@Composable
internal fun currentFiveHourQuota(): CodexRateLimitWindow? {
    val buckets by LocalCodexRepository.current.rateLimitBuckets.collectAsStateWithLifecycle()
    val window = remember(buckets) { accountFiveHourQuota(buckets) }
    val reset = window?.resetsAt ?: return window
    return key(reset) {
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        var expired by remember { mutableStateOf(!Instant.now().isBefore(reset)) }
        LaunchedEffect(reset, lifecycle) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                delay(Duration.between(Instant.now(), reset).toMillis().coerceAtLeast(0))
                expired = true
            }
        }
        window.takeUnless { expired }
    }
}

@Composable
internal fun weeklyQuotaLabel(window: CodexRateLimitWindow?): String =
    if (window == null) stringResource(R.string.weekly_quota_unknown)
    else stringResource(R.string.weekly_quota_summary, window.remainingPercent)

@Composable
internal fun weeklyQuotaCountdown(reset: Instant, compact: Boolean = false): String {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val now by produceState(Instant.now(), lifecycle, reset) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = Instant.now()
                delay(60_000L)
            }
        }
    }
    val minutes = remainingQuotaResetMinutes(reset, now)
    if (compact && minutes >= 1440) {
        val days = minutes / 1440
        val hours = minutes % 1440 / 60
        return if (hours == 0L) stringResource(R.string.session_info_reset_days, days)
        else stringResource(R.string.session_info_reset_days_hours, days, hours)
    }
    return quotaCountdownText(minutes)
}

@Composable
internal fun quotaCountdownText(minutes: Long?): String = when {
    minutes == null -> "—"
    minutes == 0L -> stringResource(R.string.usage_reset_due)
    minutes >= 1440 -> stringResource(R.string.usage_reset_in_days, minutes / 1440, minutes % 1440 / 60)
    minutes >= 60 -> stringResource(R.string.usage_reset_in_hours, minutes / 60, minutes % 60)
    else -> stringResource(R.string.usage_reset_in_minutes, minutes)
}

@Composable
internal fun WeeklyQuotaMoreMenu(
    description: String,
    expanded: Boolean,
    setExpanded: (Boolean) -> Unit,
    onOpenSettings: (() -> Unit)? = null,
    sessionPanel: Boolean = false,
    running: Boolean = false,
    environment: (@Composable () -> Unit)? = null,
    items: @Composable () -> Unit,
) {
    val repository = LocalCodexRepository.current
    val activeThreadId by repository.activeThreadId.collectAsStateWithLifecycle()
    val threads by repository.threads.collectAsStateWithLifecycle()
    val selectedModelId by repository.selectedModelId.collectAsStateWithLifecycle()
    val agySnapshot by repository.antigravityAccount.collectAsStateWithLifecycle()
    val activeThread = remember(activeThreadId, threads) { threads.firstOrNull { it.id == activeThreadId } }
    val isAgyActive = activeThreadId?.startsWith("antigravity:") == true
    val agyGroups = remember(agySnapshot) { agySnapshot?.takeIf { it.enabled }?.groups.orEmpty() }
    val agyModel = remember(isAgyActive, selectedModelId, activeThread?.model) {
        if (!isAgyActive) null
        else selectedModelId?.takeIf { it.startsWith("antigravity/") } ?: activeThread?.model
    }
    val agyGroup = remember(agySnapshot, agyModel) { agySnapshot?.takeIf { it.enabled }?.groupForModel(agyModel) }
    val agyWeekly = remember(agyGroup) { agyGroup?.weeklyBucket ?: agyGroup?.bindingBucket }
    val agyFiveHour = remember(agyGroup) { agyGroup?.fiveHourBucket }

    val window = currentWeeklyQuota()
    val codexFiveHour = currentFiveHourQuota()
    val codexLabel = weeklyQuotaLabel(window)
    val agyLabel = when {
        agyWeekly == null -> stringResource(R.string.agy_quota_unknown)
        agyGroup != null -> "Antigravity · ${agyGroup.shortLabel} ${agyGroupCompactWindows(agyGroup)}"
        else -> stringResource(R.string.agy_quota_summary, agyWeekly.remainingPercent)
    }

    val badgeDisplay = remember(isAgyActive, agyModel, agySnapshot, window, codexFiveHour) {
        resolveChatQuotaBadgeDisplay(
            isAntigravity = isAgyActive,
            activeAgyModelId = agyModel,
            agySnapshot = agySnapshot,
            codexWeekly = window,
            codexFiveHour = codexFiveHour,
        )
    }
    val badgeAccessibilityLabel = when {
        !sessionPanel -> description
        isAgyActive -> agyLabel
        else -> codexLabel
    }

    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val amberAlert = if (isDark) Color(0xFFFFB74D) else Color(0xFFD97706)
    val targetRingColor = when {
        badgeDisplay.isExhausted -> colors.error
        badgeDisplay.isLow -> amberAlert
        else -> colors.primary
    }
    val targetNumberColor = when {
        badgeDisplay.isExhausted -> colors.error
        badgeDisplay.isLow -> amberAlert
        else -> colors.onSurface
    }
    val ringColor by animateColorAsState(targetRingColor, tween(220), label = "QuotaRingColor")
    val numberColor by animateColorAsState(targetNumberColor, tween(220), label = "QuotaNumberColor")
    val track = if (badgeDisplay.isExhausted) {
        colors.error.copy(alpha = if (isDark) 0.38f else 0.32f)
    } else {
        colors.outlineVariant
    }
    val cutoutBg = colors.conversationColors().reading
    var usageSheetProvider by remember { mutableStateOf<UsageQuotaProvider?>(null) }
    var infoDeviceId by remember { mutableStateOf<String?>(null) }
    var artifactsThreadId by remember { mutableStateOf<String?>(null) }
    var localhostPreviewOpen by remember { mutableStateOf(false) }
    val fontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceAtLeast(1f)

    val targetRingWidth: Dp = remember(badgeDisplay.percent, badgeDisplay.secondaryWeeklyPercent) {
        if (!badgeDisplay.isDualCapsule) {
            34.dp
        } else {
            val totalChars = badgeDisplay.percent.toString().length + badgeDisplay.secondaryWeeklyPercent.toString().length
            when {
                totalChars >= 5 -> 64.dp
                totalChars == 4 -> 58.dp
                else -> 54.dp
            }
        }
    }
    val animatedRingWidth by animateDpAsState(
        targetValue = targetRingWidth,
        animationSpec = spring(
            dampingRatio = 0.74f,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "QuotaStadiumWidth",
    )
    val animatedProgress by animateFloatAsState(
        targetValue = ((badgeDisplay.percent ?: 0) / 100f).coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 260),
        label = "QuotaStadiumProgress",
    )
    val outerBadgeWidth = (animatedRingWidth + 6.dp).coerceAtLeast(40.dp)

    val badge: @Composable () -> Unit = {
        if (!sessionPanel) {
            Icon(
                painter = painterResource(LucideR.drawable.lucide_ic_ellipsis),
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = colors.onSurface,
            )
        } else {
            val pct = badgeDisplay.percent
            val weeklySecondary = badgeDisplay.secondaryWeeklyPercent
            Box(
                modifier = Modifier
                    .width(outerBadgeWidth)
                    .height(40.dp)
                    .clearAndSetSemantics {},
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .width(animatedRingWidth)
                        .height(34.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    StadiumQuotaRing(
                        progress = if (pct == null) null else animatedProgress,
                        ringColor = ringColor,
                        trackColor = track,
                        strokeWidth = 2.2.dp,
                        modifier = Modifier.matchParentSize(),
                    )
                    if (weeklySecondary != null && pct != null) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            modifier = Modifier.padding(horizontal = 6.dp),
                        ) {
                            Text(
                                text = pct.toString(),
                                maxLines = 1,
                                softWrap = false,
                                color = numberColor,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontSize = (11.5f / fontScale).sp,
                                    lineHeight = (13f / fontScale).sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFeatureSettings = "tnum",
                                ),
                            )
                            Text(
                                text = "·",
                                maxLines = 1,
                                softWrap = false,
                                color = colors.onSurfaceVariant.copy(alpha = 0.72f),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = (10f / fontScale).sp,
                                    lineHeight = (12f / fontScale).sp,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                            )
                            Text(
                                text = weeklySecondary.toString(),
                                maxLines = 1,
                                softWrap = false,
                                color = colors.onSurfaceVariant,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = (10.5f / fontScale).sp,
                                    lineHeight = (12f / fontScale).sp,
                                    fontWeight = FontWeight.Medium,
                                    fontFeatureSettings = "tnum",
                                ),
                            )
                        }
                    } else {
                        Text(
                            text = pct?.toString() ?: "—",
                            maxLines = 1,
                            softWrap = false,
                            color = numberColor,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontSize = (12f / fontScale).sp,
                                lineHeight = (14f / fontScale).sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFeatureSettings = "tnum",
                            ),
                        )
                    }
                }
                // Corner brand micro-badge with a background-colored halo cutout over the ring.
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .offset(x = (-1).dp, y = 1.dp)
                        .size(15.dp)
                        .clip(CircleShape)
                        .background(cutoutBg)
                        .padding(1.5.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    when (badgeDisplay.brand) {
                        ModelBrand.Gemini -> Icon(
                            painter = painterResource(R.drawable.ic_model_gemini),
                            contentDescription = null,
                            tint = Color.Unspecified,
                            modifier = Modifier.size(11.dp),
                        )
                        ModelBrand.Claude -> Icon(
                            painter = painterResource(R.drawable.ic_model_claude),
                            contentDescription = null,
                            tint = Color.Unspecified,
                            modifier = Modifier.size(11.dp),
                        )
                        ModelBrand.OpenAi -> Icon(
                            painter = painterResource(R.drawable.ic_model_openai),
                            contentDescription = null,
                            tint = colors.onSurface.copy(alpha = 0.85f),
                            modifier = Modifier.size(10.dp),
                        )
                    }
                }
            }
        }
    }
    // A detail sheet replaces the popup; ordinary dismissals keep the return-to-anchor transition.
    val transition = if (usageSheetProvider != null || infoDeviceId != null || artifactsThreadId != null || localhostPreviewOpen) null else updateTransition(expanded, label = "Quota menu")
    Box {
        if (sessionPanel) {
            val buttonCd = "$description · $badgeAccessibilityLabel"
            Box(
                modifier = Modifier
                    .height(48.dp)
                    .widthIn(min = 48.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button) { setExpanded(true) }
                    .semantics { contentDescription = buttonCd }
                    .padding(horizontal = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                badge()
            }
        } else {
            RemodexCircleIconButton(
                onClick = { setExpanded(true) },
                contentDescription = description,
                size = 40.dp,
                icon = badge,
            )
        }
        val width = if (sessionPanel) {
            val available = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.dp - 24.dp
            val preferred = 296.dp * androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceIn(1f, 1.3f)
            available.coerceIn(48.dp, preferred)
        } else null
        if (transition != null) RemodexAnchoredMenu(
            transition = transition,
            onDismiss = { setExpanded(false) },
            panelWidth = width,
            badgeWidth = if (sessionPanel) animatedRingWidth else 34.dp,
            badgeHeight = 34.dp,
            badge = null,
        ) {
            val openUsage: (UsageQuotaProvider) -> Unit = { provider ->
                setExpanded(false)
                usageSheetProvider = provider
            }
            if (sessionPanel) {
                SessionInfoOverview(
                    quota = window,
                    codexFiveHour = codexFiveHour,
                    agyGroup = agyGroup,
                    agyAllGroups = agyGroups,
                    agyWeekly = agyWeekly,
                    agyFiveHour = agyFiveHour,
                    isAntigravity = isAgyActive,
                    running = running,
                    onUsage = { openUsage(if (isAgyActive) UsageQuotaProvider.Antigravity else UsageQuotaProvider.Codex) },
                    onSettings = onOpenSettings?.let { open ->
                        {
                            setExpanded(false)
                            open()
                        }
                    },
                )
                environment?.invoke()
                if (isAgyActive && !activeThreadId.isNullOrBlank()) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.agy_artifacts_menu_item)) },
                        onClick = { artifactsThreadId = activeThreadId; setExpanded(false) },
                    )
                }
                val deviceId by repository.relayMacDeviceId.collectAsStateWithLifecycle()
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.localhost_preview_menu_item)) },
                    enabled = deviceId != null,
                    onClick = { localhostPreviewOpen = true; setExpanded(false) },
                )
                DropdownMenuItem(text = { Text(stringResource(R.string.host_system_info)) }, enabled = deviceId != null,
                    onClick = { infoDeviceId = deviceId; setExpanded(false) })
                HorizontalDivider()
            }
            items()
        }
    }
    usageSheetProvider?.let { provider ->
        ThreadUsageStatusBottomSheet(
            visible = true,
            onDismiss = { usageSheetProvider = null },
            threadId = activeThreadId.orEmpty(),
            repository = repository,
            initialProvider = provider,
        )
    }
    infoDeviceId?.let { device ->
        val cwd = activeThread?.cwd
        com.remodex.mobile.ui.mydevices.HostSystemInfoSheet(repository, device, cwd) { infoDeviceId = null }
    }
    artifactsThreadId?.let { targetThreadId ->
        AntigravityArtifactsSheet(
            repository = repository,
            threadId = targetThreadId,
            cwd = activeThread?.cwd,
            onDismiss = { artifactsThreadId = null },
        )
    }
    if (localhostPreviewOpen) {
        LocalhostPreviewSheet(
            initialUrl = null,
            repository = repository,
            onDismiss = { localhostPreviewOpen = false },
        )
    }
}

/**
 * Stadium / pill progress ring that smoothly morphs between a pure circle (when width == height)
 * and a rounded stadium pill (when width > height), starting clockwise from 12 o'clock top-center.
 */
@Composable
internal fun StadiumQuotaRing(
    progress: Float?,
    ringColor: Color,
    trackColor: Color,
    strokeWidth: Dp,
    modifier: Modifier = Modifier,
) {
    val fullPath = remember { Path() }
    val segmentPath = remember { Path() }
    val pathMeasure = remember { PathMeasure() }
    Canvas(modifier = modifier) {
        val strokePx = strokeWidth.toPx()
        val inset = strokePx / 2f
        val left = inset
        val top = inset
        val right = (size.width - inset).coerceAtLeast(left + 1f)
        val bottom = (size.height - inset).coerceAtLeast(top + 1f)
        val h = bottom - top
        val w = right - left
        val r = (h / 2f).coerceAtMost(w / 2f)
        val midX = (left + right) / 2f

        fullPath.reset()
        fullPath.moveTo(midX, top)
        if (right - r > midX) {
            fullPath.lineTo(right - r, top)
        }
        fullPath.arcTo(
            rect = Rect(right - 2f * r, top, right, bottom),
            startAngleDegrees = -90f,
            sweepAngleDegrees = 180f,
            forceMoveTo = false,
        )
        if (right - r > left + r) {
            fullPath.lineTo(left + r, bottom)
        }
        fullPath.arcTo(
            rect = Rect(left, top, left + 2f * r, bottom),
            startAngleDegrees = 90f,
            sweepAngleDegrees = 180f,
            forceMoveTo = false,
        )
        if (midX > left + r) {
            fullPath.lineTo(midX, top)
        }
        fullPath.close()

        drawPath(
            path = fullPath,
            color = trackColor,
            style = Stroke(width = strokePx),
        )

        val clamped = progress?.coerceIn(0f, 1f) ?: 0f
        if (clamped > 0.001f) {
            if (clamped >= 0.999f) {
                drawPath(
                    path = fullPath,
                    color = ringColor,
                    style = Stroke(width = strokePx),
                )
            } else {
                pathMeasure.setPath(fullPath, false)
                segmentPath.reset()
                pathMeasure.getSegment(
                    startDistance = 0f,
                    stopDistance = pathMeasure.length * clamped,
                    destination = segmentPath,
                    startWithMoveTo = true,
                )
                drawPath(
                    path = segmentPath,
                    color = ringColor,
                    style = Stroke(width = strokePx, cap = StrokeCap.Round),
                )
            }
        }
    }
}
