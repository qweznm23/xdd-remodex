package com.remodex.mobile.services

import com.remodex.mobile.R
import com.remodex.mobile.core.error.CodexServiceError
import com.remodex.mobile.core.model.JSONValue
import com.remodex.mobile.core.model.RPCMessage
import com.remodex.mobile.core.model.UsageStatusRefreshPolicy
import com.remodex.mobile.core.transport.ConnectionState
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal fun CodexService.handleQuotaProfileResponse(
    method: String,
    result: Map<String, JSONValue>,
    generation: Long,
) {
    synchronized(rateLimitRefreshGuard) {
        if (!sessionReady || generation != connectionGeneration) return
        when (method) {
            "account/profiles/switch", "account/profiles/restart", "account/profiles/adopt" -> {
                if (result["status"]?.stringValue != "restart_scheduled") return
                val retry = method != "account/profiles/switch"
                if (retry && rateLimitRefreshGuard.pendingSwitch == null) return
                val operation = result["operationId"]?.stringValue?.takeIf { it.isNotBlank() } ?: return
                val profile = (result[if (retry) "expectedProfile" else "profile"]?.stringValue
                    ?: rateLimitRefreshGuard.pendingSwitch?.profile?.takeIf { retry })?.takeIf { it.isNotBlank() } ?: return
                clearCodexQuota(RateLimitRefreshGuard.PendingSwitch(operation, profile))
            }
            "account/profiles/list" -> {
                if (!rateLimitRefreshGuard.confirmSwitch(result)) return
                scope.launch { refreshRateLimitsInternal(expectedGeneration = generation) }
            }
        }
    }
}

/**
 * Account rate limits (`account/rateLimits/read`, `account/rateLimits/updated`).
 * Parity with [CodexService+Status.swift](../../../../../../../../CodexMobile/CodexMobile/Services/CodexService+Status.swift).
 */
internal fun CodexService.handleRateLimitsUpdatedParams(params: Map<String, JSONValue>?) {
    if (params == null) return
    synchronized(rateLimitRefreshGuard) {
        try {
            if (!sessionReady || rateLimitRefreshGuard.pendingSwitch != null) return
            val incoming = RateLimitPayloadCodec.decodeRateLimitBuckets(params)
            if (incoming.isEmpty()) return
            _rateLimitBuckets.value = RateLimitPayloadCodec.mergeRateLimitBuckets(_rateLimitBuckets.value, incoming)
                .sortedBy { it.sortDurationMins }
            rateLimitRefreshGuard.pushed(incoming)
            _hasResolvedRateLimitsSnapshot.value = true
            // Rolling quota updates do not prove that the last full read (including cards) succeeded.
        } catch (failure: Exception) {
            android.util.Log.e("RemodexUsage", "operation=account/rateLimits/updated stage=decode attempt=1", failure)
        }
    }
}

internal suspend fun CodexService.refreshRateLimitsForRepository() =
    withContext(Dispatchers.IO) {
        refreshRateLimitsInternal(force = true)
    }

internal suspend fun CodexService.refreshUsageStatusForRepository(threadId: String?, force: Boolean) =
    withContext(Dispatchers.IO) {
        refreshRateLimitsInternal(force)
        val tid = threadId?.trim().orEmpty()
        if (tid.isNotEmpty()) {
            refreshContextWindowUsageInternal(tid)
        }
    }

internal fun CodexService.shouldAutoRefreshUsageStatusForRepository(threadId: String?): Boolean =
    UsageStatusRefreshPolicy.shouldAutoRefresh(
        sessionReady = sessionReady,
        connected = _connectionState.value is ConnectionState.Connected,
        threadId = threadId,
        contextWindowUsageByThread = _contextWindowUsageByThread.value,
        hasResolvedRateLimitsSnapshot = _hasResolvedRateLimitsSnapshot.value,
    )

internal suspend fun CodexService.refreshRateLimitsInternal(
    force: Boolean = false,
    expectedGeneration: Long = connectionGeneration,
) {
    val ticket = synchronized(rateLimitRefreshGuard) {
        if (!sessionReady || expectedGeneration != connectionGeneration) return
        val request = rateLimitRefreshGuard.begin(expectedGeneration, force) ?: return
        _isLoadingRateLimits.value = true
        request
    }
    var stage = "request"
    var attempts = 0
    try {
        // Settings may have been closed before its restart poll completed. Reuse the next
        // foreground/manual refresh to verify the switch, without adding a polling job.
        if (ticket.verification != null) {
            stage = "account/profiles/list after switch"
            attempts = 1
            val reply = withTimeoutOrNull(30_000L) {
                sendRequestImpl("account/profiles/list", JSONValue.Obj(emptyMap()))
            } ?: throw java.util.concurrent.TimeoutException("Timed out at $stage")
            reply.error?.let { throw CodexServiceError.RpcFailure(it) }
            val result = reply.result?.objectValue ?: throw CodexServiceError.InvalidResponse("Missing profile list after switch")
            synchronized(rateLimitRefreshGuard) {
                if (!sessionReady || !rateLimitRefreshGuard.isCurrent(ticket, connectionGeneration) ||
                    !rateLimitRefreshGuard.confirmSwitch(result, ticket)) return
            }
            stage = "request"
            attempts = 0
        }
        val response = fetchRateLimitsWithCompatRetry { params ->
            attempts++
            sendRequestImpl("account/rateLimits/read", params)
        }
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        stage = "decode"
        val resultObject = response.result?.objectValue
            ?: throw CodexServiceError.InvalidResponse("account/rateLimits/read response missing payload")
        // Decode all parts before publishing any part; malformed cards must not create a false success time.
        val details = AccountUsageDetailsCodec.decode(resultObject)
        val buckets = RateLimitPayloadCodec.decodeRateLimitBuckets(resultObject)
        synchronized(rateLimitRefreshGuard) {
            if (!sessionReady || !rateLimitRefreshGuard.isCurrent(ticket, connectionGeneration)) return
            _rateLimitBuckets.value = RateLimitPayloadCodec.mergeRateLimitBuckets(buckets, ticket.pushedBuckets)
                .sortedBy { it.sortDurationMins }
            _accountUsageDetails.value = details.copy(lastSuccessfulReadAt = java.time.Instant.now())
            _hasResolvedRateLimitsSnapshot.value = true
            _rateLimitsErrorMessage.value = null
        }
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        synchronized(rateLimitRefreshGuard) { rateLimitRefreshGuard.cancel(ticket) }
        throw cancelled
    } catch (failure: Exception) {
        val code = (failure as? CodexServiceError.RpcFailure)?.rpcError?.code
        android.util.Log.e("RemodexUsage", "operation=account/rateLimits/read stage=$stage attempts=$attempts rpcCode=$code", failure)
        synchronized(rateLimitRefreshGuard) {
            if (sessionReady && rateLimitRefreshGuard.isCurrent(ticket, connectionGeneration)) {
                // Keep the previous successful data/time, explicitly accompanied by the refresh failure.
                _rateLimitsErrorMessage.value = failure.message?.takeIf { it.isNotBlank() }
                    ?: appContext.getString(R.string.usage_rate_limits_load_failed)
            }
        }
    } finally {
        synchronized(rateLimitRefreshGuard) {
            if (rateLimitRefreshGuard.isCurrent(ticket, connectionGeneration)) _isLoadingRateLimits.value = false
            rateLimitRefreshGuard.finish(ticket)
        }
    }
}

