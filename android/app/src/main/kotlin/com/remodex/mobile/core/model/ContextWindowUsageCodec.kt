package com.remodex.mobile.core.model

import kotlin.math.max
import kotlin.math.min

/**
 * Decodes bridge `usage` objects for context window display.
 * Key aliases mirror [CodexService+IncomingSupport.swift](../../../../../../../CodexMobile/CodexMobile/Services/CodexService+IncomingSupport.swift) `extractContextWindowUsage`.
 */
object ContextWindowUsageCodec {
    /** Native thread/tokenUsage/updated, bridge snapshots and legacy envelopes. */
    fun decodeFromIncomingUsageParams(params: RPCObject?): ContextWindowUsage? {
        if (params == null) return null
        val env = params["msg"]?.objectValue ?: params["event"]?.objectValue
        return decode(params["tokenUsage"] ?: env?.get("tokenUsage"))
            ?: decode(params["usage"] ?: env?.get("usage"))
            ?: decodeObject(params)
    }

    fun decodeFromThreadReadThreadObject(threadObject: RPCObject): ContextWindowUsage? =
        decode(threadObject["tokenUsage"]) ?: decodeObject(threadObject)

    fun decodeFromLegacyTokenCountPayload(payload: RPCObject): ContextWindowUsage? =
        decodeBreakdown(payload["info"]?.objectValue ?: payload)

    private fun counter(value: JSONValue?): Long? =
        (value?.longValue ?: value?.stringValue?.toLongOrNull())?.takeIf { it >= 0 }

    private fun decodeBreakdown(info: RPCObject): ContextWindowUsage? {
        val total = (info["total"] ?: info["total_token_usage"] ?: info["totalTokenUsage"])?.objectValue
        val sessionTokens = counter(total?.get("totalTokens") ?: total?.get("total_tokens"))
        val last = (info["last"] ?: info["last_token_usage"] ?: info["lastTokenUsage"])?.objectValue
            ?: info
        val limit = firstInt(info, listOf("modelContextWindow", "model_context_window", "contextWindow",
            "context_window", "tokenLimit", "token_limit"))
        val input = firstInt(last, listOf("inputTokens", "input_tokens"))
        val output = firstInt(last, listOf("outputTokens", "output_tokens"))
        val used = firstInt(last, listOf("totalTokens", "total_tokens"))
            ?: if (input != null || output != null) (input ?: 0) + (output ?: 0) else null
        if (limit == null || limit <= 0 || used == null) {
            return sessionTokens?.let { ContextWindowUsage(0, 0, it) }
        }
        return ContextWindowUsage(used.coerceIn(0, limit), limit, sessionTokens)
    }

    fun decode(usageValue: JSONValue?): ContextWindowUsage? {
        val obj =
            when (usageValue) {
                null, JSONValue.Null -> return null
                is JSONValue.Obj -> usageValue.map
                else -> return null
            }
        return decodeObject(obj)
    }

    fun decodeObject(usageObject: Map<String, JSONValue>): ContextWindowUsage? {
        if ("last" in usageObject || "total_token_usage" in usageObject || "last_token_usage" in usageObject ||
            "lastTokenUsage" in usageObject || "totalTokenUsage" in usageObject || "total" in usageObject
        ) {
            decodeBreakdown(usageObject)?.let { return it }
        }
        val sessionTokens = counter(usageObject["sessionTokens"])
        val turns = buildMap {
            usageObject["turnUsage"]?.objectValue?.forEach { (id, value) ->
                if (id.isBlank() || size >= 128) return@forEach
                val entry = value.objectValue ?: return@forEach
                val tokens = counter(entry["tokens"]) ?: return@forEach
                val completed = entry["completed"]?.boolValue ?: return@forEach
                put(id, TurnTokenUsage(tokens, completed))
            }
        }
        val tokensUsed =
            firstInt(
                usageObject,
                listOf(
                    "tokensUsed",
                    "tokens_used",
                    "totalTokens",
                    "total_tokens",
                    "usedTokens",
                    "used_tokens",
                    "inputTokens",
                    "input_tokens",
                ),
            )

        val explicitLimit =
            firstInt(
                usageObject,
                listOf(
                    "tokenLimit",
                    "token_limit",
                    "maxTokens",
                    "max_tokens",
                    "contextWindow",
                    "context_window",
                    "contextSize",
                    "context_size",
                    "maxContextTokens",
                    "max_context_tokens",
                    "inputTokenLimit",
                    "input_token_limit",
                    "maxInputTokens",
                    "max_input_tokens",
                ),
            )

        val tokensRemaining =
            firstInt(
                usageObject,
                listOf(
                    "tokensRemaining",
                    "tokens_remaining",
                    "remainingTokens",
                    "remaining_tokens",
                    "remainingInputTokens",
                    "remaining_input_tokens",
                ),
            )

        val resolvedTokensUsed = max(0, tokensUsed ?: 0)
        val resolvedTokenLimit =
            explicitLimit
                ?: tokensRemaining?.let { rem -> resolvedTokensUsed + max(0, rem) }

        if (resolvedTokenLimit == null || resolvedTokenLimit <= 0) {
            if (sessionTokens == null && turns.isEmpty()) return null
            return ContextWindowUsage(0, 0, sessionTokens, turns)
        }

        return ContextWindowUsage(
            tokensUsed = min(resolvedTokensUsed, resolvedTokenLimit),
            tokenLimit = resolvedTokenLimit,
            sessionTokens = sessionTokens,
            turnUsage = turns,
        )
    }

    private fun firstInt(
        o: Map<String, JSONValue>,
        keys: List<String>,
    ): Int? {
        for (k in keys) {
            when (val v = o[k]) {
                is JSONValue.NumLong -> return v.value.toInt()
                is JSONValue.NumDouble -> return v.value.toInt()
                is JSONValue.Str -> v.value.toIntOrNull()?.let { return it }
                else -> continue
            }
        }
        return null
    }
}
