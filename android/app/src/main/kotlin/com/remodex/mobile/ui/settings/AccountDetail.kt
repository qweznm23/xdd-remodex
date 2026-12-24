package com.remodex.mobile.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.composables.icons.lucide.R as LucideR
import com.remodex.mobile.R
import com.remodex.mobile.core.model.AccountUsageDetails
import com.remodex.mobile.core.model.CodexRateLimitBucket
import com.remodex.mobile.core.model.CodexRateLimitDisplayRow
import com.remodex.mobile.core.model.CodexRateLimitWindow
import com.remodex.mobile.core.model.accountWeeklyQuota
import com.remodex.mobile.data.CodexRepository
import com.remodex.mobile.services.ResetCardReply
import com.remodex.mobile.services.resetCard
import com.remodex.mobile.ui.shared.RemainingQuotaBar
import com.remodex.mobile.ui.theme.RemodexModalBottomSheet
import com.remodex.mobile.ui.theme.RemodexSheetDetent
import com.remodex.mobile.ui.turn.AccountUsageDetailsContent
import com.remodex.mobile.ui.turn.formatUsageCalendarTime
import com.remodex.mobile.ui.turn.weeklyQuotaCountdown
import com.remodex.mobile.ui.turn.weeklyQuotaLabel
import java.time.Instant
import kotlinx.coroutines.launch

@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun AccountDetailSheet(dismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    RemodexModalBottomSheet(
        onDismissRequest = dismiss,
        detent = RemodexSheetDetent.Expandable,
        sheetGesturesEnabled = true,
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(start = 22.dp, end = 22.dp, bottom = 22.dp), content = content)
    }
}

@Composable
internal fun AccountDetailHeader(title: String, identity: String?, plan: String?,
    status: String? = null, menu: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(bottom = 18.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
                if (!plan.isNullOrBlank()) Surface(Modifier.align(Alignment.CenterVertically),
                    shape = MaterialTheme.shapes.small, color = colors.surfaceContainer, contentColor = colors.onSurfaceVariant) {
                    Text(plan.replaceFirstChar { it.titlecase() }, Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelMedium)
                }
            }
            val subtitle = listOfNotNull(status, accountSubtitle(title, identity)).joinToString(" · ")
            if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        }
        menu()
    }
}

internal fun otherQuotaRows(rows: List<CodexRateLimitDisplayRow>, weekly: CodexRateLimitWindow?, now: Instant) =
    rows.filter { it.window != weekly && it.window.resetsAt?.isAfter(now) != false }

@Composable
internal fun CurrentAccountQuota(repository: CodexRepository, enabled: Boolean, now: Instant) {
    val buckets by repository.rateLimitBuckets.collectAsStateWithLifecycle()
    val details by repository.accountUsageDetails.collectAsStateWithLifecycle()
    val loading by repository.isLoadingRateLimits.collectAsStateWithLifecycle()
    val error by repository.rateLimitsErrorMessage.collectAsStateWithLifecycle()
    AccountDetailQuota(accountWeeklyQuota(buckets), CodexRateLimitBucket.visibleDisplayRows(buckets),
        details, now, enabled, loading, query = { repository.refreshRateLimits() },
        reset = { id, ticket -> repository.resetCard("current", null, id, ticket) })
    error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
}

