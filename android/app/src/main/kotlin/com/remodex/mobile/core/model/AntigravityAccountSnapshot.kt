package com.remodex.mobile.core.model

import com.remodex.mobile.core.error.CodexServiceError
import java.time.Instant
import kotlin.math.roundToInt

data class AntigravityQuotaBucket(
    val name: String,
    val remaining: Double,
    val resetAt: Instant?,
    val id: String? = null,
    val window: String? = null,
    val disabled: Boolean = false,
    val description: String = "",
) {
    val remainingPercent: Int
        get() = (remaining * 100.0).roundToInt().coerceIn(0, 100)

    val isWeekly: Boolean
        get() = window.equals("weekly", ignoreCase = true) ||
            id?.contains("weekly", ignoreCase = true) == true ||
            name.contains("week", ignoreCase = true)

    val isFiveHour: Boolean
        get() = window.equals("5h", ignoreCase = true) ||
            id?.contains("5h", ignoreCase = true) == true ||
            name.contains("five hour", ignoreCase = true) ||
            name.contains("5h", ignoreCase = true)
}

data class AntigravityQuotaGroup(
    val name: String,
    val buckets: List<AntigravityQuotaBucket>,
    val description: String = "",
) {
    val shortLabel: String
        get() {
            val trimmed = name.trim()
            val lower = trimmed.lowercase()
            return when {
                lower == "gemini models" || lower == "gemini" -> "Gemini"
                (lower.contains("claude") && lower.contains("gpt")) || lower.contains("3p") -> "Claude / GPT"
                else -> trimmed
                    .replace(Regex("""\s+models$""", RegexOption.IGNORE_CASE), "")
                    .replace(Regex("""\s+and\s+""", RegexOption.IGNORE_CASE), " / ")
                    .replace(Regex("""\s*&\s*"""), " / ")
                    .trim()
                    .ifBlank { trimmed }
            }
        }

    val badgeCode: String
        get() {
            val lower = name.lowercase()
            return when {
                lower.contains("gemini") -> "Gem"
                lower.contains("claude") || lower.contains("gpt") || lower.contains("3p") -> "Cla"
                else -> shortLabel.filter { it.isLetterOrDigit() }.take(3).ifBlank { "AGY" }
            }
        }

    val weeklyBucket: AntigravityQuotaBucket?
        get() = buckets.firstOrNull { it.isWeekly }

    val fiveHourBucket: AntigravityQuotaBucket?
        get() = buckets.firstOrNull { it.isFiveHour }

    val activeBuckets: List<AntigravityQuotaBucket>
        get() = buckets.filterNot { it.disabled }

    val bindingBucket: AntigravityQuotaBucket?
        get() = activeBuckets.minByOrNull { it.remaining } ?: buckets.minByOrNull { it.remaining }

    val isExhausted: Boolean
        get() = (bindingBucket?.remaining ?: 1.0) <= 0.0001
}

