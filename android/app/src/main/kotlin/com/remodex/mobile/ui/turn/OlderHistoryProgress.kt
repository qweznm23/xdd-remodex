package com.remodex.mobile.ui.turn

import com.remodex.mobile.core.model.CodexMessage
import com.remodex.mobile.core.model.CodexMessageKind
import com.remodex.mobile.core.model.CodexMessageRole
import com.remodex.mobile.core.model.ConversationMediaType
import com.remodex.mobile.core.model.JSONValue
import com.remodex.mobile.core.model.ThreadHistoryPaginationState
import com.remodex.mobile.core.model.hasConversationContent
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/** Reuse the committed older cursor, yielding between pages so live messages can stop the search. */
internal suspend fun loadInitialConversationContent(
    revision: Long,
    messages: () -> List<CodexMessage>,
    pagination: () -> ThreadHistoryPaginationState?,
    loadPage: suspend () -> Unit,
) {
    val visited = mutableSetOf<JSONValue>()
    while (visited.size < 2 && messages().asReversed().none { it.hasConversationContent() }) {
        val state = pagination() ?: return
        if (state.initialLoadRevision != revision) throw CancellationException("Conversation refresh superseded initial history search")
        if (!state.canLoadOlder) return
        if (!state.requiresHistoryReload) check(visited.add(requireNotNull(state.recentGapCursor ?: state.olderCursor))) { "Initial history repeated an older cursor after ${visited.size} pages" }
        else return // The explicit load action re-establishes the native cursor after eviction.
        loadPage()
        kotlinx.coroutines.yield()
    }
}

/** One gesture can traverse cached/invisible pages, stopping at real older content or server EOF. */
internal suspend fun loadOlderHistoryUntilVisibleProgress(
    beforeMessageId: String?,
    messages: () -> List<CodexMessage>,
    pagination: () -> ThreadHistoryPaginationState?,
    loadPage: suspend () -> Unit,
    timeoutMillis: Long = 45_000,
    minVisibleMessages: Int = 1,
) {
    var revision = pagination()?.initialLoadRevision
    val visited = mutableSetOf<JSONValue>()
    var pages = 0
    val targetVisible = minVisibleMessages.coerceAtLeast(1)
    val completed = withTimeoutOrNull(timeoutMillis) {
        while (pages < 4) {
            val state = pagination()
            if (state?.initialLoadRevision != revision) throw CancellationException("Older history load superseded by refresh")
            val rows = messages()
            val boundary = olderHistoryBoundary(rows, beforeMessageId)
            if (countOlderVisibleConversationMessages(rows, boundary) >= targetVisible && state?.recentGapCursor == null) break
            if (state?.canLoadOlder != true) break
            val cursor = state.recentGapCursor ?: state.olderCursor
            if (!state.requiresHistoryReload && (cursor == null || !visited.add(cursor))) throw IllegalStateException("History load completed without cursor progress stage=older-history-progress pages=$pages")
            loadPage()
            pages++
            // A trimmed cache must rebuild its own cursor before fetching older
            // items. Accept that revision only while our original boundary survives.
            if (state.requiresHistoryReload) {
                val restored = pagination()
                if (restored?.initialTurnsLoaded == true && !restored.requiresHistoryReload &&
                    beforeMessageId != null && messages().any { it.id == beforeMessageId }
                ) revision = restored.initialLoadRevision
            }
        }
        true
    }
    if (completed == null) throw TimeoutException("Older history timed out stage=older-history-progress pages=$pages timeoutMs=$timeoutMillis; successfully loaded cursors are retained")
}

internal fun historyWindowBoundaryId(window: List<CodexMessage>, rows: List<CodexMessage>): String? {
    val first = window.firstOrNull()?.id ?: return null
    if (rows.any { it.id == first }) return first
    val ids = rows.mapTo(hashSetOf()) { it.id }
    return window.firstOrNull { it.id in ids }?.id
        ?: throw CancellationException("History refresh replaced the entire reading window")
}

