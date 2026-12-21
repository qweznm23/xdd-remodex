package com.remodex.mobile.services

import com.remodex.mobile.core.error.CodexServiceError
import com.remodex.mobile.core.model.CodexAccessMode
import com.remodex.mobile.core.model.JSONValue

internal enum class TurnStartEffortWireMode {
    UseEffort,
    UseReasoningEffort,
}

internal fun runtimeSandboxPolicyObject(accessMode: CodexAccessMode): JSONValue.Obj =
    when (accessMode) {
        CodexAccessMode.onRequest ->
            JSONValue.Obj(
                linkedMapOf(
                    "type" to JSONValue.Str("workspaceWrite"),
                    "networkAccess" to JSONValue.Bool(true),
                ),
            )
        CodexAccessMode.fullAccess ->
            JSONValue.Obj(
                linkedMapOf(
                    "type" to JSONValue.Str("dangerFullAccess"),
                ),
            )
    }

/**
 * iOS `runtimeServiceTierForTurn`: omit the `serviceTier` field after the bridge has rejected it once this session
 * (`supportsServiceTier` on `CodexService`).
 */
internal fun shouldWireServiceTier(
    supportsBridgeServiceTier: Boolean,
    hasTierSelection: Boolean,
): Boolean = supportsBridgeServiceTier && hasTierSelection

/**
 * When the primary wire key is [TurnStartEffortWireMode.UseEffort] (`effort`, matching iOS), retry with
 * `reasoningEffort` if the bridge rejects the param shape.
 */
internal fun shouldRetryTurnStartWithoutServiceTier(error: Throwable): Boolean {
    val rpcFailure = error as? CodexServiceError.RpcFailure ?: return false
    val code = rpcFailure.rpcError.code
    if (code != -32600 && code != -32602) return false
    val message = rpcFailure.rpcError.message.lowercase()
    return message.contains("servicetier") ||
        message.contains("service tier") ||
        message.contains("unknown field") ||
        message.contains("unexpected field") ||
        message.contains("unrecognized field") ||
        message.contains("invalid param") ||
        message.contains("invalid params") ||
        message.contains("failed to parse") ||
        message.contains("missing field") ||
        message.contains("expected")
}

internal fun shouldRetryTurnStartEffortKeyAlias(
    error: Throwable,
    mode: TurnStartEffortWireMode,
): Boolean {
    if (mode != TurnStartEffortWireMode.UseEffort) return false
    val rpcFailure = error as? CodexServiceError.RpcFailure ?: return false
    val code = rpcFailure.rpcError.code
    if (code != -32600 && code != -32602) return false
    val m = rpcFailure.rpcError.message.lowercase()
    if (!(m.contains("effort") || m.contains("reasoning"))) return false
    return m.contains("unknown") ||
        m.contains("unexpected") ||
        m.contains("unrecognized") ||
        m.contains("invalid") ||
        m.contains("missing")
}
