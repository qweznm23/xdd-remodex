package com.remodex.mobile.data

import com.remodex.mobile.core.model.*
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.CancellationException
import kotlin.test.*

class RevertedHistoryTest {
    private fun row(id: String, turn: String, thread: String = "thread") = CodexMessage(
        id = id, threadId = thread, turnId = turn, itemId = id, role = CodexMessageRole.user,
        text = id, createdAt = java.time.Instant.EPOCH, deliveryState = CodexMessageDeliveryState.confirmed)

    @Test fun nativeRevertReplacesOldRowsAndPreservesNewLiveAndOtherThreads() = runTest {
        val old = listOf(row("retained", "first"), row("removed", "second"))
        val store = MessageTimelineStore(mapOf("thread" to old, "other" to listOf(row("other", "other-turn", "other"))))
        val snapshot = old.map { it.id }.toSet()
        store.appendAssistantDelta("thread", "replacement", "new-live", "streaming answer")
        store.replaceRevertedHistory("thread", listOf(old.first()), snapshot)
        val rows = store.messagesByThread.value.getValue("thread")
        assertEquals(listOf("retained", "streaming answer"), rows.map { it.text })
        assertEquals("other", store.messagesByThread.value.getValue("other").single().text)
    }

    @Test fun resendThatArrivesAheadOfRevertSnapshotStaysAfterHistoryAndBeforeItsAnswer() = runTest {
        val history = (1..25).map { row("past-$it", "old-$it") }
        val old = history + row("removed", "removed-turn")
        val store = MessageTimelineStore(mapOf("thread" to old))
        store.removeTurnMessages("thread", "removed-turn")
        store.appendMirroredUser("thread", "replacement", "edited", itemId = "new")
        store.appendAssistantDelta("thread", "replacement", "answer", "partial")
        val live = store.messagesByThread.value.getValue("thread").takeLast(2)
        store.replaceRevertedHistory("thread", history, old.map { it.id }.toSet())
        val expected = history.map { it.id } + live.map { it.id }
        assertEquals(expected, store.messagesByThread.value.getValue("thread").map { it.id })
        val replacement = row("new", "replacement").copy(text = "edited")
        store.mergeThreadHistory("thread", history + replacement, isItemPage = true)
        assertEquals(expected, store.messagesByThread.value.getValue("thread").map { it.id })
    }

    @Test fun overlappingRevertSnapshotKeepsOneUserAndTheLiveAnswer() = runTest {
        val history = listOf(row("past", "first"), row("removed", "second"))
        val store = MessageTimelineStore(mapOf("thread" to history))
        store.appendMirroredUser("thread", "replacement", "new", itemId = "new")
        store.appendAssistantDelta("thread", "replacement", "answer", "partial")
        val live = store.messagesByThread.value.getValue("thread").takeLast(2)
        val partial = live.last().copy(id = "snapshot", text = "part", isStreaming = false)
        store.replaceRevertedHistory("thread", listOf(history.first(), row("new", "replacement"), partial), history.map { it.id }.toSet())
        val result = store.messagesByThread.value.getValue("thread")
        assertEquals(listOf(history.first().id) + live.map { it.id }, result.map { it.id })
        assertEquals("partial", result.last().text)
        assertTrue(result.last().isStreaming)
    }

    @Test fun recentItemPageRepairsAnAlreadyMisplacedResendWithoutMovingOutsideRows() = runTest {
        val older = row("outside", "earlier")
        val past = row("past", "first")
        val resent = row("resent", "next").copy(text = past.text)
        val reply = row("reply", "next").copy(role = CodexMessageRole.assistant, isStreaming = true)
        val later = row("later", "live")
        val outsidePage = row("outside-page", "previous-page")
        val store = MessageTimelineStore(mapOf("thread" to listOf(older, resent, outsidePage, past, reply, later)))
        repeat(2) {
            store.mergeThreadHistory("thread", listOf(past, resent).map { it.copy(id = "server-${it.id}") }, isItemPage = true)
            assertEquals(listOf(older, outsidePage, past, resent, reply, later), store.messagesByThread.value.getValue("thread"))
        }
    }

    @Test fun revertingOnlyTurnAllowsEmptyHistoryAndDoesNotResurrectDeletedRows() = runTest {
        val store = MessageTimelineStore(mapOf("thread" to listOf(row("removed", "first"))))
        store.replaceRevertedHistory("thread", emptyList(), setOf("removed"))
        assertTrue(store.messagesByThread.value.getValue("thread").isEmpty())
        store.mergeThreadHistory("thread", listOf(row("replacement", "new-turn")))
        assertEquals(listOf("replacement"), store.messagesByThread.value.getValue("thread").map { it.text })
    }

    @Test fun supersededHistoryCannotRemoveNewerRowsAndAcknowledgementOnlyRemovesTargetTurn() = runTest {
        val rows = listOf(row("retained", "first"),row("removed", "second"),row("replacement", "third"))
        val store = MessageTimelineStore(mapOf("thread" to rows))
        val cancellation = CancellationException("superseded")
        assertSame(cancellation, assertFailsWith<CancellationException> {
            store.replaceRevertedHistory("thread", emptyList(), rows.map { it.id }.toSet()) { throw cancellation }
        })
        assertEquals(3, store.messagesByThread.value.getValue("thread").size)
        store.removeTurnMessages("thread", "second")
        assertEquals(listOf("retained", "replacement"), store.messagesByThread.value.getValue("thread").map { it.text })
    }
    @Test fun lateOldStreamAndReplayCannotResurrectExplicitlyRevertedTurn() = runTest {
        val store = MessageTimelineStore(mapOf("thread" to listOf(row("old", "removed"))))
        store.markTurnRemoved("thread", "removed")
        store.appendAssistantDelta("thread", "removed", "late-item", "late response")
        store.mergeThreadHistory("thread", listOf(row("replay", "removed")))
        assertTrue(store.messagesByThread.value.getValue("thread").isEmpty())
        store.appendAssistantDelta("thread", "new", "new-item", "new response")
        assertEquals(listOf("new response"), store.messagesByThread.value.getValue("thread").map { it.text })
    }

    @Test fun clearingRemovedTurnAllowsStepReusedAntigravityReplacementToRender() = runTest {
        val thread = "antigravity:desktop:conv-1"
        val stepTurn = "$thread:step:166"
        val store = MessageTimelineStore(mapOf(thread to listOf(row("old-u", stepTurn, thread))))
        store.removeTurnMessages(thread, stepTurn)
        assertTrue(store.messagesByThread.value.getValue(thread).isEmpty())

        // Antigravity reuses the same step index (":step:166") when the replacement turn starts.
        store.clearTurnRemoved(thread, stepTurn)
        store.appendMirroredUser(thread, stepTurn, "做个定向发布", itemId = "$stepTurn:step:166:user")
        store.appendAssistantDelta(thread, stepTurn, "$stepTurn:step:167:message", "正在执行定向发布")

        val visible = store.messagesByThread.value.getValue(thread)
        assertEquals(listOf("做个定向发布", "正在执行定向发布"), visible.map { it.text })
    }

}
