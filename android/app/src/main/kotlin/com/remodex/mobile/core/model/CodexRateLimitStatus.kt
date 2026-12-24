package com.remodex.mobile.core.model

import java.time.Instant
import kotlin.math.max
import kotlin.math.min

data class CodexRateLimitWindow(
    val usedPercent: Int,
    val windowDurationMins: Int? = null,
    val resetsAt: Instant? = null,
) {
    val clampedUsedPercent: Int get() = min(100, max(0, usedPercent))

    val remainingPercent: Int get() = max(0, 100 - clampedUsedPercent)
}

data class CodexRateLimitDisplayRow(
    val id: String,
    val label: String,
    val window: CodexRateLimitWindow,
    val limitId: String = "",
    val bucketName: String? = null,
    val isAccountPool: Boolean = true,
)

data class CodexRateLimitBucket(
    val limitId: String,
    val limitName: String? = null,
    val primary: CodexRateLimitWindow? = null,
    val secondary: CodexRateLimitWindow? = null,
) {
    val id: String get() = limitId

    val primaryOrSecondary: CodexRateLimitWindow? get() = primary ?: secondary

    val cleanedBucketName: String?
        get() = limitName?.trim()?.takeIf { it.isNotEmpty() && !it.equals("codex", ignoreCase = true) }
            ?: limitId.trim().takeIf {
                it.isNotEmpty() &&
                    !it.equals("codex", ignoreCase = true) &&
                    it !in setOf("primary", "secondary", "codex_weekly", "codex_week", "codex_5h") &&
                    !it.startsWith("unnamed-")
            }

    fun buildDisplayRows(isAccountPool: Boolean): List<CodexRateLimitDisplayRow> {
        val rows = mutableListOf<CodexRateLimitDisplayRow>()
        val scopeName = if (isAccountPool) null else cleanedBucketName
        primary?.let {
            rows.add(
                CodexRateLimitDisplayRow(
                    id = "$limitId-primary",
                    label = labelForWindow(it, limitName ?: limitId),
                    window = it,
                    limitId = limitId,
                    bucketName = scopeName,
                    isAccountPool = isAccountPool,
                ),
            )
        }
        secondary?.let {
            rows.add(
                CodexRateLimitDisplayRow(
                    id = "$limitId-secondary",
                    label = labelForWindow(it, limitName ?: limitId),
                    window = it,
                    limitId = limitId,
                    bucketName = scopeName,
                    isAccountPool = isAccountPool,
                ),
            )
        }
        return rows
    }

    val displayRows: List<CodexRateLimitDisplayRow>
        get() = buildDisplayRows(isAccountPool = true)

    val sortDurationMins: Int get() = primaryOrSecondary?.windowDurationMins ?: Int.MAX_VALUE

    val displayLabel: String
        get() {
            durationLabel(primaryOrSecondary?.windowDurationMins)?.let { return it }
            val trimmedName = limitName?.trim()
            if (!trimmedName.isNullOrEmpty()) return trimmedName
            return limitId
        }

    companion object {
        private val genericAccountLimitIds = setOf("primary", "secondary", "codex_weekly", "codex_week", "codex_5h")

        fun isAccountPoolBucket(
            buckets: List<CodexRateLimitBucket>,
            bucket: CodexRateLimitBucket,
        ): Boolean {
            val hasExplicitCodex = buckets.any { it.limitId.equals("codex", ignoreCase = true) }
            if (hasExplicitCodex) return bucket.limitId.equals("codex", ignoreCase = true)
            if (bucket.limitId in genericAccountLimitIds || bucket.limitId.startsWith("unnamed-")) return true
            return buckets.size == 1
        }

        fun visibleDisplayRows(buckets: List<CodexRateLimitBucket>): List<CodexRateLimitDisplayRow> {
            val accountWeek = accountWeeklyQuota(buckets)
            val rows = buckets.flatMap { bucket ->
                val isPool = isAccountPoolBucket(buckets, bucket)
                bucket.buildDisplayRows(isAccountPool = isPool)
            }.filter { row ->
                // Preserve account weekly pool; keep non-account model-specific windows tagged by bucketName.
                accountWeek == null ||
                    !row.isAccountPool ||
                    row.window.windowDurationMins != 10080 ||
                    row.window == accountWeek
            }
            val deduped = LinkedHashMap<String, CodexRateLimitDisplayRow>()
            for (row in rows) {
                val key = if (row.isAccountPool) {
                    "account:${row.label}"
                } else {
                    "bucket:${row.limitId}:${row.label}"
                }
                val existing = deduped[key]
                deduped[key] =
                    if (existing == null) {
                        row
                    } else {
                        preferredDisplayRow(existing, row)
                    }
            }
            return deduped.values.sortedWith { lhs, rhs ->
                if (lhs.isAccountPool != rhs.isAccountPool) {
                    return@sortedWith if (lhs.isAccountPool) -1 else 1
                }
                val nameCmp = (lhs.bucketName ?: "").compareTo(rhs.bucketName ?: "", ignoreCase = true)
                if (nameCmp != 0) return@sortedWith nameCmp
                val ld = lhs.window.windowDurationMins ?: Int.MAX_VALUE
                val rd = rhs.window.windowDurationMins ?: Int.MAX_VALUE
                if (ld != rd) {
                    ld.compareTo(rd)
                } else {
                    lhs.label.compareTo(rhs.label, ignoreCase = true)
                }
            }
        }

        private fun labelForWindow(
            window: CodexRateLimitWindow,
            fallback: String,
        ): String = durationLabel(window.windowDurationMins) ?: fallback

        private fun preferredDisplayRow(
            current: CodexRateLimitDisplayRow,
            candidate: CodexRateLimitDisplayRow,
        ): CodexRateLimitDisplayRow {
            if (candidate.window.clampedUsedPercent != current.window.clampedUsedPercent) {
                return if (candidate.window.clampedUsedPercent > current.window.clampedUsedPercent) {
                    candidate
                } else {
                    current
                }
            }
            return when {
                current.window.resetsAt == null && candidate.window.resetsAt != null -> candidate
                current.window.resetsAt != null && candidate.window.resetsAt == null -> current
                current.window.resetsAt != null && candidate.window.resetsAt != null ->
                    if (candidate.window.resetsAt!!.isBefore(current.window.resetsAt)) candidate else current
                else -> current
            }
        }

        private fun durationLabel(minutes: Int?): String? {
            if (minutes == null || minutes <= 0) return null
            val weekMinutes = 7 * 24 * 60
            val dayMinutes = 24 * 60
            return when {
                minutes % weekMinutes == 0 -> if (minutes == weekMinutes) "Weekly" else "${minutes / weekMinutes}w"
                minutes % dayMinutes == 0 -> "${minutes / dayMinutes}d"
                minutes % 60 == 0 -> "${minutes / 60}h"
                else -> "${minutes}m"
            }
        }
    }
}

