package com.remodex.mobile.core.model

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class TurnTokenUsage(val tokens: Long, val completed: Boolean)

data class ContextWindowUsage(
    val tokensUsed: Int,
    val tokenLimit: Int,
    /** Cumulative Codex counter for this thread. Null means no counter was reported. */
    val sessionTokens: Long? = null,
    val turnUsage: Map<String, TurnTokenUsage> = emptyMap(),
) {
    companion object {
        val Zero = ContextWindowUsage(tokensUsed = 0, tokenLimit = 0)
    }

    // A native push can overtake a history read without carrying any per-turn data.
    // Keep live metrics, but still merge the missing history and monotonic turn counters.
    internal fun mergeHistory(history: ContextWindowUsage, liveArrived: Boolean): ContextWindowUsage {
        if (!liveArrived) return mergeUpdate(history)
        return mergeUpdate(history.copy(
            tokensUsed = if (tokenLimit > 0) tokensUsed else history.tokensUsed,
            tokenLimit = if (tokenLimit > 0) tokenLimit else history.tokenLimit,
            sessionTokens = sessionTokens ?: history.sessionTokens,
        ))
    }

    // The runtime, rollout and older bridges may supply only one of the two metrics.
    fun mergeUpdate(update: ContextWindowUsage): ContextWindowUsage {
        val stale = sessionTokens != null && update.sessionTokens != null && update.sessionTokens < sessionTokens
        val window = if (!stale && update.tokenLimit > 0) update else this
        val turns = if (update.turnUsage.isEmpty()) turnUsage else {
            val merged = LinkedHashMap(turnUsage)
            for ((id, incoming) in update.turnUsage) {
                val old = merged[id]
                if (old?.completed == true || (old != null && old.tokens > incoming.tokens)) continue
                merged[id] = incoming
            }
            while (merged.size > 128) merged.remove(merged.keys.first())
            merged
        }
        return window.copy(sessionTokens = if (stale) sessionTokens else update.sessionTokens ?: sessionTokens,
            turnUsage = turns)
    }

    val tokensRemaining: Int get() = max(0, tokenLimit - tokensUsed)

    val fractionUsed: Double
        get() =
            if (tokenLimit <= 0) {
                0.0
            } else {
                min(1.0, tokensUsed.toDouble() / tokenLimit.toDouble())
            }

    val percentUsed: Int get() = (fractionUsed * 100).roundToInt()

    val percentRemaining: Int get() = max(0, 100 - percentUsed)

    val tokensUsedFormatted: String get() = formatTokenCount(tokensUsed.toLong())

    val tokenLimitFormatted: String get() = formatTokenCount(tokenLimit.toLong())
}

internal fun formatTokenCount(count: Long): String =
    when {
        count >= 1_000_000_000 -> String.format("%.1fB", count / 1_000_000_000.0)
        count >= 1_000_000 -> String.format("%.1fM", count / 1_000_000.0)
        count >= 1_000 -> {
            val value = count / 1_000.0
            if (value % 1.0 == 0.0) "${value.toInt()}K" else String.format("%.1fK", value)
        }
        else -> count.toString()
    }
