package com.remodex.mobile.data

import com.remodex.mobile.core.model.CodexMessage
import com.remodex.mobile.core.model.CodexMessageKind
import com.remodex.mobile.core.model.CodexMessageRole
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest

class SteerOrderingTest {
    private fun activity(n: Int) = CodexMessage(
        id = "row-$n", threadId = "thread", turnId = "turn", itemId = "cmd-$n",
        role = CodexMessageRole.system, kind = CodexMessageKind.commandExecution,
        text = "completed> task-$n", createdAt = Instant.ofEpochSecond(n.toLong()),
    )

    private fun MessageTimelineStore.rows() = messagesByThread.value.getValue("thread")

    @Test
    fun partialItemPageDoesNotTurnLiveSteerIntoOpeningMessage() = runTest {
        val store = MessageTimelineStore()
        val page = (1..30).map(::activity)
        store.mergeThreadHistory("thread", page, isItemPage = true)
        store.appendMirroredUser("thread", "turn", "continue", createdAt = Instant.EPOCH, mirrorId = "raw")
        assertEquals(page.map { it.id }, store.rows().dropLast(1).map { it.id })
        val id = store.rows().last().id
        store.appendMirroredUser("thread", "turn", "continue", itemId = "canonical")
        store.completeAssistantMessage("thread", "turn", "answer", "done")
        val snapshot = store.rows().takeLast(4).map { it.copy(id = "server-" + it.itemId, userMirrorId = null) }
        repeat(2) { store.mergeThreadHistory("thread", snapshot, isItemPage = true) }
        val first = activity(0).copy(role = CodexMessageRole.user, kind = CodexMessageKind.chat, text = "opening")
        store.mergeThreadHistory("thread", listOf(first), isOlderPage = true, isItemPage = true,
            olderPageBeforeMessageId = page.first().id)
        assertEquals(listOf(first.id) + page.map { it.id } + id, store.rows().dropLast(1).map { it.id })
        assertEquals("answer", store.rows().last().itemId)
    }

    @Test
    fun trimmedAndRestoredTailsKeepTheNewQuestionAtTheEnd() = runTest {
        val store = MessageTimelineStore()
        store.appendMirroredUser("thread", "turn", "opening", itemId = "open")
        store.mergeThreadHistory("thread", (1..121).map(::activity), isItemPage = true)
        store.retainHistoryWindow("other", reading = false)
        assertEquals(48, store.rows().size)
        for (target in listOf(store, MessageTimelineStore(store.messagesByThread.value))) {
            target.retainHistoryWindow("thread", reading = false)
            target.appendMirroredUser("thread", "turn", "continue", itemId = "steer")
            assertEquals("steer", target.rows().last().itemId)
        }
    }

    @Test
    fun serverPageRepairsPreviouslyMisplacedSteer() = runTest {
        val steer = activity(31).copy(role = CodexMessageRole.user, kind = CodexMessageKind.chat, text = "continue")
        val page = (1..30).map(::activity)
        val store = MessageTimelineStore(mapOf("thread" to (listOf(steer) + page)))
        store.mergeThreadHistory("thread", page.takeLast(29) + steer, isItemPage = true)
        assertEquals((page + steer).map { it.id }, store.rows().map { it.id })
    }
}