@Composable
internal fun AccountDetailQuota(
    weekly: CodexRateLimitWindow?, rows: List<CodexRateLimitDisplayRow>, details: AccountUsageDetails?,
    now: Instant, enabled: Boolean, loading: Boolean, query: suspend () -> Unit,
    reset: suspend (String, String?) -> ResetCardReply,
    queryScope: kotlinx.coroutines.CoroutineScope = rememberCoroutineScope(),
) {
    val colors = MaterialTheme.colorScheme
    val locale = LocalConfiguration.current.locales[0]
    val validWeek = weekly?.takeIf { it.resetsAt?.isAfter(now) != false }
    val checked = details?.lastSuccessfulReadAt
    var expanded by rememberSaveable { mutableStateOf(false) }
    val others = otherQuotaRows(rows, weekly, now)
    val short = others.firstOrNull { it.isAccountPool && it.window.windowDurationMins == 300 }
        ?: others.firstOrNull { it.window.windowDurationMins == 300 }
    if (validWeek != null || others.isNotEmpty()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(22.dp)) {
            if (validWeek != null) {
                QuotaMetric(stringResource(R.string.account_week_left), validWeek, Modifier.weight(1f))
            }
            if (short != null) QuotaMetric(stringResource(R.string.account_short_left), short.window, Modifier.weight(1f))
        }
        others.filterNot { it == short }.forEach { row ->
            QuotaMetric(
                com.remodex.mobile.ui.turn.codexQuotaRowTitle(row),
                row.window,
                Modifier.fillMaxWidth().padding(top = 8.dp),
            )
        }
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            if (validWeek == null) Text(if (checked == null) stringResource(R.string.account_quota_not_read)
                else weeklyQuotaLabel(null), style = MaterialTheme.typography.bodyMedium)
            if (checked != null) Text(stringResource(R.string.account_last_query,
                formatUsageCalendarTime(checked, now, locale = locale)),
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        TextButton(enabled = enabled && !loading, onClick = { queryScope.launch { query() } },
            contentPadding = PaddingValues(horizontal = 4.dp)) {
            Icon(painterResource(LucideR.drawable.lucide_ic_refresh_cw), null, Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(when {
                loading -> R.string.auth_profiles_querying
                checked == null && validWeek == null -> R.string.account_check_quota
                else -> R.string.account_update_quota
            }))
        }
    }
    if (details != null && (checked != null || details.resetCredits != null || details.balances.isNotEmpty())) {
        AccountDetailSection(stringResource(R.string.usage_balance_cards), expanded, { expanded = !expanded },
            icon = LucideR.drawable.lucide_ic_credit_card,
            value = details.resetCredits?.availableCount?.let { stringResource(R.string.account_cards_left, it) }) {
            AccountUsageDetailsContent(details, enabled && !loading, request = reset, refresh = query)
        }
    }
}

@Composable
private fun QuotaMetric(title: String, window: CodexRateLimitWindow, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    Column(modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(title, style = type.bodyMedium, color = colors.onSurfaceVariant)
        Text(buildAnnotatedString {
            append(window.remainingPercent.toString())
            withStyle(SpanStyle(fontSize = type.titleLarge.fontSize)) { append("%") }
        }, style = type.headlineLarge, fontWeight = FontWeight.Medium)
        RemainingQuotaBar(window.remainingPercent)
        window.resetsAt?.let {
            Text(weeklyQuotaCountdown(it, compact = true), style = type.bodySmall, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
internal fun AccountDetailSection(title: String, expanded: Boolean, toggle: () -> Unit,
    icon: Int = LucideR.drawable.lucide_ic_user_round, value: String? = null,
    content: @Composable ColumnScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    val state = stringResource(if (expanded) R.string.account_section_expanded else R.string.account_section_collapsed)
    val angle by animateFloatAsState(if (expanded) 90f else 0f, label = "Account disclosure")
    HorizontalDivider(color = colors.outlineVariant.copy(alpha = .6f))
    Surface(onClick = toggle, modifier = Modifier.fillMaxWidth().semantics { stateDescription = state },
        color = androidx.compose.ui.graphics.Color.Transparent, contentColor = colors.onSurface) {
        Row(Modifier.heightIn(min = 52.dp).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            Icon(painterResource(icon), null, Modifier.size(19.dp))
            val stacked = LocalDensity.current.fontScale > 1.25f
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                if (stacked && value != null) Text(value, style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant)
            }
            if (!stacked && value != null) Text(value, Modifier.widthIn(max = 144.dp), style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant)
            Icon(painterResource(LucideR.drawable.lucide_ic_chevron_right), null, Modifier.size(16.dp).rotate(angle),
                tint = colors.onSurfaceVariant)
        }
    }
    AnimatedVisibility(expanded) {
        Column(Modifier.padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}
