package com.remodex.mobile.services

import com.remodex.mobile.core.model.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlin.test.*

class AccountSwitchQuotaTest {
    private fun profileResult(operation: String, profile: String, status: String) = JSONValue.Obj(mapOf(
        "status" to JSONValue.Str("available"),
        "operationId" to JSONValue.Str(operation),
        "selectedProfile" to JSONValue.Str(profile),
        "restartStatus" to JSONValue.Str(status),
    ))

    private fun quota(used: Long) = JSONValue.Obj(mapOf("rateLimits" to JSONValue.Obj(mapOf(
        "limitId" to JSONValue.Str("codex"),
        "primary" to JSONValue.Obj(mapOf(
            "windowDurationMins" to JSONValue.NumLong(10080),
            "usedPercent" to JSONValue.NumLong(used),
        )),
    ))))

    private var status = profileResult("switch-4", "4", "restart_scheduled")
    private var reads = 0
    private var readQuota: suspend () -> JSONValue = { quota(40) }

    // Exercise the same request/response and quota cache paths as Settings, without a device or real credentials.
    private fun service(scope: CoroutineScope): CodexService {
        val type = Class.forName("sun.misc.Unsafe")
        val unsafe = type.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        return (type.getMethod("allocateInstance", Class::class.java).invoke(unsafe, CodexService::class.java) as CodexService).apply {
            sessionReady = true
            setReplayTestField("scope", scope)
            setReplayTestField("rateLimitRefreshGuard", RateLimitRefreshGuard())
            setReplayTestField("_rateLimitBuckets", MutableStateFlow(emptyList<CodexRateLimitBucket>()))
            setReplayTestField("_accountUsageDetails", MutableStateFlow(AccountUsageDetails()))
            setReplayTestField("_isLoadingRateLimits", MutableStateFlow(false))
            setReplayTestField("_rateLimitsErrorMessage", MutableStateFlow<String?>(null))
            setReplayTestField("_hasResolvedRateLimitsSnapshot", MutableStateFlow(false))
            testRpcRequestHandler = { method, _ ->
                RPCMessage(result = when (method) {
                    "account/profiles/switch" -> JSONValue.Obj(mapOf(
                        "operationId" to JSONValue.Str("switch-4"), "profile" to JSONValue.Str("4"),
                        "status" to JSONValue.Str("restart_scheduled"),
                    ))
                    "account/profiles/list" -> status
                    "account/rateLimits/read" -> { reads++; readQuota() }
                    else -> error(method)
                })
            }
        }
    }

    @Test fun sameConnectionVerifiedSwitchRefreshesOnceAndLateOldReadCannotReplaceIt() = runTest {
        val service = service(this)
        val old = CompletableDeferred<JSONValue>()
        readQuota = { old.await() }
        val previous = launch { service.refreshRateLimitsInternal() }
        yield()
        assertEquals(1, reads)
        service.sendRequest("account/profiles/switch", null)
        service.handleRateLimitsUpdatedParams(quota(98).map)
        assertTrue(service._rateLimitBuckets.value.isEmpty())
        readQuota = { quota(40) }
        status = profileResult("switch-4", "4", "ready")
        repeat(2) { service.sendRequest("account/profiles/list", null) }
        yield()
        assertEquals(60, accountWeeklyQuota(service._rateLimitBuckets.value)?.remainingPercent)
        old.complete(quota(98))
        previous.join()
        service.refreshRateLimitsInternal()
        assertEquals(2, reads)
        assertEquals(60, accountWeeklyQuota(service._rateLimitBuckets.value)?.remainingPercent)
        assertNotNull(service._accountUsageDetails.value.lastSuccessfulReadAt)
    }

    @Test fun manualRefreshVerifiesWithoutSettingsAndRejectsWrongOrUnconfirmedAccount() = runTest {
        val service = service(this)
        service.sendRequest("account/profiles/switch", null)
        for (reply in listOf(status, profileResult("old", "4", "ready"), profileResult("switch-4", "1", "ready"),
            profileResult("switch-4", "4", "verification_failed"))) {
            status = reply
            service.refreshRateLimitsInternal(force = true)
            assertEquals(0, reads)
            assertFalse(service._isLoadingRateLimits.value)
        }
        status = profileResult("switch-4", "4", "ready")
        service.refreshRateLimitsInternal(force = true)
        assertEquals(1, reads)
        assertEquals(60, accountWeeklyQuota(service._rateLimitBuckets.value)?.remainingPercent)
    }

    @Test fun cancelledVerificationDoesNotBlockNextAutomaticReadOrAcceptOldConnection() = runTest {
        val service = service(this)
        service.sendRequest("account/profiles/switch", null)
        status = profileResult("switch-4", "4", "ready")
        service.handleQuotaProfileResponse("account/profiles/list", status.map, service.connectionGeneration - 1)
        assertNotNull(service.rateLimitRefreshGuard.pendingSwitch)
        val handler = service.testRpcRequestHandler
        service.testRpcRequestHandler = { _, _ -> throw CancellationException("left usage screen") }
        assertFailsWith<CancellationException> { service.refreshRateLimitsInternal() }
        assertFalse(service._isLoadingRateLimits.value)
        service.testRpcRequestHandler = handler
        service.refreshRateLimitsInternal()
        assertEquals(1, reads)
        assertEquals(60, accountWeeklyQuota(service._rateLimitBuckets.value)?.remainingPercent)
    }
}
