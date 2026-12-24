package com.remodex.mobile.ui.turn

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.remodex.mobile.R
import com.remodex.mobile.core.model.AntigravityQuotaBucket
import com.remodex.mobile.core.model.AntigravityQuotaGroup
import com.remodex.mobile.core.model.CodexRateLimitDisplayRow

/**
 * Unified localized labels for Codex and Antigravity quota displays so users can always tell
 * which provider, model pool, and window a percentage belongs to.
 */
@Composable
internal fun codexQuotaRowTitle(row: CodexRateLimitDisplayRow): String {
    val windowLabel = when {
        row.label == "Weekly" || row.window.windowDurationMins == 7 * 24 * 60 ->
            stringResource(R.string.usage_quota_weekly)
        row.window.windowDurationMins == 5 * 60 ->
            stringResource(R.string.usage_quota_short_window)
        else -> row.label
    }
    val scope = row.bucketName?.takeIf { !row.isAccountPool && it.isNotBlank() }
    return if (scope != null) "$scope · $windowLabel" else windowLabel
}

@Composable
internal fun codexQuotaRowShortWindow(row: CodexRateLimitDisplayRow): String {
    val windowLabel = when {
        row.label == "Weekly" || row.window.windowDurationMins == 7 * 24 * 60 ->
            stringResource(R.string.quota_window_weekly_short)
        row.window.windowDurationMins == 5 * 60 ->
            stringResource(R.string.quota_window_5h_short)
        else -> row.label
    }
    val scope = row.bucketName?.takeIf { !row.isAccountPool && it.isNotBlank() }
    return if (scope != null) "$scope $windowLabel" else windowLabel
}

@Composable
internal fun codexQuotaRowCompactText(row: CodexRateLimitDisplayRow): String =
    stringResource(R.string.quota_window_value, codexQuotaRowShortWindow(row), row.window.remainingPercent)

@Composable
internal fun agyBucketShortWindow(bucket: AntigravityQuotaBucket): String = when {
    bucket.isWeekly -> stringResource(R.string.quota_window_weekly_short)
    bucket.isFiveHour -> stringResource(R.string.quota_window_5h_short)
    else -> bucket.name
}

/**
 * Formats one Antigravity quota pool's active windows into a concise, unambiguous line, e.g.:
 * - "每周 74% · 5小时 93%"
 * - "每周 0% · 已用尽" (when 5h bucket is disabled because weekly quota is exhausted)
 */
@Composable
internal fun agyGroupCompactWindows(group: AntigravityQuotaGroup): String {
    val weekly = group.weeklyBucket
    val fiveHour = group.fiveHourBucket?.takeUnless { it.disabled }
    val weeklyLabel = stringResource(R.string.quota_window_weekly_short)
    val fiveHourLabel = stringResource(R.string.quota_window_5h_short)
    val exhaustedLabel = stringResource(R.string.quota_pool_exhausted)

    val parts = buildList {
        if (weekly != null) {
            if (weekly.remaining <= 0.0001) {
                add("$weeklyLabel 0% · $exhaustedLabel")
            } else {
                add(stringResource(R.string.quota_window_value, weeklyLabel, weekly.remainingPercent))
            }
        }
        if (fiveHour != null) {
            add(stringResource(R.string.quota_window_value, fiveHourLabel, fiveHour.remainingPercent))
        }
        if (isEmpty()) {
            group.activeBuckets.take(2).forEach { bucket ->
                add(stringResource(R.string.quota_window_value, agyBucketShortWindow(bucket), bucket.remainingPercent))
            }
        }
    }
    return parts.joinToString(" · ")
}