/** Prefer the account pool. A model-specific weekly allowance is a separate quota. */
internal fun accountWeeklyQuota(buckets: List<CodexRateLimitBucket>): CodexRateLimitWindow? {
    val account = buckets.firstOrNull { it.limitId.equals("codex", ignoreCase = true) }
    val candidates = if (account != null) listOf(account) else buckets.filter {
        it.limitId in setOf("primary", "secondary", "codex_weekly", "codex_week") || it.limitId.startsWith("unnamed-")
    }
    return candidates.flatMap { listOfNotNull(it.primary, it.secondary) }
        .firstOrNull { it.windowDurationMins == 7 * 24 * 60 }
}

/** Account-pool 5-hour quota window (never overridden by a model-specific bucket). */
internal fun accountFiveHourQuota(buckets: List<CodexRateLimitBucket>): CodexRateLimitWindow? {
    val account = buckets.firstOrNull { it.limitId.equals("codex", ignoreCase = true) }
    val candidates = if (account != null) listOf(account) else buckets.filter {
        it.limitId in setOf("primary", "secondary", "codex_5h") || it.limitId.startsWith("unnamed-")
    }
    return candidates.flatMap { listOfNotNull(it.primary, it.secondary) }
        .firstOrNull { it.windowDurationMins == 5 * 60 }
}