internal suspend fun fetchRateLimitsWithCompatRetry(request: suspend (JSONValue) -> RPCMessage): RPCMessage {
    return try {
        request(JSONValue.Obj(mapOf("excludeResetCreditDetails" to JSONValue.Bool(false))))
    } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
    catch (first: Exception) {
        if (!shouldRetryRateLimitsWithEmptyParams(first)) throw first
        try { request(JSONValue.Obj(emptyMap())) }
        catch (failure: Exception) {
            if (failure !== first) failure.addSuppressed(first)
            throw failure
        }
    }
}

private fun shouldRetryRateLimitsWithEmptyParams(e: Throwable): Boolean {
    val rpc = (e as? CodexServiceError.RpcFailure)?.rpcError ?: return false
    if (rpc.code != -32602 && rpc.code != -32600) return false
    val lowered = rpc.message.lowercase()
    return lowered.contains("invalid params") ||
        lowered.contains("invalid param") ||
        lowered.contains("failed to parse") ||
        lowered.contains("expected") ||
        lowered.contains("missing field `params`") ||
        lowered.contains("missing field params")
}

internal suspend fun CodexService.refreshAntigravityAccountForRepository(force: Boolean = false) =
    withContext(Dispatchers.IO) {
        refreshAntigravityAccountInternal(force)
    }

private const val ANTIGRAVITY_ACCOUNT_COOLDOWN_MS = 30_000L

internal suspend fun CodexService.refreshAntigravityAccountInternal(force: Boolean = false) {
    val generation: Long
    synchronized(antigravityAccountLock) {
        if (!sessionReady) return
        if (antigravityAccountInFlight) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (!force && _antigravityAccount.value != null && now - antigravityAccountLastFetchMs < ANTIGRAVITY_ACCOUNT_COOLDOWN_MS) {
            return
        }
        antigravityAccountInFlight = true
        _isLoadingAntigravityAccount.value = true
        generation = connectionGeneration
    }
    try {
        val response = sendRequestImpl("remodex/antigravity/account/read", JSONValue.Obj(emptyMap()))
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        val resultObject = response.result?.objectValue
            ?: throw CodexServiceError.InvalidResponse("Antigravity account response missing result")
        val snapshot = com.remodex.mobile.core.model.decodeAntigravityAccountSnapshot(resultObject)
        synchronized(antigravityAccountLock) {
            if (!sessionReady || connectionGeneration != generation) return
            _antigravityAccount.value = snapshot
            _antigravityAccountError.value = null
            antigravityAccountLastFetchMs = android.os.SystemClock.elapsedRealtime()
        }
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        android.util.Log.w("RemodexAntigravity", "operation=remodex/antigravity/account/read stage=refresh", failure)
        synchronized(antigravityAccountLock) {
            if (sessionReady && connectionGeneration == generation) {
                _antigravityAccountError.value = failure.message?.takeIf { it.isNotBlank() }
                    ?: failure.javaClass.simpleName
            }
        }
    } finally {
        synchronized(antigravityAccountLock) {
            antigravityAccountInFlight = false
            _isLoadingAntigravityAccount.value = false
        }
    }
}

private fun CodexService.clearCodexQuota(switch: RateLimitRefreshGuard.PendingSwitch? = null) {
    synchronized(rateLimitRefreshGuard) {
        rateLimitRefreshGuard.reset(switch)
        _accountUsageDetails.value = com.remodex.mobile.core.model.AccountUsageDetails()
        _rateLimitBuckets.value = emptyList()
        _isLoadingRateLimits.value = false
        _rateLimitsErrorMessage.value = null
        _hasResolvedRateLimitsSnapshot.value = false
    }
}

internal fun CodexService.clearAccountQuota() {
    clearCodexQuota()
    synchronized(antigravityAccountLock) {
        antigravityAccountInFlight = false
        antigravityAccountLastFetchMs = 0L
        _antigravityAccount.value = null
        _isLoadingAntigravityAccount.value = false
        _antigravityAccountError.value = null
    }
}
