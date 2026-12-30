package com.remodex.mobile.ui.turn

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composables.icons.lucide.R as LucideR
import com.remodex.mobile.R
import com.remodex.mobile.core.model.AntigravityQuotaBucket
import com.remodex.mobile.core.model.AntigravityQuotaGroup
import com.remodex.mobile.core.model.CodexRateLimitWindow
import com.remodex.mobile.core.transport.ConnectionState
import com.remodex.mobile.ui.LocalCodexRepository
import com.remodex.mobile.ui.shared.RemainingQuotaBar

@Composable
internal fun SessionInfoOverview(
    quota: CodexRateLimitWindow?,
    running: Boolean,
    onUsage: () -> Unit,
    onSettings: (() -> Unit)?,
    codexFiveHour: CodexRateLimitWindow? = null,
    agyGroup: AntigravityQuotaGroup? = null,
    agyAllGroups: List<AntigravityQuotaGroup> = emptyList(),
    agyWeekly: AntigravityQuotaBucket? = null,
    agyFiveHour: AntigravityQuotaBucket? = null,
    isAntigravity: Boolean = false,
) {
    val repository = LocalCodexRepository.current
    val thread by repository.activeThreadId.collectAsStateWithLifecycle()
    val snapshots by repository.contextWindowUsageByThread.collectAsStateWithLifecycle()
    val connection by repository.connectionState.collectAsStateWithLifecycle()
    val approval by repository.pendingApprovalRequest.collectAsStateWithLifecycle()
    val snapshot = snapshots[thread]
    val usage = snapshot?.takeIf { it.tokenLimit > 0 }
    val state = when {
        connection is ConnectionState.Offline || connection is ConnectionState.Error -> R.string.turn_usage_runtime_disconnected
        connection is ConnectionState.Connecting -> R.string.session_info_connecting
        thread != null && approval?.threadId == thread -> R.string.session_info_approval
        running -> R.string.turn_usage_runtime_running
        else -> null
    }
    val providerLabel = if (isAntigravity) "Antigravity" else "Codex"
    val headerLine = if (state != null) "$providerLabel · ${stringResource(state)}" else providerLabel
    val colors = MaterialTheme.colorScheme

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 4.dp, top = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            headerLine,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.labelMedium,
            color = colors.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (onSettings != null) {
            IconButton(onClick = onSettings, modifier = Modifier.size(36.dp)) {
                Icon(
                    painterResource(LucideR.drawable.lucide_ic_settings),
                    stringResource(R.string.nav_settings),
                    Modifier.size(17.dp),
                )
            }
        }
    }

    if (isAntigravity) {
        val orderedGroups = if (agyAllGroups.isNotEmpty()) {
            val active = agyAllGroups.filter { it.name == agyGroup?.name }
            val others = agyAllGroups.filterNot { it.name == agyGroup?.name }
            active + others
        } else {
            listOfNotNull(agyGroup)
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClick = onUsage)
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (orderedGroups.isEmpty()) {
                Text(
                    text = stringResource(R.string.agy_quota_unknown),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            } else {
                orderedGroups.forEach { group ->
                    val isCurrent = group.name == agyGroup?.name
                    val brand = resolveBrandForAgyGroup(group, modelId = null)
                    val barPercent = group.bindingBucket?.remainingPercent
                    val resetAt = group.bindingBucket?.resetAt ?: group.weeklyBucket?.resetAt
                    val fiveHourDisabled = group.fiveHourBucket?.disabled == true
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            SessionQuotaBrandIcon(brand = brand)
                            Text(
                                text = group.shortLabel,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (isCurrent) colors.onSurface else colors.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = agyGroupCompactWindows(group),
                                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                color = if (group.isExhausted) colors.error else colors.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        RemainingQuotaBar(barPercent, Modifier.fillMaxWidth())
                        val detail = buildList {
                            resetAt?.let { add(weeklyQuotaCountdown(it, compact = true)) }
                            if (fiveHourDisabled) {
                                add("${stringResource(R.string.quota_window_5h_short)} ${stringResource(R.string.quota_not_applicable)}")
                            }
                        }.joinToString(" · ")
                        if (detail.isNotBlank()) {
                            Text(
                                text = detail,
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            snapshot?.sessionTokens?.let { total ->
                Text(
                    text = stringResource(R.string.session_info_total_tokens, total),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }
    } else {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClick = onUsage)
                .padding(horizontal = 16.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            CompactQuotaBarRow(
                label = stringResource(R.string.session_info_quota),
                percent = quota?.remainingPercent,
                detail = quota?.resetsAt?.let { weeklyQuotaCountdown(it, compact = true) },
            )
            if (codexFiveHour != null) {
                CompactQuotaBarRow(
                    label = stringResource(R.string.session_info_5h_left),
                    percent = codexFiveHour.remainingPercent,
                    detail = codexFiveHour.resetsAt?.let { weeklyQuotaCountdown(it, compact = true) },
                )
            }
            if (usage != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.session_info_context),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "${usage.percentUsed}% · ${stringResource(R.string.session_info_token_counts, usage.tokensUsedFormatted, usage.tokenLimitFormatted)}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            snapshot?.sessionTokens?.let { total ->
                Text(
                    text = stringResource(R.string.session_info_total_tokens, total),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }
    }
    HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp), color = colors.outlineVariant)
}

@Composable
private fun CompactQuotaBarRow(
    label: String,
    percent: Int?,
    detail: String?,
) {
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = colors.onSurface,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = percent?.let { "$it%" } ?: "—",
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontFeatureSettings = "tnum",
                ),
                color = if (percent != null && percent <= 0) colors.error else colors.onSurface,
            )
        }
        RemainingQuotaBar(percent, Modifier.fillMaxWidth())
        if (!detail.isNullOrBlank()) {
            Text(
                text = detail,
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SessionQuotaBrandIcon(brand: ModelBrand) {
    val colors = MaterialTheme.colorScheme
    when (brand) {
        ModelBrand.Gemini -> Icon(
            painter = painterResource(R.drawable.ic_model_gemini),
            contentDescription = null,
            tint = Color.Unspecified,
            modifier = Modifier.size(13.dp),
        )
        ModelBrand.Claude -> Icon(
            painter = painterResource(R.drawable.ic_model_claude),
            contentDescription = null,
            tint = Color.Unspecified,
            modifier = Modifier.size(13.dp),
        )
        ModelBrand.OpenAi -> Icon(
            painter = painterResource(R.drawable.ic_model_openai),
            contentDescription = null,
            tint = colors.onSurface.copy(alpha = 0.85f),
            modifier = Modifier.size(12.dp),
        )
    }
}
