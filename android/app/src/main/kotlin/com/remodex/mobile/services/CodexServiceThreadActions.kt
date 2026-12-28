package com.remodex.mobile.services

import com.remodex.mobile.core.error.CodexServiceError
import com.remodex.mobile.core.model.CodexMessageDeliveryState
import com.remodex.mobile.core.model.CodexThreadSyncState
import com.remodex.mobile.core.model.JSONValue
import com.remodex.mobile.core.model.ThreadRuntimeStatus
import com.remodex.mobile.data.ThreadHostAction
import java.net.SocketTimeoutException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal suspend fun CodexService.performThreadActionOnHost(
    threadId: String,
    deviceId: String,
    action: ThreadHostAction,
) {
    val generation = connectionGeneration
    withContext(Dispatchers.IO) {
        threadRefreshMutex.withLock {
            requestThreadAction(threadId, deviceId, action, generation)
            when (action) {
                ThreadHostAction.Archive -> setThreadArchivedLocally(threadId, true)
                ThreadHostAction.Delete -> {
                    setScopedLocallyArchivedThreadId(threadId, false)
                    macScopedSessionStore.clearComposerDraft(deviceId, threadId)
                    deleteThreadLocallyInternal(threadId)
                }
            }
        }
    }
}

internal suspend fun CodexService.requestThreadAction(
    threadId: String,
    deviceId: String,
    action: ThreadHostAction,
    generation: Long,
) {
    fun checkHost() {
        if (!sessionReady || connectionGeneration != generation || deviceId.isBlank() ||
            _currentTrustedMacDeviceId.value != deviceId || resolvedMacScopedPersistenceDeviceId() != deviceId
        ) throw CodexServiceError.Disconnected
    }

    fun checkTarget() {
        checkHost()
        val row = _threads.value.firstOrNull { it.id == threadId } ?: throw CodexServiceError.ThreadRemovedOnServer
        if (threadId.isBlank() || !row.supportsHostActions ||
            (action == ThreadHostAction.Archive && row.syncState != CodexThreadSyncState.live)
        ) throw CodexServiceError.InvalidInput("Invalid thread for ${action.method}")
        if (row.runtimeStatus == ThreadRuntimeStatus.Active || threadId in _runningTurnIdByThread.value ||
            threadId in _protectedRunningFallbackThreadIds.value ||
            messageTimelineStore.messagesByThread.value[threadId].orEmpty().any { it.deliveryState == CodexMessageDeliveryState.pending }
        ) throw ThreadBusyException()
    }

    suspend fun rpc(method: String, fields: Map<String, JSONValue>): Map<String, JSONValue> {
        val response = withTimeoutOrNull(30_000L) {
            sendGuardedRequest(method, JSONValue.Obj(fields), ::checkTarget)
        } ?: throw SocketTimeoutException("Timed out at $method")
        checkHost()
        response.error?.let { throw CodexServiceError.RpcFailure(it) }
        return response.result?.objectValue ?: throw CodexServiceError.InvalidResponse("Invalid $method result")
    }

    val target = mapOf("threadId" to JSONValue.Str(threadId))
    // A desktop turn may have started since the menu opened. Read metadata only.
    if (action == ThreadHostAction.Delete) {
        val reply = rpc("thread/read", target + ("includeTurns" to JSONValue.Bool(false)))
        val row = reply["thread"]?.objectValue
        if (row?.get("id")?.stringValue != threadId) throw CodexServiceError.InvalidResponse("thread/read returned an unexpected thread")
        val status = ThreadRuntimeStatus.decode(row["status"]) ?: throw CodexServiceError.InvalidResponse("Missing thread status")
        if (status == ThreadRuntimeStatus.Active) throw ThreadBusyException()
    }
    val receipt = rpc(action.method, if (action == ThreadHostAction.Archive)
        target + nativeAnnotationRequirement(threadId) else target)
    if (action == ThreadHostAction.Delete && threadId.startsWith("antigravity:") &&
        (receipt["deleted"]?.boolValue != true || receipt["threadId"]?.stringValue != threadId)
    ) throw CodexServiceError.InvalidResponse("AGY did not confirm deletion of the requested thread")
}

// Older ACP bridges could acknowledge an edit that only changed their cache.
internal fun nativeAnnotationRequirement(threadId: String): Array<Pair<String, JSONValue>> =
    if (threadId.startsWith("antigravity:")) arrayOf("requireNative" to JSONValue.Bool(true)) else emptyArray()

internal class ThreadBusyException : Exception("Thread is running")
