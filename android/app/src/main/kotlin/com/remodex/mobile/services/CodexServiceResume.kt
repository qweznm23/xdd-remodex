package com.remodex.mobile.services

import com.remodex.mobile.core.error.CodexServiceError
import com.remodex.mobile.core.model.CodexThread
import com.remodex.mobile.core.model.CodexThreadSyncState
import com.remodex.mobile.core.model.JSONValue

/**
 * Mirrors [CodexService.ensureThreadResumed] in
 * [CodexService+ThreadsTurns.swift](../../../../../../../../CodexMobile/CodexMobile/Services/CodexService+ThreadsTurns.swift).
 */
internal suspend fun CodexService.ensureThreadResumedInternal(
    threadId: String,
    force: Boolean = false,
    preferredProjectPath: String? = null,
    modelIdentifierOverride: String? = null,
    expectedGeneration: Long = connectionGeneration,
): CodexThread? {
    fun checkConnection() {
        if (!sessionReady || connectionGeneration != expectedGeneration) throw CodexServiceError.Disconnected
    }
    checkConnection()
    val tid = threadId.trim()
    if (tid.isEmpty()) return null
    // A locally acknowledged thread/start has no saved history until turn/start.
    // This also covers the settings read-back before the first draft is submitted.
    if (threadRuntimeSelection.awaitingFirstTurn(tid, expectedGeneration)) {
        return _threads.value.find { it.id == tid }
    }
    if (!force && resumedThreadIds.contains(tid)) {
        return _threads.value.find { it.id == tid }
    }

    val beforeResume = _threads.value.firstOrNull { it.id == tid }
    val generation = expectedGeneration
    val normalizedPreferred =
        CodexThread.normalizeProjectPath(preferredProjectPath?.trim()?.takeIf { it.isNotEmpty() })
    val cwd = normalizedPreferred
    val before = executionStates.value[tid]
    val settingsBefore = threadRuntimeSelection.snapshotVersion(tid)
    val model = modelIdentifierOverride?.trim()?.takeIf { it.isNotEmpty() }

    val camelParams =
        buildMap {
            put("threadId", JSONValue.Str(tid))
            put("excludeTurns", JSONValue.Bool(true))
            cwd?.let { put("cwd", JSONValue.Str(it)) }
            model?.let { put("model", JSONValue.Str(it)) }
        }

    val response =
        try {
            sendGuardedRequest("thread/resume", JSONValue.Obj(camelParams), ::checkConnection)
        } catch (e: CodexServiceError.RpcFailure) {
            if (shouldRetryThreadResumeSnakeCase(e)) {
                val snake =
                    buildMap {
                        put("thread_id", JSONValue.Str(tid))
                        put("excludeTurns", JSONValue.Bool(true))
                        cwd?.let { put("cwd", JSONValue.Str(it)) }
                        model?.let { put("model", JSONValue.Str(it)) }
                    }
                sendGuardedRequest("thread/resume", JSONValue.Obj(snake), ::checkConnection)
            } else {
                throw e
            }
        }

    if (!sessionReady || generation != connectionGeneration) {
        throw kotlinx.coroutines.CancellationException("Thread resume belongs to a replaced connection")
    }
    val result = response.result as? JSONValue.Obj
        ?: throw CodexServiceError.InvalidResponse("thread/resume missing result object")
    val threadEl = result.map["thread"] as? JSONValue.Obj
        ?: throw CodexServiceError.InvalidResponse("thread/resume missing thread object")
    val decoded = CodexThread.fromJsonObject(jsonObjectFromRpc(threadEl))
    if (decoded.id != tid) throw CodexServiceError.InvalidResponse("thread/resume returned another thread")
    observeExecution(tid, threadEl.map + result.map, before, compareSnapshot = true, generation = generation)
    synchronized(threadRuntimeSelection) {
        threadRuntimeSelection.observeResume(tid, runtimeSelectionForThread(tid), result.map,
            threadEl.map["runtimeSettings"]?.objectValue, settingsBefore)
    }
    val current = _threads.value.firstOrNull { it.id == tid }
    val statusChanged = current != null && (current.waitingOnUserInput != beforeResume?.waitingOnUserInput ||
        current.runtimeStatus != beforeResume?.runtimeStatus)
    val resumed = if (statusChanged && current != null) {
        decoded.copy(runtimeStatus = current.runtimeStatus, waitingOnUserInput = current.waitingOnUserInput)
    } else decoded
    val live = applyAuthoritativeProjectPathToServerThread(resumed.copy(syncState = CodexThreadSyncState.live))
    publishThreads(upsertThreadRow(_threads.value, live))
    confirmAuthoritativeProjectPathIfNeeded(tid, live.normalizedProjectPath, authoritativeProjectPathByThreadId)
    if (!statusChanged || current?.runtimeStatus == com.remodex.mobile.core.model.ThreadRuntimeStatus.Active && decoded.runtimeStatus == current.runtimeStatus) rehydrateRunningTurnFromThreadRead(tid, threadEl.map)
    resumedThreadIds.add(tid)
    return live

}

private fun shouldRetryThreadResumeSnakeCase(e: CodexServiceError.RpcFailure): Boolean {
    val c = e.rpcError.code
    if (c != -32600 && c != -32602) return false
    val m = e.rpcError.message.lowercase()
    val hints =
        listOf(
            "threadid",
            "thread_id",
            "cwd",
            "model",
            "unknown field",
            "missing field",
            "invalid",
        )
    return hints.any { m.contains(it) }
}

// The queue is usable without an interactive subscription. Never mark this
// thread resumed: its original writer may release it before the next send.
internal fun Throwable.hasExternalCodexQueue(threadId: String): Boolean {
    val rpc = (this as? CodexServiceError.RpcFailure)?.rpcError ?: return false
    val data = rpc.data?.objectValue ?: return false
    return rpc.code == -32000 && !threadId.startsWith("antigravity:") &&
        data["errorCode"]?.stringValue == "ACTIVE_WRITER_UNAVAILABLE" &&
        data["submissionRoute"]?.stringValue == "codexNativeQueue" &&
        data["threadId"]?.stringValue == threadId
}

internal suspend fun CodexService.resumeForHistory(threadId: String) {
    val generation = connectionGeneration
    try {
        ensureThreadResumedInternal(threadId, force = true, expectedGeneration = generation)
    } catch (failure: CodexServiceError.RpcFailure) {
        if (!failure.hasExternalCodexQueue(threadId) || !sessionReady || connectionGeneration != generation) throw failure
        resumedThreadIds.remove(threadId)
        // The bridge tracks the external writer's rollout. History reads and
        // status probes continue independently of interactive write access.
    }
}
