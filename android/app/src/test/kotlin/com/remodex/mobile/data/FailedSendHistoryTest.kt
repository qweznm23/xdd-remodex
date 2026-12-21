package com.remodex.mobile.data

import com.remodex.mobile.core.model.*
import com.remodex.mobile.core.model.CodexMessageDeliveryState.*
import com.remodex.mobile.ui.turn.unsentDraft
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.test.*

class FailedSendHistoryTest {
    private val thread = "antigravity:desktop:chat"
    private fun row(id: String, second: Long, state: CodexMessageDeliveryState = confirmed) = CodexMessage(
        id = id, threadId = thread, role = CodexMessageRole.user, createdAt = Instant.ofEpochSecond(second),
        deliveryState = state, text = "continue",
        turnId = "turn-$id".takeIf { state == confirmed },
        itemId = "item-$id".takeIf { state == confirmed },
    )

    @Test fun repairTailOnLoadRefreshAndOlderPagesWithoutReorderingRemoteItems() = runTest {
        val a = row("first", 1)
        val b = row("next", 4)
        val c = row("latest", 6)
        val local = row("local", 2, failed)
        val second = row("second", 5, failed)
        val store = MessageTimelineStore(mapOf(thread to listOf(a,b,c,local,second)))
        fun ids() = store.messagesByThread.value.getValue(thread).map { it.id }
        val expected = listOf("first","local","next","second","latest")
        assertEquals(expected, ids())
        store.replaceDiscontinuousHistory(thread, listOf(b,c))
        assertEquals(expected.drop(1), ids())
        store.mergeThreadHistory(thread, listOf(a), isOlderPage = true, isItemPage = true, olderPageBeforeMessageId = b.id)
        assertEquals(expected, ids())
        store.replaceDiscontinuousHistory(thread, listOf(a,b,c))
        assertEquals(expected, ids())
        store.mergeThreadHistory(thread, listOf(b,c))
        assertEquals(expected, ids())
        assertEquals(2, store.messagesByThread.value.getValue(thread).count { it.deliveryState == failed })
    }

    @Test fun matchingLateReceiptClearsFailureButAnotherIdenticalSendDoesNot() = runTest {
        val local = row("request", 2, failed).copy(retryContext = LocalSendContext(composerText = "continue"))
        val other = row("different", 3, pending)
        val store = MessageTimelineStore(mapOf(thread to listOf(local, other)))
        assertEquals(2, store.messagesByThread.value.getValue(thread).size)
        store.mergeThreadHistory(thread, listOf(row("canonical", 4).copy(itemId = local.id)), isItemPage = true)
        val restored = store.messagesByThread.value.getValue(thread)
        assertEquals(2, restored.size)
        val accepted = restored.single { it.id == local.id }
        assertEquals(confirmed, accepted.deliveryState)
        assertNull(accepted.retryContext)
        assertEquals(pending, restored.single { it.id == other.id }.deliveryState)
        assertFalse(store.discardFailedUserMessage(thread, local.id))
        assertFailsWith<IllegalStateException> {
            store.appendPendingUserMessage(thread, local.text, localMessageId = local.id, requireFailed = true)
        }
    }

    @Test fun editRestoresPayloadAfterRestartAndDeleteOnlyRemovesSelectedFailure() = runTest {
        val image = CodexImageAttachment(thumbnailBase64JPEG = "", remotePath = "/image.png")
        val file = CodexFileAttachment(fileName = "doc.md", mimeType = "text/markdown", sizeBytes = 3,
            textContent = null, remotePath = "/doc.md")
        val context = LocalSendContext("edit me", listOf(file), listOf(CodexTurnSkillMention("skill")),
            listOf(CodexTurnMention("name", "/name")), CodexCollaborationModeKind.plan)
        val store = MessageTimelineStore(mapOf(thread to listOf(row("other", 1, failed))))
        val id = store.appendPendingUserMessage(thread, "complete wire text", listOf(image), "failed", context)
        store.markUserMessageOutcome(thread, id, failed, null)
        val restored = MessageTimelineStore(Json.decodeFromString<Map<String, List<CodexMessage>>>(
            Json.encodeToString(store.messagesByThread.value)))
        val draft = restored.messagesByThread.value.getValue(thread).single { it.id == id }.unsentDraft()
        assertEquals("edit me", draft.editableText)
        assertEquals(listOf(file), draft.files)
        assertEquals(listOf(image), draft.images)
        assertEquals(context.skills, draft.skills)
        assertEquals(context.mentions, draft.mentions)
        assertTrue(draft.plan)
        val cancellation = CancellationException("device changed")
        assertSame(cancellation, assertFailsWith<CancellationException> {
            restored.discardFailedUserMessage(thread, id) { throw cancellation }
        })
        assertTrue(restored.discardFailedUserMessage(thread, id))
        assertEquals("other", restored.messagesByThread.value.getValue(thread).single().id)
        assertFalse(restored.discardFailedUserMessage(thread, id))
        assertFailsWith<IllegalStateException> {
            restored.appendPendingUserMessage(thread, "complete wire text", localMessageId = id, requireFailed = true)
        }
    }

    @Test fun historyReceiptResolvesExactRequestOnFullRefresh() = runTest {
        val local = row("request", 2, failed)
        val store = MessageTimelineStore(mapOf(thread to listOf(local)))
        val history = JSONValue.fromJsonElement(Json.parseToJsonElement(
            """{"turns":[{"id":"turn","items":[{"id":"step","type":"userMessage","clientUserMessageId":"request","content":[{"type":"text","text":"continue"}]}]}]}"""
        ))
        val page = ThreadHistoryDecoder.decodeFromThreadRead(thread, history.objectValue!!)
        store.replaceDiscontinuousHistory(thread, page)
        val received = store.messagesByThread.value.getValue(thread).single()
        assertEquals("step", received.itemId)
        assertEquals(confirmed, received.deliveryState)
        assertNull(received.retryContext)
    }
}