internal fun olderHistoryBoundary(rows: List<CodexMessage>, beforeMessageId: String?): Int =
    beforeMessageId?.let { id ->
        rows.indexOfFirst { it.id == id }.takeIf { it >= 0 }
            ?: throw CancellationException("Older history viewport anchor was replaced")
    } ?: rows.size

internal fun countOlderVisibleConversationMessages(rows: List<CodexMessage>, boundary: Int): Int =
    olderVisibleConversationIndicesDesc(rows, boundary).size

private fun olderConversationIndex(rows: List<CodexMessage>, boundary: Int): Int? =
    olderVisibleConversationIndicesDesc(rows, boundary).firstOrNull()

private fun olderVisibleConversationIndicesDesc(rows: List<CodexMessage>, boundary: Int): List<Int> {
    if (boundary <= 0 || rows.isEmpty()) return emptyList()
    val cappedBoundary = boundary.coerceAtMost(rows.size)
    // Scan backwards so the existing album wins even if prepending moves its
    // first image. A tool can separate photos, but a new user input ends the album.
    var albumTurn: String? = null
    var nextUnscopedPhoto = false
    val indices = mutableListOf<Int>()
    for (index in rows.lastIndex downTo 0) {
        val row = rows[index]
        val turn = row.turnId?.trim()?.takeIf { it.isNotEmpty() }
        if (row.role == CodexMessageRole.user || turn != null && turn != albumTurn ||
            rows.getOrNull(index + 1)?.threadId != row.threadId
        ) {
            albumTurn = null
            nextUnscopedPhoto = false
        }
        val photos = row.role == CodexMessageRole.assistant && row.kind == CodexMessageKind.chat &&
            !row.threadId.startsWith("antigravity:") && row.attachments.any { ConversationMediaType.videoSource(it) == null }
        val onlyPhotos = photos && row.text.isBlank() && row.structuredUserInputRequest == null &&
            row.attachments.none { ConversationMediaType.videoSource(it) != null }
        val merged = onlyPhotos && (if (turn == null) nextUnscopedPhoto else turn == albumTurn)
        if (photos) albumTurn = turn
        nextUnscopedPhoto = onlyPhotos && turn == null
        // Assistant commentary is visible, even before the final answer of the same turn.
        if (index < cappedBoundary && !merged && row.hasConversationContent()) indices += index
    }
    return indices
}

internal fun olderHistoryRevealStart(
    rows: List<CodexMessage>,
    boundary: Int,
    maxBatch: Int = 80,
): Int {
    val batchStart = (boundary - maxBatch.coerceAtLeast(1)).coerceAtLeast(0)
    return olderConversationIndex(rows, boundary)?.let { minOf(batchStart, it) } ?: batchStart
}

internal fun antigravityOlderHistoryRevealStart(
    rows: List<CodexMessage>,
    boundary: Int,
    targetVisibleMessages: Int = 6,
    maxRawMessages: Int = 180,
): Int {
    val cappedBoundary = boundary.coerceIn(0, rows.size)
    if (cappedBoundary == 0) return 0
    val minStart = (cappedBoundary - maxRawMessages.coerceAtLeast(1)).coerceAtLeast(0)
    val visibleIndices = olderVisibleConversationIndicesDesc(rows, cappedBoundary)
    if (visibleIndices.isEmpty()) return minStart
    val withinBudget = visibleIndices.filter { it >= minStart }
    val targetIndex = if (withinBudget.isNotEmpty()) {
        withinBudget[(targetVisibleMessages.coerceAtLeast(1) - 1).coerceAtMost(withinBudget.lastIndex)]
    } else {
        visibleIndices.first()
    }
    return alignAntigravityTurnStart(
        rows = rows,
        index = targetIndex,
        minStart = if (targetIndex < minStart) targetIndex else minStart,
    )
}

private fun alignAntigravityTurnStart(rows: List<CodexMessage>, index: Int, minStart: Int): Int {
    val turnId = rows[index].turnId?.takeIf { it.isNotBlank() } ?: return index
    var cursor = index
    while (cursor > minStart && rows[cursor - 1].turnId == turnId) {
        cursor--
    }
    return cursor
}
