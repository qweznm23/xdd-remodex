package com.remodex.mobile.services

import com.remodex.mobile.core.error.CodexServiceError
import com.remodex.mobile.data.ThreadHostAction
import com.remodex.mobile.core.model.CodexThreadSyncState
import com.remodex.mobile.core.model.JSONValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Mirrors [CodexService+Sync.swift](../../../../../../../../CodexMobile/CodexMobile/Services/CodexService+Sync.swift)
 * archiveThreadGroup / deleteLocalThreadGroup.
 */
internal suspend fun CodexService.archiveThreadGroupForRepository(threadIds: List<String>): List<String> =
    withContext(Dispatchers.IO) {
        archiveThreadGroupInternal(threadIds)
    }

internal suspend fun CodexService.deleteLocalThreadGroupForRepository(threadIds: List<String>): List<String> =
    withContext(Dispatchers.IO) {
        deleteLocalThreadGroupInternal(threadIds)
    }

internal class ProjectArchiveFailure(
    val confirmed: List<String>,
    val unconfirmed: String,
    val remaining: List<String>,
    cause: Exception,
) : Exception("thread/archive stopped after ${confirmed.size} confirmations", cause)

internal suspend fun archiveProjectThreads(ids: List<String>, archive: suspend (String) -> Unit): List<String> {
    val targets = ids.distinct()
    for ((index, id) in targets.withIndex()) {
        try {
            archive(id)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            throw ProjectArchiveFailure(targets.take(index), id, targets.drop(index + 1), error)
        }
    }
    return targets
}

internal suspend fun CodexService.archiveThreadGroupInternal(threadIds: List<String>): List<String> {
    val device = resolvedMacScopedPersistenceDeviceId() ?: throw CodexServiceError.Disconnected
    val generation = connectionGeneration
    return archiveProjectThreads(threadIds) { id ->
        threadRefreshMutex.withLock {
            if (generation != connectionGeneration || device != resolvedMacScopedPersistenceDeviceId())
                throw CodexServiceError.Disconnected
            // A native parent archive can already have archived its children.
            if (_threads.value.none { it.id == id && it.syncState == CodexThreadSyncState.archivedLocal }) {
                requestThreadAction(id, device, ThreadHostAction.Archive, generation)
                setThreadArchivedLocally(id, true)
            }
        }
    }
}

internal suspend fun CodexService.deleteLocalThreadGroupInternal(threadIds: List<String>): List<String> {
    val rootThreadIds = collectRootThreadIds(threadIds)
    val subtreeThreadIds = rootThreadIds.flatMap { collectSubtreeThreadIds(it) }
    val allIds = (subtreeThreadIds + rootThreadIds).distinct()
    for (tid in allIds) {
        deleteThreadLocallyInternal(tid)
    }
    return rootThreadIds
}

private fun CodexService.collectRootThreadIds(threadIds: List<String>): List<String> {
    val allThreads = _threads.value
    val inputSet = threadIds.toSet()
    return inputSet.filter { tid ->
        val thread = allThreads.find { it.id == tid } ?: return@filter true
        thread.parentThreadId == null || thread.parentThreadId !in inputSet
    }
}

private fun CodexService.collectSubtreeThreadIds(parentId: String): List<String> {
    val allThreads = _threads.value
    val queue = ArrayDeque<String>()
    queue.add(parentId)
    val visited = mutableSetOf<String>()
    val descendants = mutableListOf<String>()
    while (queue.isNotEmpty()) {
        val current = queue.removeFirst()
        for (thread in allThreads) {
            if (thread.parentThreadId == current && visited.add(thread.id)) {
                descendants.add(thread.id)
                queue.add(thread.id)
            }
        }
    }
    return descendants
}

internal suspend fun CodexService.changeThreadArchive(threadId: String, archived: Boolean) {
    threadRefreshMutex.withLock {
        val connection = webSocket
        val device = resolvedMacScopedPersistenceDeviceId()
        sendRequestImpl(if (archived) "thread/archive" else "thread/unarchive",
            JSONValue.Obj(mapOf("threadId" to JSONValue.Str(threadId), *nativeAnnotationRequirement(threadId))))
        if (connection !== webSocket || device != resolvedMacScopedPersistenceDeviceId()) throw CodexServiceError.Disconnected
        setThreadArchivedLocally(threadId, archived)
    }
}

internal suspend fun CodexService.setThreadArchivedLocally(
    threadId: String,
    isArchived: Boolean,
) {
    if (isArchived) {
        noteTurnFinished(threadId)
        resumedThreadIds.remove(threadId)
        hydratedThreadIds.remove(threadId)
        loadingHistory.remove(threadId)
        messageTimelineStore.removeThreadMessages(threadId)
        associatedManagedWorktreePathByThreadId.remove(threadId)
        sessionPersistence.removeAssociatedManagedWorktreePath(threadId)
        resolvedMacScopedPersistenceDeviceId()?.let { device ->
            macScopedSessionStore.saveAssociatedManagedWorktreePaths(device, associatedManagedWorktreePathByThreadId.toMap())
        }
    }
    if (isArchived) {
        setScopedLocallyArchivedThreadId(threadId, isArchived = true)
    } else {
        setScopedLocallyArchivedThreadId(threadId, isArchived = false)
    }

    val currentThreads = _threads.value.toMutableList()
    val idx = currentThreads.indexOfFirst { it.id == threadId }
    if (idx >= 0) {
        currentThreads[idx] = currentThreads[idx].copy(
            syncState = if (isArchived) CodexThreadSyncState.archivedLocal else CodexThreadSyncState.live,
        )
    }

    if (isArchived && _activeThreadId.value == threadId) {
        _activeThreadId.value = null
        persistActiveThreadId(null)
    }

    publishThreads(currentThreads)
}
