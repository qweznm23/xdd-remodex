package com.remodex.mobile.ui.turn

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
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
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.delay

internal data class QuotaBadgeDisplay(
    val percent: Int?,
    val brand: ModelBrand,
    val isExhausted: Boolean,
    val isLow: Boolean,
)

internal fun resolveBrandForAgyGroup(group: AntigravityQuotaGroup?, modelId: String?): ModelBrand {
    if (!modelId.isNullOrBlank()) return resolveModelBrand(modelId, modelId)
    val name = group?.name?.lowercase().orEmpty()
    return when {
        name.contains("claude") || name.contains("3p") -> ModelBrand.Claude
        else -> ModelBrand.Gemini
    }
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
        val bucket = group?.bindingBucket
        val pct = bucket?.remainingPercent
        val brand = resolveBrandForAgyGroup(group, activeAgyModelId)
        return QuotaBadgeDisplay(
            percent = pct,
            brand = brand,
            isExhausted = pct != null && pct <= 0,
            isLow = pct != null && pct in 1..15,
        )
    }
    val candidates = listOfNotNull(codexWeekly?.remainingPercent, codexFiveHour?.remainingPercent)
    val pct = candidates.minOrNull()
    return QuotaBadgeDisplay(
        percent = pct,
        brand = ModelBrand.OpenAi,
        isExhausted = pct != null && pct <= 0,
        isLow = pct != null && pct in 1..15,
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
    val ringColor = when {
        badgeDisplay.isExhausted -> colors.error
        badgeDisplay.isLow -> colors.error.copy(alpha = 0.85f)
        else -> colors.primary
    }
    val numberColor = when {
        badgeDisplay.isExhausted -> colors.error
        badgeDisplay.isLow -> colors.error
        else -> colors.onSurface
    }
    val track = colors.outlineVariant
    val cutoutBg = colors.conversationColors().reading
    var usageSheetProvider by remember { mutableStateOf<UsageQuotaProvider?>(null) }
    var infoDeviceId by remember { mutableStateOf<String?>(null) }
    var artifactsThreadId by remember { mutableStateOf<String?>(null) }
    var localhostPreviewOpen by remember { mutableStateOf(false) }
    val fontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceAtLeast(1f)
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
            Box(Modifier.size(40.dp).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
                Box(Modifier.size(34.dp), contentAlignment = Alignment.Center) {
                    if (pct == null) {
                        Box(Modifier.size(34.dp).border(BorderStroke(2.dp, track), CircleShape))
                    } else {
                        CircularProgressIndicator(
                            progress = { pct / 100f },
                            modifier = Modifier.size(34.dp),
                            color = ringColor,
                            trackColor = track,
                            strokeWidth = 2.2.dp,
                            gapSize = 0.dp,
                        )
                    }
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
                // Corner brand micro-badge with a background-colored halo cutout over the ring.
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .offset(x = 1.dp, y = 1.dp)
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
    val atSource = transition == null || (!expanded && !transition.currentState && !transition.isRunning)
    Box {
        RemodexCircleIconButton(
            onClick = { setExpanded(true) },
            contentDescription = if (sessionPanel) "$description · $badgeAccessibilityLabel" else description,
            size = if (sessionPanel) 48.dp else 40.dp,
            icon = { if (atSource) badge() },
        )
        val width = if (sessionPanel) {
            val available = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp.dp - 24.dp
            val preferred = 296.dp * androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceIn(1f, 1.3f)
            available.coerceIn(48.dp, preferred)
        } else null
        if (transition != null) RemodexAnchoredMenu(transition, onDismiss = { setExpanded(false) }, panelWidth = width, badge = badge) {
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