data class AntigravityAccountSnapshot(
    val enabled: Boolean,
    val groups: List<AntigravityQuotaGroup> = emptyList(),
    val observedAt: Instant? = null,
    val accountName: String? = null,
    val accountEmail: String? = null,
    val tierName: String? = null,
    val planName: String? = null,
) {
    val subscriptionLabel: String?
        get() = tierName?.takeIf { it.isNotBlank() } ?: planName?.takeIf { it.isNotBlank() }

    val identityLabel: String?
        get() = accountEmail?.takeIf { it.isNotBlank() } ?: accountName?.takeIf { it.isNotBlank() }

    fun groupForModelExact(modelId: String?): AntigravityQuotaGroup? {
        if (groups.isEmpty() || modelId.isNullOrBlank()) return null
        val normalized = modelId.lowercase()
        val isThirdParty = normalized.contains("claude") || normalized.contains("gpt") ||
            normalized.contains("sonnet") || normalized.contains("opus")
        if (isThirdParty) {
            groups.firstOrNull { g ->
                val n = g.name.lowercase()
                n.contains("claude") || n.contains("gpt") || n.contains("3p")
            }?.let { return it }
        }
        if (normalized.contains("gemini") || normalized.contains("neon") ||
            normalized.contains("carbon") || normalized.contains("helium") ||
            normalized.contains("hydrogen") || normalized.contains("argon") ||
            normalized.contains("orchestrator")) {
            groups.firstOrNull { g -> g.name.lowercase().contains("gemini") }?.let { return it }
        }
        val slugTokens = normalized
            .removePrefix("antigravity/")
            .split(Regex("""[^a-z0-9]+"""))
            .filter { it.length >= 3 && it !in setOf("low", "medium", "high", "xhigh", "minimal", "max", "pro") }
        if (slugTokens.isNotEmpty()) {
            groups.firstOrNull { g ->
                val haystack = "${g.name} ${g.description}".lowercase()
                slugTokens.any { token -> haystack.contains(token) }
            }?.let { return it }
        }
        return null
    }

    fun groupForModel(modelId: String?): AntigravityQuotaGroup? {
        if (groups.isEmpty()) return null
        groupForModelExact(modelId)?.let { return it }
        return groups.minByOrNull { g ->
            g.weeklyBucket?.remaining ?: g.bindingBucket?.remaining ?: 1.0
        }
    }

    fun weeklyBucketForModel(modelId: String?): AntigravityQuotaBucket? {
        val group = groupForModel(modelId)
        return group?.weeklyBucket
            ?: group?.activeBuckets?.firstOrNull()
            ?: group?.buckets?.firstOrNull()
            ?: groups.mapNotNull { it.weeklyBucket }.minByOrNull { it.remaining }
            ?: groups.flatMap { it.activeBuckets }.minByOrNull { it.remaining }
            ?: groups.flatMap { it.buckets }.minByOrNull { it.remaining }
    }

    fun fiveHourBucketForModel(modelId: String?): AntigravityQuotaBucket? {
        val group = groupForModel(modelId)
        return group?.fiveHourBucket
            ?: groups.mapNotNull { it.fiveHourBucket }.firstOrNull { !it.disabled }
            ?: groups.mapNotNull { it.fiveHourBucket }.minByOrNull { it.remaining }
    }
}

internal fun decodeAntigravityQuotaGroups(result: Map<String, JSONValue>): List<AntigravityQuotaGroup> {
    fun invalid(): Nothing = throw CodexServiceError.InvalidResponse("Invalid Antigravity quota response")
    return (result["groups"]?.arrayValue ?: invalid()).map { group ->
        val row = group.objectValue ?: invalid()
        AntigravityQuotaGroup(
            name = row["name"]?.stringValue ?: invalid(),
            description = row["description"]?.stringValue.orEmpty(),
            buckets = (row["buckets"]?.arrayValue ?: invalid()).map { entry ->
                val bucket = entry.objectValue ?: invalid()
                val fraction = bucket["remainingFraction"]?.doubleValue ?: invalid()
                if (!fraction.isFinite() || fraction !in 0.0..1.0) invalid()
                val reset = bucket["resetAt"]?.stringValue?.let { value ->
                    try { Instant.parse(value) }
                    catch (cause: Exception) {
                        throw CodexServiceError.InvalidResponse("Invalid Antigravity reset time").also { it.initCause(cause) }
                    }
                }
                AntigravityQuotaBucket(
                    name = bucket["name"]?.stringValue ?: invalid(),
                    remaining = fraction,
                    resetAt = reset,
                    id = bucket["id"]?.stringValue,
                    window = bucket["window"]?.stringValue,
                    disabled = bucket["disabled"]?.boolValue == true,
                    description = bucket["description"]?.stringValue.orEmpty(),
                )
            },
        )
    }
}

internal fun decodeAntigravityAccountSnapshot(result: Map<String, JSONValue>): AntigravityAccountSnapshot {
    val enabled = result["enabled"]?.boolValue
        ?: throw CodexServiceError.InvalidResponse("Antigravity account response missing enabled")
    val observedAt = result["observedAt"]?.stringValue?.let { value ->
        runCatching { Instant.parse(value) }.getOrNull()
    }
    val accountName = result["accountName"]?.stringValue?.takeIf { it.isNotBlank() }
    val accountEmail = result["accountEmail"]?.stringValue?.takeIf { it.isNotBlank() }
    val tierName = result["tierName"]?.stringValue?.takeIf { it.isNotBlank() }
    val planName = result["planName"]?.stringValue?.takeIf { it.isNotBlank() }
    return if (enabled) {
        AntigravityAccountSnapshot(
            enabled = true,
            groups = decodeAntigravityQuotaGroups(result),
            observedAt = observedAt ?: Instant.now(),
            accountName = accountName,
            accountEmail = accountEmail,
            tierName = tierName,
            planName = planName,
        )
    } else {
        AntigravityAccountSnapshot(enabled = false, groups = emptyList(), observedAt = observedAt)
    }
}
